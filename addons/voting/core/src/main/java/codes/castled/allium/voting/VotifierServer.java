package codes.castled.allium.voting;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * A Votifier listener speaking both protocols on one port, as NuVotifier does: it greets with
 * {@code VOTIFIER 2 <challenge>}, then reads either a v2 frame (magic {@code 0x733A}, a length and a
 * JSON envelope signed with the service's token) or a v1 block (256 bytes encrypted with the RSA
 * public key). Plain sockets on a small pool: votes are rare, and this keeps the service free of the
 * server's Netty version.
 */
public final class VotifierServer {
    /** Decides whether to keep a vote; true once it is stored. */
    @FunctionalInterface
    public interface Acceptor {
        boolean accept(Vote vote, int protocol, String remote) throws Exception;
    }

    private static final int V2_MAGIC = 0x733A;
    private static final int MAX_V2_FRAME = 8192;
    private static final int TIMEOUT_MILLIS = 5000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String host;
    private final int port;
    private final boolean v1;
    private final VotifierKeys keys;
    private final Acceptor acceptor;
    private final Consumer<String> warn;
    private final boolean debug;
    private final AtomicInteger warnings = new AtomicInteger();
    private volatile long warningWindow;
    private final java.util.Set<Socket> clients = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile ServerSocket socket;
    private ExecutorService workers;
    private Thread acceptThread;

    public VotifierServer(String host, int port, boolean v1, VotifierKeys keys, Acceptor acceptor, Consumer<String> warn, boolean debug) {
        this.host = host;
        this.port = port;
        this.v1 = v1;
        this.keys = keys;
        this.acceptor = acceptor;
        this.warn = warn;
        this.debug = debug;
    }

    public synchronized void start() throws IOException {
        ServerSocket bound = new ServerSocket();
        bound.setReuseAddress(true);
        try {
            bound.bind(new InetSocketAddress(host == null || host.isBlank() ? "0.0.0.0" : host, port));
        } catch (IOException | RuntimeException failed) {
            bound.close();
            throw failed;
        }
        socket = bound;
        AtomicInteger counter = new AtomicInteger();
        workers = new ThreadPoolExecutor(1, 4, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(64), runnable -> {
            Thread thread = new Thread(runnable, "Allium-Votifier-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        ExecutorService pool = workers;
        acceptThread = new Thread(() -> acceptLoop(bound, pool), "Allium-Votifier");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public int boundPort() {
        ServerSocket current = socket;
        return current == null ? -1 : current.getLocalPort();
    }

    private void acceptLoop(ServerSocket server, ExecutorService pool) {
        while (server != null && !server.isClosed()) {
            Socket client;
            try {
                client = server.accept();
            } catch (IOException closed) {
                if (server.isClosed()) return;
                continue;
            }
            try {
                clients.add(client);
                pool.execute(() -> handle(client));
            } catch (RejectedExecutionException busy) {
                clients.remove(client);
                close(client);
            }
        }
    }

    private void handle(Socket client) {
        String remote = client.getInetAddress() == null ? "unknown" : client.getInetAddress().getHostAddress();
        int protocol = 2;
        // Not try-with-resources: the catch blocks still reply on this socket, so it closes last.
        try {
            client.setSoTimeout(TIMEOUT_MILLIS);
            String challenge = challenge();
            OutputStream out = client.getOutputStream();
            out.write(("VOTIFIER 2 " + challenge + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            DataInputStream in = new DataInputStream(client.getInputStream());
            int first = in.readUnsignedByte();
            int second = in.readUnsignedByte();
            Vote vote;
            if (((first << 8) | second) == V2_MAGIC) {
                vote = readV2(in, challenge);
            } else {
                protocol = 1;
                if (!v1) throw new Refused("Votifier protocol v1 is turned off (votifier.protocol-v1)");
                byte[] block = new byte[256];
                block[0] = (byte) first;
                block[1] = (byte) second;
                in.readFully(block, 2, 254);
                vote = readV1(block);
            }
            if (!vote.validUsername()) throw new Refused("'" + vote.username() + "' is not a Minecraft name");
            boolean kept = acceptor.accept(vote, protocol, remote);
            if (protocol == 2) reply(out, kept ? ok() : error("Refused", "The server did not accept the vote"));
        } catch (Refused refused) {
            note("Refused a vote from " + remote + ": " + refused.getMessage() + ".");
            if (protocol == 2) replyQuietly(client, error("Refused", refused.getMessage()));
        } catch (SocketException | java.io.EOFException | java.net.SocketTimeoutException dropped) {
            if (debug) note("Votifier connection from " + remote + " ended early (" + dropped.getMessage() + ").");
        } catch (Exception failed) {
            note("Could not take a vote from " + remote + ": " + failed);
            if (protocol == 2) replyQuietly(client, error(failed.getClass().getSimpleName(), String.valueOf(failed.getMessage())));
        } finally {
            clients.remove(client);
            close(client);
        }
    }

    private Vote readV2(DataInputStream in, String challenge) throws Exception {
        int length = in.readUnsignedShort();
        if (length <= 0 || length > MAX_V2_FRAME) throw new Refused("a v2 frame of " + length + " bytes");
        byte[] frame = new byte[length];
        in.readFully(frame);
        JsonObject envelope = JsonParser.parseString(new String(frame, StandardCharsets.UTF_8)).getAsJsonObject();
        if (!envelope.has("payload") || !envelope.has("signature")) throw new Refused("the v2 frame has no payload or signature");
        String payloadText = envelope.get("payload").getAsString();
        JsonObject payload = JsonParser.parseString(payloadText).getAsJsonObject();
        String sent = payload.has("challenge") ? payload.get("challenge").getAsString() : null;
        if (!challenge.equals(sent)) throw new Refused("the challenge does not match");
        String service = payload.has("serviceName") ? payload.get("serviceName").getAsString() : "";
        Key key = keys.token(service);
        if (key == null) throw new Refused("no token for service '" + service + "' and no default token");
        byte[] signature;
        try {
            signature = Base64.getDecoder().decode(envelope.get("signature").getAsString());
        } catch (IllegalArgumentException bad) {
            throw new Refused("the signature is not base64");
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        if (!MessageDigest.isEqual(mac.doFinal(payloadText.getBytes(StandardCharsets.UTF_8)), signature)) {
            throw new Refused("the signature does not match the token for '" + service + "'");
        }
        String timestamp = payload.has("timestamp") ? payload.get("timestamp").getAsString() : null;
        return new Vote(service, payload.has("username") ? payload.get("username").getAsString() : "",
                payload.has("address") ? payload.get("address").getAsString() : "", timestamp);
    }

    private Vote readV1(byte[] block) throws Exception {
        byte[] plain;
        try {
            Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.DECRYPT_MODE, keys.rsa().getPrivate());
            plain = cipher.doFinal(block);
        } catch (java.security.GeneralSecurityException wrongKey) {
            throw new Refused("the v1 block does not decrypt with this server's key");
        }
        String[] fields = new String(plain, StandardCharsets.US_ASCII).split("\n");
        if (fields.length < 5 || !"VOTE".equals(fields[0])) throw new Refused("the v1 block is not a vote");
        return new Vote(fields[1], fields[2], fields[3], fields[4]);
    }

    private static String challenge() {
        byte[] bytes = new byte[18];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String ok() {
        return "{\"status\":\"ok\"}";
    }

    private static String error(String cause, String message) {
        JsonObject json = new JsonObject();
        json.addProperty("status", "error");
        json.addProperty("cause", cause);
        json.addProperty("error", message);
        return json.toString();
    }

    private static void reply(OutputStream out, String json) throws IOException {
        out.write((json + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static void replyQuietly(Socket client, String json) {
        try {
            if (!client.isClosed()) reply(client.getOutputStream(), json);
        } catch (IOException ignored) {
            // The list hung up first.
        }
    }

    /** At most five warnings every ten seconds, so a misconfigured list cannot flood the console. */
    private void note(String message) {
        long now = System.currentTimeMillis();
        if (now - warningWindow > 10_000) {
            warningWindow = now;
            warnings.set(0);
        }
        if (warnings.incrementAndGet() <= 5) warn.accept(message);
    }

    private static void close(Socket client) {
        try {
            client.close();
        } catch (IOException ignored) {
            // Already gone.
        }
    }

    public synchronized void stop() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
            // Closing anyway.
        }
        socket = null;
        if (workers != null) {
            workers.shutdown();
            clients.forEach(VotifierServer::close);
            try {
                workers.awaitTermination(3, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            workers = null;
        }
    }

    /** A vote turned away for a reason worth one console line, not a stack trace. */
    static final class Refused extends Exception {
        Refused(String message) {
            super(message);
        }
    }
}
