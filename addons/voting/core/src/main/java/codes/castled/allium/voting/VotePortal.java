package codes.castled.allium.voting;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * The vote page: a small site players open from {@code /vote} to see every list, which are ready and
 * when the rest reset, updating live as votes arrive. {@code /vote} hands out a one-time link that
 * signs the browser in for {@code session-hours}; without it the page lists the sites.
 *
 * <p>Served by the JDK's own HTTP server, behind the operator's reverse proxy for HTTPS. The page can
 * sit in an iframe on the server's main site ({@code web.embed-origins}), and vote links open in a
 * new tab, so players never leave it.
 */
public final class VotePortal {
    /** The settings under {@code web} in config.yml. */
    public record Settings(boolean enabled, String bind, int port, String publicUrl, String path, long linkMinutes,
                           long sessionHours, List<String> trustedProxies, List<String> embedOrigins, List<String> embedSites, String serverName,
                           String serverIp, String title, String primary, String accent, String background, String card,
                           String avatar) {
        public static Settings read(VoteSettings web) {
            String path = web.string("path", web.string("path-prefix", "/vote")).trim();
            if (path.isEmpty() || path.equals("/")) path = "";
            else if (!path.startsWith("/")) path = "/" + path;
            if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            String publicUrl = web.string("public-url", "").trim();
            if (publicUrl.endsWith("/")) publicUrl = publicUrl.substring(0, publicUrl.length() - 1);
            VoteSettings brand = web.section("branding");
            return new Settings(web.bool("enabled", false), web.string("bind", "0.0.0.0"), web.integer("port", 8080),
                    publicUrl, path, Math.max(1, web.longValue("link-minutes", web.longValue("token-expiry-seconds", 600) / 60)), Math.max(1, web.longValue("session-hours", web.longValue("session-duration-hours", 24))),
                    web.strings("trusted-proxies"), web.strings("embed-origins"), web.strings("embed-sites"), brand.string("server-name", ""),
                    brand.string("server-ip", ""), brand.string("title", ""), brand.string("primary-color", "#5865F2"),
                    brand.string("accent-color", "#57F287"), brand.string("background-color", "#0f141c"),
                    brand.string("card-background", "#181f2a"), brand.string("avatar", "https://mc-heads.net/avatar/%player%/64"));
        }
    }

    private record Login(UUID id, String name, long expires) {
    }

    private record Listener(String name, HttpExchange exchange) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String COOKIE = "allium_vote";
    private static final Map<String, String> TYPES = Map.of("html", "text/html; charset=utf-8", "css", "text/css; charset=utf-8",
            "js", "text/javascript; charset=utf-8", "png", "image/png", "svg", "image/svg+xml", "ico", "image/x-icon",
            "webp", "image/webp");

    private final Settings settings;
    private final VoteService service;
    private final Path assets;
    private final Consumer<String> warn;
    private final Map<String, Login> links = new ConcurrentHashMap<>();
    private final Map<String, Login> sessions = new ConcurrentHashMap<>();
    private final Map<String, long[]> requests = new ConcurrentHashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private ExecutorService executor;

    VotePortal(Settings settings, VoteService service, Path assets, Consumer<String> warn) {
        this.settings = settings;
        this.service = service;
        this.assets = assets;
        this.warn = warn;
    }

    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(settings.bind(), settings.port()), 32);
        executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "Allium-VotePage");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    int boundPort() {
        return server == null ? -1 : server.getAddress().getPort();
    }

    void stop() {
        for (Listener listener : listeners) listener.exchange().close();
        listeners.clear();
        if (server != null) server.stop(0);
        server = null;
        if (executor != null) executor.shutdownNow();
        executor = null;
    }

    /** A one-time link that signs the player's browser in, or null without a public URL. */
    String linkFor(UUID id, String name) {
        if (settings.publicUrl().isBlank()) return null;
        long now = System.currentTimeMillis();
        links.values().removeIf(login -> login.expires() < now);
        String token = token();
        links.put(token, new Login(id, name, now + settings.linkMinutes() * 60_000));
        return settings.publicUrl() + "/auth?token=" + token;
    }

    /** Tells signed-in pages for {@code name} that a vote arrived. */
    void voted(String name, String siteId) {
        JsonObject data = new JsonObject();
        data.addProperty("siteId", siteId);
        byte[] event = ("event: vote_received\ndata: " + data + "\n\n").getBytes(StandardCharsets.UTF_8);
        for (Listener listener : listeners) {
            if (!listener.name().equalsIgnoreCase(name)) continue;
            try {
                OutputStream out = listener.exchange().getResponseBody();
                out.write(event);
                out.flush();
            } catch (IOException gone) {
                listeners.remove(listener);
                listener.exchange().close();
            }
        }
    }

    private static String token() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String full = exchange.getRequestURI().getPath();
            if (!settings.path().isEmpty()) {
                if (full.equals(settings.path())) {
                    redirect(exchange, settings.path() + "/");
                    return;
                }
                if (!full.startsWith(settings.path() + "/")) {
                    send(exchange, 404, "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8));
                    return;
                }
            }
            String path = full.substring(settings.path().length());
            if (limited(exchange)) {
                send(exchange, 429, "text/plain; charset=utf-8", "Too many requests".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
            if (method.equals("GET") && path.equals("/auth")) auth(exchange);
            else if (method.equals("GET") && path.equals("/api/public/info")) json(exchange, info());
            else if (method.equals("GET") && path.equals("/api/session")) json(exchange, session(exchange));
            else if (method.equals("GET") && path.equals("/api/availability")) availability(exchange);
            else if (method.equals("GET") && path.equals("/api/top")) json(exchange, top(query(exchange).get("period")));
            else if (method.equals("GET") && path.equals("/api/events")) events(exchange);
            else if (method.equals("POST") && path.equals("/api/auth/logout")) logout(exchange);
            else if (method.equals("GET") || method.equals("HEAD")) asset(exchange, path);
            else send(exchange, 405, "text/plain; charset=utf-8", "Method not allowed".getBytes(StandardCharsets.UTF_8));
        } catch (RuntimeException failed) {
            warn.accept("The vote page failed a request: " + failed);
            send(exchange, 500, "text/plain; charset=utf-8", "Server error".getBytes(StandardCharsets.UTF_8));
        }
    }

    private void auth(HttpExchange exchange) throws IOException {
        Login login = links.remove(query(exchange).getOrDefault("token", ""));
        if (login == null || login.expires() < System.currentTimeMillis()) {
            redirect(exchange, settings.path() + "/#expired");
            return;
        }
        String id = token();
        long expires = System.currentTimeMillis() + settings.sessionHours() * 3_600_000;
        sessions.values().removeIf(s -> s.expires() < System.currentTimeMillis());
        sessions.put(id, new Login(login.id(), login.name(), expires));
        boolean secure = settings.publicUrl().startsWith("https://");
        exchange.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + id + "; Path=" + (settings.path().isEmpty() ? "/" : settings.path())
                + "; Max-Age=" + settings.sessionHours() * 3600 + "; HttpOnly; SameSite=" + (secure ? "None; Secure" : "Lax"));
        redirect(exchange, settings.path() + "/");
    }

    private Login current(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Cookie");
        if (header == null) return null;
        for (String part : header.split(";")) {
            String trimmed = part.trim();
            if (!trimmed.startsWith(COOKIE + "=")) continue;
            Login login = sessions.get(trimmed.substring(COOKIE.length() + 1));
            if (login != null && login.expires() > System.currentTimeMillis()) return login;
        }
        return null;
    }

    private void addLink(JsonObject entry, VoteSite site) {
        entry.addProperty("voteUrl", VoteCommands.validUrl(site.url()) ? site.url() : "");
        entry.addProperty("embed", settings.embedSites().contains(site.id()));
    }

    private JsonObject info() {
        JsonObject info = new JsonObject();
        info.addProperty("serverName", settings.serverName());
        info.addProperty("serverIp", settings.serverIp());
        info.addProperty("pageTitle", settings.title().isBlank()
                ? (settings.serverName().isBlank() ? "Vote" : "Vote for " + settings.serverName()) : settings.title());
        JsonObject theme = new JsonObject();
        theme.addProperty("primaryColor", settings.primary());
        theme.addProperty("accentColor", settings.accent());
        theme.addProperty("backgroundColor", settings.background());
        theme.addProperty("cardBackground", settings.card());
        info.add("theme", theme);
        JsonArray sites = new JsonArray();
        VoteSites current = service.sites();
        if (current != null) {
            for (VoteSite site : current.enabled()) {
                JsonObject entry = new JsonObject();
                entry.addProperty("siteId", site.id());
                entry.addProperty("name", site.name());
                addLink(entry, site);
                sites.add(entry);
            }
        }
        info.add("sites", sites);
        return info;
    }

    private JsonObject session(HttpExchange exchange) {
        Login login = current(exchange);
        JsonObject out = new JsonObject();
        out.addProperty("authenticated", login != null);
        if (login != null) {
            out.addProperty("playerName", login.name());
            out.addProperty("avatarUrl", settings.avatar().replace("%player%", login.name())
                    .replace("%uuid%", login.id() == null ? login.name() : login.id().toString()));
        }
        return out;
    }

    private void availability(HttpExchange exchange) throws IOException {
        Login login = current(exchange);
        if (login == null) {
            send(exchange, 401, "application/json", "{\"error\":\"not signed in\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        VoteStore.PlayerRecord record = service.record(login.id(), login.name());
        List<VoteService.SiteStatus> statuses = service.status(login.id(), login.name());
        JsonObject out = new JsonObject();
        out.addProperty("playerName", login.name());
        out.addProperty("totalVotes", record == null ? 0 : record.total);
        out.addProperty("monthVotes", record == null ? 0 : record.month);
        out.addProperty("currentStreak", record == null ? 0 : record.streak);
        out.addProperty("highestStreak", record == null ? 0 : record.bestStreak);
        out.addProperty("availableCount", statuses.stream().filter(VoteService.SiteStatus::ready).count());
        out.addProperty("totalSites", statuses.size());
        out.addProperty("serverTime", System.currentTimeMillis());
        JsonArray sites = new JsonArray();
        for (VoteService.SiteStatus status : statuses) {
            JsonObject entry = new JsonObject();
            entry.addProperty("siteId", status.site().id());
            entry.addProperty("name", status.site().name());
            addLink(entry, status.site());
            entry.addProperty("status", status.ready() ? "AVAILABLE" : "COOLDOWN");
            entry.addProperty("nextEligibleTime", status.nextEligible());
            entry.addProperty("isEstimate", true);
            sites.add(entry);
        }
        out.add("sites", sites);
        json(exchange, out);
    }

    private JsonObject top(String periodText) {
        VoteStore.Period period = VoteStore.Period.parse(periodText == null ? "month" : periodText);
        if (period == null) period = VoteStore.Period.MONTH;
        JsonObject out = new JsonObject();
        out.addProperty("period", period.name().toLowerCase(Locale.ROOT));
        JsonArray players = new JsonArray();
        for (VoteStore.PlayerRecord record : service.top(period)) {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", record.name);
            entry.addProperty("votes", switch (period) {
                case ALL -> record.total;
                case MONTH -> record.month;
                case WEEK -> record.week;
                case DAY -> record.day;
            });
            players.add(entry);
        }
        out.add("players", players);
        return out;
    }

    private void events(HttpExchange exchange) throws IOException {
        Login login = current(exchange);
        if (login == null) {
            send(exchange, 401, "text/plain; charset=utf-8", "Not signed in".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (listeners.size() > 500) {
            send(exchange, 503, "text/plain; charset=utf-8", "Busy".getBytes(StandardCharsets.UTF_8));
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, 0);
        OutputStream out = exchange.getResponseBody();
        out.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
        // The exchange stays open; voted() writes to it until the browser leaves.
        listeners.add(new Listener(login.name(), exchange));
        Iterator<Listener> stale = listeners.iterator();
        int perPlayer = 0;
        while (stale.hasNext()) if (stale.next().name().equalsIgnoreCase(login.name())) perPlayer++;
        if (perPlayer > 5) {
            Listener oldest = listeners.stream().filter(l -> l.name().equalsIgnoreCase(login.name())).findFirst().orElse(null);
            if (oldest != null) {
                listeners.remove(oldest);
                oldest.exchange().close();
            }
        }
    }

    private void logout(HttpExchange exchange) throws IOException {
        String header = exchange.getRequestHeaders().getFirst("Cookie");
        if (header != null) {
            for (String part : header.split(";")) {
                String trimmed = part.trim();
                if (trimmed.startsWith(COOKIE + "=")) sessions.remove(trimmed.substring(COOKIE.length() + 1));
            }
        }
        exchange.getResponseHeaders().add("Set-Cookie", COOKIE + "=; Path=" + (settings.path().isEmpty() ? "/" : settings.path()) + "; Max-Age=0; HttpOnly");
        json(exchange, new JsonObject());
    }

    private void asset(HttpExchange exchange, String path) throws IOException {
        String name = path.isEmpty() || path.equals("/") ? "index.html" : path.substring(1);
        if (name.startsWith("assets/")) name = name.substring("assets/".length());
        Path file = assets.resolve(name).normalize();
        if (!file.startsWith(assets.normalize()) || !Files.isRegularFile(file)) {
            send(exchange, 404, "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (!file.toRealPath().startsWith(assets.toRealPath())) {
            send(exchange, 404, "text/plain; charset=utf-8", new byte[0]);
            return;
        }
        String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        byte[] body = Files.readAllBytes(file);
        if (extension.equals("html")) body = brand(new String(body, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
        send(exchange, 200, TYPES.getOrDefault(extension, "application/octet-stream"), body);
    }

    /** Fills {@code {{server-name}}}-style markers in the page, so it reads right before the script runs. */
    private String brand(String html) {
        String name = settings.serverName().isBlank() ? "our server" : settings.serverName();
        return html.replace("{{base}}", escape(settings.path()))
                .replace("{{server-name}}", escape(name))
                .replace("{{server-ip}}", escape(settings.serverIp()))
                .replace("{{title}}", escape(settings.title().isBlank()
                        ? (settings.serverName().isBlank() ? "Vote" : "Vote for " + settings.serverName()) : settings.title()));
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private void json(HttpExchange exchange, JsonObject body) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        send(exchange, 200, "application/json; charset=utf-8", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", type);
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        StringBuilder ancestors = new StringBuilder("frame-ancestors 'self'");
        for (String origin : settings.embedOrigins()) if (!origin.isBlank()) ancestors.append(' ').append(origin.trim());
        headers.set("Content-Security-Policy", ancestors.toString());
        boolean head = exchange.getRequestMethod().equalsIgnoreCase("HEAD");
        exchange.sendResponseHeaders(status, head ? -1 : body.length);
        if (!head) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
        exchange.close();
    }

    private static Map<String, String> query(HttpExchange exchange) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) return out;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    /** At most 120 requests a minute from one address (the forwarded one when a trusted proxy sent it). */
    private boolean limited(HttpExchange exchange) {
        String address = client(exchange);
        long now = System.currentTimeMillis();
        long[] window = requests.computeIfAbsent(address, key -> new long[]{now, 0});
        synchronized (window) {
            if (now - window[0] > 60_000) {
                window[0] = now;
                window[1] = 0;
            }
            window[1]++;
            if (requests.size() > 10_000) requests.entrySet().removeIf(e -> now - e.getValue()[0] > 60_000);
            return window[1] > 120;
        }
    }

    private String client(HttpExchange exchange) {
        InetAddress remote = exchange.getRemoteAddress().getAddress();
        String direct = remote == null ? "unknown" : remote.getHostAddress();
        String forwarded = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
        if (forwarded != null && trusted(direct)) {
            List<String> hops = new ArrayList<>(List.of(forwarded.split(",")));
            if (!hops.isEmpty()) return hops.get(0).trim();
        }
        return direct;
    }

    private boolean trusted(String address) {
        for (String proxy : settings.trustedProxies()) if (proxy.trim().equals(address)) return true;
        return false;
    }
}
