package codes.castled.allium.voting;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** Real sockets on a free port: both Votifier protocols as NuVotifier's clients send them. */
class VotifierServerTest {
    @TempDir
    Path folder;

    private VotifierServer server;
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private final List<String> accepted = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop();
    }

    private VotifierKeys start(boolean v1) throws Exception {
        VotifierKeys keys = VotifierKeys.load(folder.resolve("keys"), null, Map.of("default", "secret-token"), m -> { });
        server = new VotifierServer("127.0.0.1", 0, v1, keys, (vote, protocol, remote) -> {
            accepted.add(protocol + ":" + vote.serviceName() + ":" + vote.username());
            return true;
        }, warnings::add, false);
        server.start();
        return keys;
    }

    private static String v2(int port, String token, String username, boolean tamper) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String[] greeting = in.readLine().split(" ");
            assertEquals("VOTIFIER", greeting[0]);
            JsonObject payload = new JsonObject();
            payload.addProperty("serviceName", "TestList");
            payload.addProperty("username", username);
            payload.addProperty("address", "1.2.3.4");
            payload.addProperty("timestamp", System.currentTimeMillis());
            payload.addProperty("challenge", greeting[2]);
            String payloadText = payload.toString();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            JsonObject envelope = new JsonObject();
            envelope.addProperty("payload", tamper ? payloadText.replace(username, "Notch") : payloadText);
            envelope.addProperty("signature", Base64.getEncoder().encodeToString(mac.doFinal(payloadText.getBytes(StandardCharsets.UTF_8))));
            byte[] frame = envelope.toString().getBytes(StandardCharsets.UTF_8);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeShort(0x733A);
            out.writeShort(frame.length);
            out.write(frame);
            out.flush();
            return in.readLine();
        }
    }

    @Test
    void protocolTwoChecksTheTokenAndChallenge() throws Exception {
        start(true);
        String ok = v2(server.boundPort(), "secret-token", "Steve", false);
        assertEquals("ok", JsonParser.parseString(ok).getAsJsonObject().get("status").getAsString());
        assertEquals(List.of("2:TestList:Steve"), accepted);

        String wrongToken = v2(server.boundPort(), "guessed", "Steve", false);
        assertEquals("error", JsonParser.parseString(wrongToken).getAsJsonObject().get("status").getAsString());
        String tampered = v2(server.boundPort(), "secret-token", "Steve", true);
        assertEquals("error", JsonParser.parseString(tampered).getAsJsonObject().get("status").getAsString());
        String badName = v2(server.boundPort(), "secret-token", "not a name!", false);
        assertEquals("error", JsonParser.parseString(badName).getAsJsonObject().get("status").getAsString());
        assertEquals(1, accepted.size());
        assertEquals(3, warnings.size(), warnings.toString());
    }

    @Test
    void protocolOneDecryptsWithTheServersKey() throws Exception {
        VotifierKeys keys = start(true);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, keys.rsa().getPublic());
        byte[] block = cipher.doFinal("VOTE\nOldList\nAlex\n5.6.7.8\n1700000000\n".getBytes(StandardCharsets.US_ASCII));
        try (Socket socket = new Socket("127.0.0.1", server.boundPort())) {
            new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)).readLine();
            socket.getOutputStream().write(block);
            socket.getOutputStream().flush();
            socket.setSoTimeout(3000);
            assertEquals(-1, socket.getInputStream().read(), "v1 gets no reply; the server closes");
        }
        assertEquals(List.of("1:OldList:Alex"), accepted);
    }

    @Test
    void keysPersistAndTheDefaultTokenCoversOtherServices() throws Exception {
        VotifierKeys first = start(false);
        server.stop();
        server = null;
        VotifierKeys again = VotifierKeys.load(folder.resolve("keys"), null, Map.of("default", "x", "pmc", "y"), m -> { });
        assertEquals(first.publicKeyText(), again.publicKeyText());
        assertNotEquals(again.token("pmc"), again.token("unlisted"));
        assertEquals(again.token("default"), again.token("unlisted"));
    }
}
