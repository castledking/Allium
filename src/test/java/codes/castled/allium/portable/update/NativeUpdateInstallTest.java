package codes.castled.allium.portable.update;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class NativeUpdateInstallTest {
    @TempDir Path directory;
    private final Map<String, Path> downloads = new HashMap<>();
    private Path installed;
    private Path original;
    private Path upgrade;

    @BeforeEach void files() throws IOException {
        Files.createDirectory(directory.resolve("mods"));
        installed = directory.resolve("mods/server-allium.jar");
        original = jar("1.0.5", "current.jar", true);
        upgrade = jar("1.1.0", "upgrade.jar", true);
        Files.copy(original, installed);
    }

    @Test void stagesInstallsAndRestoresTheActualPreviousJar() throws Exception {
        var first = install("1.0.5", true);
        var outcome = first.stage(release(upgrade), null);
        assertTrue(outcome.ok, outcome.message);
        assertEquals("1.1.0", first.staged());
        assertSameContents(original, installed);

        // A new process can pick up the journal left by the previous process.
        var reopened = install("1.0.5", true);
        reopened.installAtShutdown();
        assertSameContents(upgrade, installed);
        var updated = install("1.1.0", true);
        assertNull(updated.staged());
        assertTrue(updated.rollback());
        assertSameContents(upgrade, installed);
        updated.installAtShutdown();
        assertSameContents(original, installed);
        assertNull(install("1.0.5", true).staged());
    }

    @Test void manualInstallKeepsTheVerifiedJarAvailableAndCanBeCancelled() throws Exception {
        var first = install("1.0.5", false);
        assertTrue(first.stage(release(upgrade), null).ok);
        first.installAtShutdown();
        assertSameContents(original, installed);
        assertSameContents(upgrade, first.candidate());

        var reopened = install("1.0.5", false);
        assertEquals("1.1.0", reopened.staged());
        assertFalse(reopened.rollback());
        assertFalse(Files.exists(reopened.candidate()));
        assertNull(install("1.0.5", false).staged());
    }

    @Test void refusesAnUnusableArtifactAndACandidateChangedAfterVerification() throws Exception {
        var first = install("1.0.5", true);
        var rejected = first.stage(release(jar("1.1.0", "missing-bootstrap.jar", false)), null);
        assertFalse(rejected.ok);
        assertTrue(rejected.message.contains("missing its main class"), rejected.message);
        assertNull(first.staged());

        assertTrue(first.stage(release(upgrade), null).ok);
        Files.writeString(first.candidate(), "tampered after verification");
        first.installAtShutdown();
        assertSameContents(original, installed);
        assertNull(install("1.0.5", true).staged());
    }

    @Test void nativeReleaseRequestsUseGitHubOrTheLocalTestFeed() throws Exception {
        assertNotNull(UpdateHttp.checkedUrl("https://api.github.com/repos/castledking/Allium/releases", true));
        assertNotNull(UpdateHttp.checkedUrl("https://release-assets.githubusercontent.com/example", true));
        assertNotNull(UpdateHttp.checkedUrl("http://127.0.0.1:24400/releases", true));
        assertThrows(IOException.class, () -> UpdateHttp.checkedUrl("https://github.com.example.invalid/release", true));
        assertThrows(IOException.class, () -> UpdateHttp.checkedUrl("http://github.com/castledking/Allium/releases", true));
    }

    @Test void rejectsFabricReleaseThatReferencesAMissingNestedJar() throws Exception {
        var first = install("1.0.5", true);
        Path broken = jar("1.1.0", "missing-nested-jar.jar", true, true);
        var rejected = first.stage(release(broken), null);
        assertFalse(rejected.ok);
        assertTrue(rejected.message.contains("missing a declared nested JAR"), rejected.message);
        assertNull(first.staged());
        assertSameContents(original, installed);
    }

    private NativeUpdateInstall install(String version, boolean automatic) {
        UpdateHttp http = new UpdateHttp("test") {
            @Override public void download(String url, File target, long limit, Progress progress) throws IOException {
                Files.copy(downloads.get(url), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        };
        var service = new UpdateService(directory.toFile(), version, UpdatePlatform.FABRIC, http);
        return new NativeUpdateInstall(service, installed, directory.resolve("mods"), automatic, ignored -> {});
    }

    private Release release(Path jar) throws IOException {
        var version = ReleaseVersion.parse("1.1.0");
        String asset = UpdatePlatform.FABRIC.assetName(version);
        Path sums = directory.resolve(UpdateStager.CHECKSUMS);
        Files.writeString(sums, UpdateStager.sha256(jar.toFile()) + "  " + asset + "\n");
        downloads.put("jar", jar);
        downloads.put("sums", sums);
        return new Release("v1.1.0", version, "Allium", "", false, "", "", List.of(
                new Release.Asset(asset, "jar", Files.size(jar)),
                new Release.Asset(UpdateStager.CHECKSUMS, "sums", Files.size(sums))));
    }

    private Path jar(String version, String name, boolean main) throws IOException {
        return jar(version, name, main, false);
    }

    private Path jar(String version, String name, boolean main, boolean missingDependency) throws IOException {
        Path file = directory.resolve(name);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("fabric.mod.json"));
            String jars = missingDependency ? ",\"jars\":[{\"file\":\"META-INF/jars/allium-core-1.1.0.jar\"}]" : "";
            String json = "{\"id\":\"allium\",\"version\":\"" + version + "\",\"entrypoints\":{" +
                    "\"server\":[\"codes.castled.allium.fabric.bootstrap.FabricBootstrap\"]}" + jars + "}";
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (main) {
                zip.putNextEntry(new ZipEntry("codes/castled/allium/fabric/bootstrap/FabricBootstrap.class"));
                zip.write(new byte[]{1, 2, 3});
                zip.closeEntry();
            }
        }
        return file;
    }

    private static void assertSameContents(Path expected, Path actual) throws IOException {
        assertArrayEquals(Files.readAllBytes(expected), Files.readAllBytes(actual));
    }
}
