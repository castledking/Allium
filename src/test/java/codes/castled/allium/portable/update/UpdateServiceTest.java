package codes.castled.allium.portable.update;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateServiceTest {

    /** Serves a fixed feed and fixed files, counting requests; no network. */
    static final class FakeHttp extends UpdateHttp {
        String feed;
        String etag = "\"one\"";
        int feedRequests;
        String lastEtagSent;
        final Map<String, byte[]> files = new HashMap<>();
        final List<String> downloads = new ArrayList<>();

        FakeHttp() {
            super("test");
        }

        @Override
        public Text getText(String url, String etag, int maxBytes) {
            feedRequests++;
            lastEtagSent = etag;
            if (etag != null && etag.equals(this.etag)) return new Text(304, null, etag);
            return new Text(200, feed, this.etag);
        }

        @Override
        public void download(String url, File target, long maxBytes, Progress progress) throws IOException {
            downloads.add(url);
            byte[] bytes = files.get(url);
            if (bytes == null) throw new IOException("HTTP 404 from github.com");
            if (bytes.length > maxBytes) throw new IOException("too large");
            Files.write(target.toPath(), bytes);
        }
    }

    private static String feed(String... versions) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < versions.length; i++) {
            if (i > 0) out.append(',');
            String version = versions[i];
            out.append(UpdateCoreTest.release("v" + version, false, version.contains("-")));
        }
        return out.append(']').toString();
    }

    private static UpdateService service(Path dir, String version, FakeHttp http) {
        UpdateService service = new UpdateService(dir.toFile(), version, UpdatePlatform.PAPER, http);
        service.load();
        return service;
    }

    @Test
    void bundledNotesShowTheInstalledPlatformsHighlightsWithoutAReleaseFeed(@TempDir Path dir) {
        Map<UpdatePlatform, List<String>> headings = Map.of(
                UpdatePlatform.PAPER, List.of("All platforms", "Paper, Spigot, Purpur and Folia"),
                UpdatePlatform.LEGACY, List.of("All platforms", "Legacy Bukkit"),
                UpdatePlatform.FABRIC, List.of("All platforms", "Fabric and NeoForge", "Fabric"),
                UpdatePlatform.NEOFORGE, List.of("All platforms", "Fabric and NeoForge", "NeoForge"));
        for (UpdatePlatform platform : UpdatePlatform.values()) {
            FakeHttp http = new FakeHttp();
            UpdateService installed = new UpdateService(dir.resolve(platform.name()).toFile(), "1.0.6+test", platform, http);
            installed.load();
            assertEquals(List.of("1.0.6"), versions(installed.unreviewed("admin")));
            Release notes = installed.find("v1.0.6");
            assertEquals(headings.get(platform), ReleaseNotes.parse(notes.body, platform).stream()
                    .filter(block -> block.kind == ReleaseNotes.Kind.HEADING)
                    .map(ReleaseNotes.Block::plain).toList());
            assertTrue(installed.available().isEmpty());
            assertTrue(installed.releases().isEmpty());
            assertEquals(0, http.feedRequests);
            installed.markReviewed("admin");
            assertTrue(installed.unreviewed("admin").isEmpty());
            assertEquals(notes, installed.find("1.0.6"));
        }
    }

    @Test
    void theFeedSuppliesReleaseMetadataAndEarlierHistoryForBundledNotes(@TempDir Path dir) throws IOException {
        FakeHttp http = new FakeHttp();
        http.feed = feed("1.0.5");
        UpdateService old = service(dir, "1.0.5", http);
        old.refresh();
        old.markReviewed("admin");
        assertNull(old.find("1.0.6"));

        UpdateService installed = service(dir, "1.0.6", http);
        assertEquals(List.of("1.0.6", "1.0.5"), versions(installed.unreviewed("other")));
        assertEquals(List.of("1.0.6"), versions(installed.unreviewed("admin")));
        http.etag = "\"two\"";
        http.feed = feed("1.1.0", "1.0.6", "1.0.5");
        installed.refresh();
        Release release = installed.find("1.0.6");
        assertEquals("https://github.com/castledking/Allium/releases/tag/v1.0.6", release.pageUrl);
        assertTrue(release.body.contains("Dynamic signs and click actions."));
        assertEquals(List.of("1.0.6"), versions(installed.unreviewed("admin")));
        assertEquals(List.of("1.1.0"), versions(installed.available()));
    }

    @Test
    void theRunningReleaseIsShownOnceThenEachUpdateShowsWhatWasMissed(@TempDir Path dir) throws IOException {
        FakeHttp http = new FakeHttp();
        http.feed = feed("1.1.2", "1.1.1", "1.1.0", "1.0.5");
        UpdateService first = service(dir, "1.1.0", http);
        first.refresh();
        assertEquals(List.of("1.1.0"), versions(first.unreviewed("admin")));
        first.markReviewed("admin");
        assertTrue(first.unreviewed("admin").isEmpty());
        assertEquals(List.of("1.1.2", "1.1.1"), versions(first.available()));
        assertEquals("1.1.2", first.latest().version.toString());

        // The server restarts on 1.1.2 with the cached feed and no network.
        UpdateService updated = service(dir, "1.1.2", new FakeHttp());
        assertEquals(List.of("1.1.2", "1.1.1"), versions(updated.unreviewed("admin")));
        // An admin who never opened a changelog sees everything since the updater arrived.
        assertEquals(List.of("1.1.2", "1.1.1", "1.1.0"), versions(updated.unreviewed("other")));
        assertNull(updated.latest());
    }

    @Test
    void anUnchangedFeedIsNotDownloadedAgain(@TempDir Path dir) throws IOException {
        FakeHttp http = new FakeHttp();
        http.feed = feed("1.1.1", "1.1.0");
        UpdateService service = service(dir, "1.1.0", http);
        assertTrue(service.refresh());
        assertFalse(service.refresh());
        assertEquals("\"one\"", http.lastEtagSent);
        assertEquals("1.1.1", service.latest().version.toString());
        assertTrue(service.lastCheck() > 0);
    }

    @Test
    void betasOnlyShowOnTheBetaChannel(@TempDir Path dir) throws IOException {
        FakeHttp http = new FakeHttp();
        http.feed = feed("1.2.0-beta.1", "1.1.0");
        UpdateService service = service(dir, "1.1.0", http);
        service.refresh();
        assertNull(service.latest());
        service.configure(null, true);
        assertEquals("1.2.0-beta.1", service.latest().version.toString());
    }

    @Test
    void dontShowAgainLastsUntilTheNextMinorVersion(@TempDir Path dir) throws IOException {
        FakeHttp http = new FakeHttp();
        http.feed = feed("1.1.1", "1.1.0");
        UpdateService service = service(dir, "1.1.0", http);
        service.refresh();
        service.mute("admin");
        assertTrue(service.isMuted("admin"));
        assertTrue(service.unreviewed("admin").isEmpty());
        http.feed = feed("1.1.3", "1.1.1", "1.1.0");
        http.etag = "\"two\"";
        service.refresh();
        assertTrue(service.isMuted("admin"));
        http.feed = feed("1.2.0", "1.1.3", "1.1.1", "1.1.0");
        http.etag = "\"three\"";
        service.refresh();
        assertFalse(service.isMuted("admin"));
    }

    @Test
    void longHistoriesAreCapped(@TempDir Path dir) throws IOException {
        FakeHttp http = new FakeHttp();
        http.feed = feed("1.1.8", "1.1.7", "1.1.6", "1.1.5", "1.1.4", "1.1.3", "1.1.2", "1.1.1", "1.1.0");
        UpdateService service = service(dir, "1.1.0", http);
        service.refresh();
        UpdateService.Digest available = service.available();
        assertEquals(UpdateService.MAX_SHOWN, available.releases.size());
        assertEquals(3, available.omitted);
        assertEquals("1.1.8", available.releases.get(0).version.toString());
    }

    // --- Staging ---

    private static byte[] pluginJar(String name, String version, boolean withMain) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("plugin.yml"));
            zip.write(("name: " + name + "\nversion: '" + version + "'\nmain: codes.castled.Main\napi-version: '1.20'\n")
                    .getBytes(StandardCharsets.UTF_8));
            if (withMain) {
                zip.putNextEntry(new ZipEntry("codes/castled/Main.class"));
                zip.write(new byte[]{(byte) 0xCA, (byte) 0xFE});
            }
        }
        return bytes.toByteArray();
    }

    private static String feedWithAssets(String version, Map<String, byte[]> assets, FakeHttp http) {
        String base = "https://github.com/castledking/Allium/releases/download/v" + version + "/";
        StringBuilder sums = new StringBuilder();
        StringBuilder list = new StringBuilder();
        for (Map.Entry<String, byte[]> asset : assets.entrySet()) {
            http.files.put(base + asset.getKey(), asset.getValue());
            sums.append(sha(asset.getValue())).append("  ").append(asset.getKey()).append('\n');
            list.append("{\"name\":\"").append(asset.getKey()).append("\",\"browser_download_url\":\"")
                    .append(base).append(asset.getKey()).append("\"},");
        }
        http.files.put(base + "SHA256SUMS.txt", sums.toString().getBytes(StandardCharsets.UTF_8));
        list.append("{\"name\":\"SHA256SUMS.txt\",\"browser_download_url\":\"").append(base).append("SHA256SUMS.txt\"}");
        return "[{\"tag_name\":\"v" + version + "\",\"body\":\"\",\"assets\":[" + list + "]}]";
    }

    private static String sha(byte[] bytes) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Test
    void aVerifiedReleaseIsStagedWithItsAddonsAndTheOldJarIsKept(@TempDir Path dir) throws IOException {
        FakeHttp http = new FakeHttp();
        Map<String, byte[]> assets = new HashMap<>();
        assets.put("Allium-Paper-1.1.1.jar", pluginJar("Allium", "1.1.1", true));
        assets.put("Addon-Crops-1.1.1.jar", pluginJar("Addon-Crops", "1.1.1", true));
        http.feed = feedWithAssets("1.1.1", assets, http);
        UpdateService service = service(dir, "1.1.0", http);
        service.refresh();
        File running = dir.resolve("plugins/Allium-Paper-1.1.0.jar").toFile();
        running.getParentFile().mkdirs();
        Files.write(running.toPath(), new byte[]{1, 2, 3});
        File target = dir.resolve("plugins/update/Allium-Paper-1.1.0.jar").toFile();
        File addons = dir.resolve("staged-addons").toFile();

        UpdateStager.Outcome outcome = service.stage(service.latest(), running, target,
                List.of(new UpdateStager.Extra("Addon-Crops-1.1.1.jar", "Addon-Crops", addons)), null);

        assertTrue(outcome.ok, outcome.message);
        assertArrayEquals(assets.get("Allium-Paper-1.1.1.jar"), Files.readAllBytes(target.toPath()));
        assertTrue(new File(addons, "Addon-Crops-1.1.1.jar").isFile());
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(dir.resolve("updates/previous/Allium-Paper-1.1.0.jar")));
        assertEquals("1.1.1", service.staged());
        assertEquals(List.of(), leftovers(dir.resolve("updates")));

        // Rollback puts the old JAR back in the update folder.
        Files.delete(target.toPath());
        assertTrue(UpdateStager.rollback(service.dir(), running, target).ok);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(target.toPath()));
    }

    @Test
    void aJarThatFailsAnyCheckStagesNothing(@TempDir Path dir) throws IOException {
        File running = dir.resolve("Allium-Paper-1.1.0.jar").toFile();
        Files.write(running.toPath(), new byte[]{1});
        File target = dir.resolve("update/Allium-Paper-1.1.0.jar").toFile();

        // Wrong checksum.
        FakeHttp tampered = new FakeHttp();
        Map<String, byte[]> assets = new HashMap<>();
        assets.put("Allium-Paper-1.1.1.jar", pluginJar("Allium", "1.1.1", true));
        tampered.feed = feedWithAssets("1.1.1", assets, tampered);
        tampered.files.put("https://github.com/castledking/Allium/releases/download/v1.1.1/Allium-Paper-1.1.1.jar",
                pluginJar("Allium", "1.1.1", false));
        UpdateService one = service(dir.resolve("a"), "1.1.0", tampered);
        one.refresh();
        UpdateStager.Outcome mismatch = one.stage(one.latest(), running, target, List.of(), null);
        assertFalse(mismatch.ok);
        assertTrue(mismatch.message.contains("checksum mismatch"), mismatch.message);

        // Right checksum, wrong declared version.
        FakeHttp mislabelled = new FakeHttp();
        Map<String, byte[]> wrongVersion = new HashMap<>();
        wrongVersion.put("Allium-Paper-1.1.1.jar", pluginJar("Allium", "1.0.0", true));
        mislabelled.feed = feedWithAssets("1.1.1", wrongVersion, mislabelled);
        UpdateService two = service(dir.resolve("b"), "1.1.0", mislabelled);
        two.refresh();
        UpdateStager.Outcome version = two.stage(two.latest(), running, target, List.of(), null);
        assertFalse(version.ok);
        assertTrue(version.message.contains("declares version"), version.message);

        // Right checksum, not Allium.
        FakeHttp impostor = new FakeHttp();
        Map<String, byte[]> other = new HashMap<>();
        other.put("Allium-Paper-1.1.1.jar", pluginJar("Essentials", "1.1.1", true));
        impostor.feed = feedWithAssets("1.1.1", other, impostor);
        UpdateService three = service(dir.resolve("c"), "1.1.0", impostor);
        three.refresh();
        assertFalse(three.stage(three.latest(), running, target, List.of(), null).ok);

        assertFalse(target.exists());
        assertNull(one.staged());
    }

    @Test
    void stagingNeedsANewerRelease(@TempDir Path dir) throws IOException {
        FakeHttp http = new FakeHttp();
        http.feed = feed("1.1.0");
        UpdateService service = service(dir, "1.1.0", http);
        service.refresh();
        UpdateStager.Outcome outcome = service.stage(service.find("1.1.0"), dir.toFile(), dir.resolve("x.jar").toFile(), List.of(), null);
        assertFalse(outcome.ok);
        assertTrue(http.downloads.isEmpty());
    }

    private static List<String> leftovers(Path updates) throws IOException {
        try (var files = Files.list(updates)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.startsWith(".")).toList();
        }
    }

    private static List<String> versions(UpdateService.Digest digest) {
        return digest.releases.stream().map(r -> r.version.toString()).toList();
    }
}
