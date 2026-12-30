package codes.castled.allium.discord.bridge;

import codes.castled.allium.pack.Json;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.ZipFile;

/** Finds the running version's client resources. Client code is never loaded or executed. */
final class MinecraftAssets {
    enum Mode { AUTO, LOCAL, OFF }
    private static final URI MANIFEST = URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    private static final int MAX_METADATA = 4 << 20;
    private static final long MAX_CLIENT = 160L << 20;
    private final Path folder;
    private final String version;
    private final List<Path> candidates;
    private final Source source;

    @FunctionalInterface interface Source { InputStream open(URI uri) throws IOException; }

    static MinecraftAssets forServer(Path root, String version) {
        Path home = Path.of(System.getProperty("user.home"));
        Path data = Path.of(System.getenv().getOrDefault("APPDATA", home.toString()));
        Path gradle = Path.of(System.getenv().getOrDefault("GRADLE_USER_HOME", home.resolve(".gradle").toString())).resolve("caches");
        String jar = "versions/" + version + "/" + version + ".jar";
        String prism = "PrismLauncher/libraries/com/mojang/minecraft/" + version + "/minecraft-" + version + "-client.jar";
        var files = List.of(home.resolve(".minecraft").resolve(jar), data.resolve(".minecraft").resolve(jar),
                home.resolve("Library/Application Support/minecraft").resolve(jar),
                home.resolve(".local/share").resolve(prism), data.resolve(prism),
                home.resolve("Library/Application Support").resolve(prism),
                home.resolve(".var/app/org.prismlauncher.PrismLauncher/data").resolve(prism),
                gradle.resolve("fabric-loom/" + version + "/minecraft-client.jar"),
                gradle.resolve("neoformruntime/artifacts/minecraft_" + version + "_client.jar"),
                gradle.resolve("minecraftforge/forgegradle/mavenizer/caches/minecraft_tasks/" + version + "/client.jar"));
        return new MinecraftAssets(root, version, files, MinecraftAssets::open);
    }

    MinecraftAssets(Path root, String version, List<Path> candidates, Source source) {
        if (!version.matches("[a-zA-Z0-9][a-zA-Z0-9._+-]{0,63}")) throw new IllegalArgumentException("Invalid game version");
        this.folder = root.resolve("cache");
        this.version = version;
        this.candidates = candidates;
        this.source = source;
    }

    Path resolve(Mode mode) throws IOException {
        if (mode == Mode.OFF) return null;
        Path cached = folder.resolve("minecraft-" + version + ".zip");
        if (matches(cached)) return cached;
        for (Path path : candidates) if (matches(path)) return path;
        if (mode == Mode.LOCAL) return null;

        var manifest = json(read(MANIFEST, MAX_METADATA));
        Map<?, ?> match = null;
        if (manifest.get("versions") instanceof List<?> versions) {
            for (Object value : versions) {
                if (value instanceof Map<?, ?> record && version.equals(record.get("id"))) {
                    match = record;
                    break;
                }
            }
        }
        if (match == null) throw new IOException("Minecraft version missing from launcher manifest");
        byte[] metadata = read(endpoint(match, "piston-meta.mojang.com"), MAX_METADATA);
        verify(match, sha1().digest(metadata));
        var details = json(metadata);
        if (!version.equals(details.get("id")) || !(details.get("downloads") instanceof Map<?, ?> downloads)
                || !(downloads.get("client") instanceof Map<?, ?> client) || !(client.get("size") instanceof Number length)
                || length.longValue() <= 0 || length.longValue() > MAX_CLIENT) throw new IOException("Invalid client manifest");

        Files.createDirectories(folder);
        Path partial = Files.createTempFile(folder, "client-", ".part");
        try {
            MessageDigest digest = sha1();
            try (var input = source.open(endpoint(client, "piston-data.mojang.com"));
                 var output = Files.newOutputStream(partial)) {
                byte[] buffer = new byte[32768];
                long total = 0;
                for (int read; (read = input.read(buffer)) != -1;) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    if ((total += read) > length.longValue()) throw new IOException("Client exceeds expected size");
                    digest.update(buffer, 0, read);
                    output.write(buffer, 0, read);
                }
                if (total != length.longValue()) throw new IOException("Incomplete client");
            }
            verify(client, digest.digest());
            if (!matches(partial)) throw new IOException("Missing client textures");
            return Files.move(partial, cached, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(partial); }
    }

    private boolean matches(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_CLIENT) return false;
            try (var zip = new ZipFile(file.toFile())) {
                var metadata = zip.getEntry("version.json");
                if (metadata == null || zip.getEntry("assets/minecraft/textures/item/diamond.png") == null) return false;
                try (var input = zip.getInputStream(metadata)) {
                    return version.equals(json(input.readNBytes(65536)).get("id"));
                }
            }
        } catch (IOException | RuntimeException invalid) { return false; }
    }

    private static URI endpoint(Map<?, ?> entry, String host) throws IOException {
        URI uri = URI.create(String.valueOf(entry.get("url")));
        if (!"https".equals(uri.getScheme()) || !host.equals(uri.getRawAuthority()))
            throw new IOException("Unrecognized launcher endpoint");
        return uri;
    }

    private static InputStream open(URI uri) throws IOException {
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("User-Agent", "Allium-Discord");
        if (connection.getResponseCode() != 200) {
            connection.disconnect();
            throw new IOException("Launcher resource unavailable");
        }
        return connection.getInputStream();
    }

    private byte[] read(URI url, int limit) throws IOException {
        try (InputStream in = source.open(url)) {
            byte[] data = in.readNBytes(limit + 1);
            if (data.length > limit) throw new IOException("Launcher metadata too large");
            return data;
        }
    }

    private static Map<String, Object> json(byte[] data) {
        return Json.parseObject(new String(data, StandardCharsets.UTF_8));
    }

    // Compare files with the checksums published by the official launcher manifest.
    private static MessageDigest sha1() {
        try { return MessageDigest.getInstance("SHA-1"); }
        catch (NoSuchAlgorithmException missing) { throw new IllegalStateException(missing); }
    }

    private static void verify(Map<?, ?> entry, byte[] digest) throws IOException {
        if (!HexFormat.of().formatHex(digest).equals(entry.get("sha1"))) throw new IOException("Launcher checksum mismatch");
    }
}
