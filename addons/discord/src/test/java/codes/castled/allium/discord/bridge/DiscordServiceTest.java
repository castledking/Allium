package codes.castled.allium.discord.bridge;

import codes.castled.allium.chatshare.ChatHost;
import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.chatshare.ChatShares;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;

class DiscordServiceTest {
    @TempDir Path folder;
    private static final String USER = "123456789012345678";
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final Host host = new Host();

    private static class Host implements ChatHost {
        String received, prompt;
        boolean visible = true;
        int reads;
        public CompletableFuture<Map<String, Integer>> players() {
            return completedFuture(visible ? Map.of("Mia", 28) : Map.of());
        }
        public CompletableFuture<String> onlineName(UUID id) {
            return completedFuture(visible && PLAYER.equals(id) ? "Mia" : null);
        }
        public CompletableFuture<ChatShare> snapshot(UUID id, String type) {
            reads++;
            return completedFuture(visible && PLAYER.equals(id) ? preview("Mia", type) : null);
        }
        public CompletableFuture<UUID> challenge(String name, String text) {
            prompt = text;
            return completedFuture(visible && "Mia".equals(name) ? PLAYER : null);
        }
        public void broadcast(String text) { received = text; }
        String code() {
            var match = Pattern.compile("enter ([0-9]{6}) in").matcher(prompt);
            assertTrue(match.find());
            return match.group(1);
        }
    }

    private static ChatShare preview(String player, String type) {
        return new ChatShare(player, type, List.of(new ChatShare.Item(type.equals("offhand") ? 40 : 0,
                "minecraft:diamond", "Diamond", 8, 0, 0, false)));
    }

    private DiscordService service(String yaml) throws Exception {
        return new DiscordService(new DiscordSettings(folder, "enabled: true\n" + yaml, key -> null), folder, host, s -> {});
    }

    @Test void defaultsAreOfflineAndRetainEdits() throws Exception {
        try (var ignored = DiscordService.open(folder, host, message -> {}, "1.21.11")) {
            assertFalse(ChatShares.active());
            assertFalse(DiscordSettings.load(folder).enabled());
        }
        Files.writeString(folder.resolve("config.yml"), "enabled: false\nserver-name: Edited\n");
        assertEquals("Edited", DiscordSettings.load(folder).serverName());
    }

    @Test void onlyExplicitPublicRoutesCanBeUsed() {
        var settings = new DiscordSettings(folder, """
                enabled: true
                public-channels: [global, staff, private, local, trade]
                webhooks:
                  trade: TRADE_CHANNEL
                """, key -> switch (key) {
                    case "ALLIUM_DISCORD_WEBHOOK" -> "https://discord.com/api/webhooks/123/placeholder";
                    case "TRADE_CHANNEL" -> "https://discord.com/api/webhooks/456/placeholder";
                    default -> null;
                });
        assertTrue(settings.accepts("global", true));
        assertFalse(settings.accepts("global", false));
        assertTrue(settings.accepts("trade", false));
        assertTrue(settings.webhook("trade").getPath().contains("/456/"));
        for (String channel : List.of("staff", "private", "local", "unknown")) assertFalse(settings.accepts(channel));
        assertThrows(IllegalArgumentException.class, () -> new DiscordSettings(folder, "enabled: true",
                key -> key.endsWith("WEBHOOK") ? "http://example.org/webhook" : null));
    }

    @Test void sendsRealPngAttachmentsWithoutDuplicateOrForeignPreviews() throws Exception {
        var body = new AtomicReference<byte[]>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/test", exchange -> {
            try (exchange) {
                body.set(exchange.getRequestBody().readAllBytes());
                exchange.sendResponseHeaders(204, -1);
            }
        });
        server.start();
        try (var service = service("")) {
            var inv = preview("Mia", "inv");
            var payload = service.chat("Mia", "§a[inv] [ender] @everyone",
                    List.of(inv, inv, preview("Mia", "ender"), preview("Sam", "armor")));
            assertEquals(2, payload.images().size());
            assertEquals("[inv] [ender] @everyone", payload.text());
            for (var image : payload.images()) assertNotNull(ImageIO.read(new ByteArrayInputStream(image.bytes())));
            new DiscordWebhook().send(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/test"), payload);
            var encoded = new String(body.get(), StandardCharsets.ISO_8859_1);
            assertTrue(encoded.contains("attachment://inv.png"));
            assertTrue(encoded.contains("attachment://ender.png"));
            assertFalse(encoded.contains("armor.png"));
            assertTrue(encoded.contains("name=\"files[1]\""));
            assertTrue(encoded.replaceAll("\\s+", "").contains("\"allowed_mentions\":{\"parse\":[]}"));
        } finally { server.stop(0); }
    }

    @Test void slashCommandsDoNotLeakOtherPlayersOrReadInventoriesForPlayerInfo() throws Exception {
        try (var service = service("links:\n  '" + USER + "': '" + PLAYER + "'\n")) {
            assertTrue(service.command("other", "inv", "Mia", "").join().privateReply());
            assertEquals("Mia", service.command(USER, "playerinfo", "", "").join().title());
            assertEquals(0, host.reads);
            for (var type : List.of("inv", "ender", "armor", "item", "offhand")) {
                var payload = service.command(USER, type, "someone-else", "").join();
                assertFalse(payload.privateReply());
                assertTrue(payload.title().startsWith("Mia"));
                assertEquals(type + ".png", payload.images().get(0).filename());
            }
            var list = service.command(USER, "playerlist", "", "").join();
            assertEquals("Mia", list.text());
            assertEquals("playerlist.png", list.images().get(0).filename());
            host.visible = false;
            assertTrue(service.command(USER, "ender", "", "").join().privateReply());
            assertTrue(service.command(USER, "playerinfo", "Mia", "").join().privateReply());
            assertFalse(service.command(USER, "playerlist", "", "").join().text().contains("Mia"));
        }
    }

    @Test void linkingIsOptInTimedOneTimeAndBoundToTheRequestingAccount() throws Exception {
        try (var service = service("")) {
            assertNull(service.command(USER, "link", "Mia", "").join());
        }
        var clock = new AtomicLong(1);
        var links = new AccountLinks(folder, Map.of(), clock::get);
        assertTrue(links.link(host, USER, "Mia", "").join().privateReply());
        var code = host.code();
        assertTrue(links.link(host, USER, "Mia", "").join().text().contains("wait"));
        links.link(host, "other", "Mia", code).join();
        assertNull(links.account("other"));
        clock.addAndGet(120_001);
        links.link(host, USER, "Mia", code).join();
        assertNull(links.account(USER));
        links.link(host, USER, "Mia", "").join();
        links.link(host, USER, "Mia", host.code()).join();
        assertEquals(PLAYER, new AccountLinks(folder, Map.of(), clock::get).account(USER));
        links.unlink(USER);
        links.link(host, USER, "Mia", host.code()).join();
        assertNull(new AccountLinks(folder, Map.of(), clock::get).account(USER));
    }

    @Test void incomingIsOptInAndSingleLine() throws Exception {
        try (var service = service("")) {
            service.incoming("Mia", "test");
            assertNull(host.received);
        }
        try (var service = service("bot: {discord-to-game: true}")) {
            service.incoming("Mia", "§aHi\n/op someone");
            assertEquals("[Discord] Mia: Hi /op someone", host.received);
        }
    }
}
