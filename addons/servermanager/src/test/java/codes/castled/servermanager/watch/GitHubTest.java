package codes.castled.servermanager.watch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static codes.castled.servermanager.watch.UpstreamWatchesTest.*;
import static org.junit.jupiter.api.Assertions.*;

class GitHubTest {
    @TempDir Path root;

    private Watch watch(String config) throws IOException {
        return Watch.load(Files.writeString(root.resolve("watches.yml"), config)).get("packetevents");
    }

    @Test
    void absentBaseAndRewrittenSnapshotHistoryRequireReview() throws Exception {
        var absent = watch(SNAPSHOT.replace("incorporated: \"" + BASE + "\"", ""));
        var github = new GitHub((path, etag) -> {
            if (path.contains("/compare/")) fail("No compare without a base");
            return commits(HEAD);
        });
        Comparison unknown = github.check(absent, null);
        assertTrue(unknown.pending());
        assertTrue(unknown.problem().contains("unknown base"));
        var snapshot = watch(SNAPSHOT);
        for (int code : List.of(404, 422)) {
            var missing = new GitHub((path, etag) -> path.contains("/compare/")
                    ? new GitHub.Response(code, "", "") : commits(HEAD));
            assertTrue(missing.check(snapshot, null).problem().contains("unknown base"));
        }
        var changed = new GitHub((path, etag) -> path.contains("/compare/")
                ? new GitHub.Response(200, "", DELTA.replace("behind_by\":0", "behind_by\":3")) : commits(HEAD));
        Comparison rewritten = changed.check(snapshot, null);
        assertTrue(rewritten.problem().contains("history changed"));
        assertFalse(rewritten.versionUnchanged());
        assertEquals(0, rewritten.local());
    }

    @Test
    void forkHeadIsTheBaseAndDivergenceShowsBothCommitCounts() throws Exception {
        var fork = watch(SNAPSHOT.replaceAll("(?m)^      version-.*$", "")
                .replace("kind: snapshot, path: plugins/packetevents, commit: 1234abc0",
                        "kind: fork, repo: example/packetevents, branch: fix/player")
                .replace(BASE, "a".repeat(40)));
        var paths = new ArrayList<String>();
        var github = new GitHub((path, etag) -> {
            paths.add(path);
            if (path.contains("/compare/")) {
                return new GitHub.Response(200, "", DELTA.replace("behind_by\":0", "behind_by\":3"));
            }
            return commits(path.startsWith("/repos/example/") ? BASE : HEAD);
        });
        Comparison result = github.check(fork, null);
        assertTrue(paths.get(1).contains("sha=refs%2Fheads%2Ffix%2Fplayer"));
        assertTrue(paths.get(2).contains("/compare/" + BASE + "..." + HEAD));
        assertEquals(7, result.incoming());
        assertEquals(3, result.local());
        assertTrue(result.problem().contains("diverged"));
    }

    @Test
    void resolvesPublishedReleaseAndPinnedTagWithoutTrustingDownloadUrls() throws Exception {
        var release = watch(SNAPSHOT.replace("branch: \"2.0\"", "release: latest"));
        var tag = watch(SNAPSHOT.replace("branch: \"2.0\"", "tag: v1.3.0"));
        var paths = new ArrayList<String>();
        var github = new GitHub((path, etag) -> {
            paths.add(path);
            if (path.endsWith("/releases/latest")) {
                if ("\"release\"".equals(etag)) return new GitHub.Response(304, "", "");
                return new GitHub.Response(200, "\"release\"", """
                        {"tag_name":"v1.3.0","assets":[{"browser_download_url":"https://example.org/file.jar"}]}
                        """);
            }
            return path.contains("/compare/") ? new GitHub.Response(200, "", DELTA) : commits(HEAD);
        });
        Comparison first = github.check(release, null);
        assertEquals("v1.3.0", first.tag());
        assertSame(first, github.check(release, first));
        assertEquals(HEAD, github.check(tag, null).head());
        assertEquals(6, paths.size());
        assertEquals("/repos/retrooper/packetevents/commits?sha=refs%2Ftags%2Fv1.3.0&per_page=1", paths.get(1));
        assertEquals(paths.get(1), paths.get(4));
        assertTrue(paths.stream().allMatch(p -> p.startsWith("/repos/retrooper/packetevents/")));
        assertFalse(first.notice(release).contains("v1.3.0"));
    }

    @Test
    void changedVersionOrTruncatedFileListCannotConfirmUnchangedVersion() throws Exception {
        Watch snapshot = watch(SNAPSHOT);
        for (String files : List.of("{\"filename\":\"gradle.properties\"}",
                String.join(",", Collections.nCopies(300, "{\"filename\":\"main.java\"}")))) {
            var github = new GitHub((path, etag) -> path.contains("/compare/") ? new GitHub.Response(200, "",
                    "{\"ahead_by\":1,\"behind_by\":0,\"files\":[" + files + "]}") : commits(HEAD));
            Comparison seen = github.check(snapshot, null);
            assertFalse(seen.versionUnchanged());
            assertTrue(seen.files().size() <= 6);
        }
    }

    @Test
    void invalidTransportDataAndCorruptHistoryCannotPublishAComparison() throws Exception {
        Watch snapshot = watch(SNAPSHOT);
        var malformed = new GitHub((path, etag) -> commits("not-a-sha"));
        assertThrows(IOException.class, () -> malformed.check(snapshot, null));
        Path file = Files.writeString(root.resolve("watch-state.json"), "{\"watches\":");
        assertThrows(IllegalArgumentException.class, () -> WatchState.read(file));
    }
}
