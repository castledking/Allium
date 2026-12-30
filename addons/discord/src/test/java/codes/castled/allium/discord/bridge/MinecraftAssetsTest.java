package codes.castled.allium.discord.bridge;

import codes.castled.allium.pack.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class MinecraftAssetsTest {
    @TempDir Path folder;
    private static final String GAME = "26.4.1";

    @Test void vanillaDefaultsToAutoAndAcceptsOfflineSettings() {
        assertEquals(MinecraftAssets.Mode.AUTO, new DiscordSettings(folder, "", ignored -> null).vanilla());
        for (String option : List.of("off", "'off'", "false")) {
            assertEquals(MinecraftAssets.Mode.OFF, new DiscordSettings(folder, "vanilla-assets: " + option, ignored -> null).vanilla());
        }
        assertEquals(MinecraftAssets.Mode.LOCAL, new DiscordSettings(folder, "vanilla-assets: local", ignored -> null).vanilla());
    }

    @Test void localDiscoveryUsesExactVersionAndIgnoresCorruptArchives() throws Exception {
        var bad = Files.writeString(folder.resolve("broken.jar"), "not a zip");
        var old = Files.write(folder.resolve("old.jar"), archive("1.21.11"));
        var current = Files.write(folder.resolve("current.jar"), archive(GAME));
        MinecraftAssets.Source offline = uri -> { throw new AssertionError("Unexpected network request"); };
        var assets = new MinecraftAssets(folder, GAME, List.of(bad, old, current), offline);
        assertNull(assets.resolve(MinecraftAssets.Mode.OFF));
        assertEquals(current, assets.resolve(MinecraftAssets.Mode.AUTO));
        assertNull(new MinecraftAssets(folder, GAME, List.of(old), offline).resolve(MinecraftAssets.Mode.LOCAL));
        assertThrows(IllegalArgumentException.class, () -> new MinecraftAssets(folder, "../escape", List.of(), offline));
    }

    @Test void verifiedCacheIsReusedWithoutNetworkOrExtractingAssets() throws Exception {
        byte[] client = archive(GAME);
        var calls = new AtomicInteger();
        var assets = new MinecraftAssets(folder, GAME, List.of(), launcher(client, client, calls));
        Path cached = assets.resolve(MinecraftAssets.Mode.AUTO);
        assertArrayEquals(client, Files.readAllBytes(cached));
        assertEquals(3, calls.get());
        assertEquals(cached, assets.resolve(MinecraftAssets.Mode.AUTO));
        assertEquals(3, calls.get());
        try (var files = Files.list(cached.getParent())) { assertEquals(List.of(cached), files.toList()); }
    }

    @Test void badChecksumTruncatedDownloadAndWrongVersionNeverEnterCache() throws Exception {
        var bytes = archive(GAME);
        var modified = bytes.clone();
        modified[50] ^= 1;
        for (var corrupt : List.of(modified, new byte[1], archive("1.20.1"))) {
            var source = launcher(corrupt.length == bytes.length || corrupt.length == 1 ? bytes : corrupt, corrupt, new AtomicInteger());
            var assets = new MinecraftAssets(folder, GAME, List.of(), source);
            assertThrows(IOException.class, () -> assets.resolve(MinecraftAssets.Mode.AUTO));
            try (var files = Files.list(folder.resolve("cache"))) { assertEquals(0, files.count()); }
        }
    }

    private static byte[] archive(String version) throws IOException {
        var stream = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(stream)) {
            out.putNextEntry(new ZipEntry("version.json"));
            out.write(json(Map.of("id", version)));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("assets/minecraft/textures/item/diamond.png"));
            out.write(1);
            out.closeEntry();
        }
        return stream.toByteArray();
    }

    private static MinecraftAssets.Source launcher(byte[] expected, byte[] actual, AtomicInteger calls) throws Exception {
        byte[] metadata = json(Map.of("id", GAME, "downloads", Map.of("client", Map.of(
                "url", "https://piston-data.mojang.com/fixture/client.jar", "sha1", hash(expected), "size", expected.length))));
        byte[] manifest = json(Map.of("versions", List.of(Map.of("id", GAME, "sha1", hash(metadata),
                "url", "https://piston-meta.mojang.com/fixture/version.json"))));
        return uri -> {
            calls.incrementAndGet();
            return new ByteArrayInputStream(switch (uri.getPath()) {
                case "/mc/game/version_manifest_v2.json" -> manifest;
                case "/fixture/version.json" -> metadata;
                case "/fixture/client.jar" -> actual;
                default -> throw new AssertionError(uri);
            });
        };
    }

    private static byte[] json(Object value) { return Json.write(value).getBytes(StandardCharsets.UTF_8); }
    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
    }
}
