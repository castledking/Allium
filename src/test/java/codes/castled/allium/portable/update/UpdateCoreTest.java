package codes.castled.allium.portable.update;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateCoreTest {

    private static ReleaseVersion v(String raw) {
        return ReleaseVersion.parse(raw);
    }

    @Test
    void versionsOrderAsReleasesDo() {
        assertTrue(v("1.1.0").isNewerThan(v("1.0.5")));
        assertTrue(v("1.0.10").isNewerThan(v("1.0.9")));
        assertTrue(v("1.1.0").isNewerThan(v("1.1.0-beta.10")));
        assertTrue(v("1.1.0-beta.10").isNewerThan(v("1.1.0-beta.2")));
        assertTrue(v("1.1.0-rc.1").isNewerThan(v("1.1.0-beta.9")));
        assertTrue(v("0.2.20").isNewerThan(v("0.2.20a")));
        assertTrue(v("1.0.0").isNewerThan(v("0.2.20a")));
        assertEquals(v("1.0"), v("1.0.0"));
        assertEquals(v("1.0.4"), v("v1.0.4"));
        assertEquals(v("1.0.4"), v("1.0.4+mc1.14-26.3-fabric"));
        assertEquals("1.1", v("1.1.7").minorKey());
        assertTrue(v("1.1.0-beta.1").isPrerelease());
        assertFalse(v("1.1.0").isPrerelease());
        assertNull(ReleaseVersion.parse("latest"));
        assertNull(ReleaseVersion.parse(""));
        assertNull(ReleaseVersion.parse("1.x.0"));
    }

    @Test
    void jsonReadsWhatGitHubSendsAndRejectsTheRest() {
        Map<String, Object> object = MiniJson.object(MiniJson.parse(
                "{\"a\": [1, 2.5, -3e2], \"b\": {\"c\": \"x\\n\\u00e9\\\"\"}, \"d\": true, \"e\": null}"));
        assertEquals(List.of(1.0, 2.5, -300.0), object.get("a"));
        assertEquals("x\né\"", MiniJson.string(MiniJson.object(object.get("b")), "c"));
        assertTrue(MiniJson.bool(object, "d"));
        assertTrue(object.containsKey("e"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("{\"a\": 1} trailing"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("{\"a\" 1}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("[1, 2"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("[".repeat(100) + "]".repeat(100)));
    }

    @Test
    void theFeedSkipsDraftsAndUntaggedEntries() {
        List<Release> releases = Release.parseFeed("["
                + release("v1.1.0", false, false) + ","
                + release("v1.2.0", true, false) + ","
                + release("nightly", false, false) + ","
                + release("v1.1.1-beta.1", false, true) + "]");
        assertEquals(2, releases.size());
        Release first = releases.get(0);
        assertEquals("1.1.0", first.version.toString());
        assertEquals("2026-12-05", first.date());
        assertEquals("https://github.com/castledking/Allium/releases/download/v1.1.0/Allium-Paper-1.1.0.jar",
                first.asset("Allium-Paper-1.1.0.jar").url);
        assertTrue(releases.get(1).prerelease);
    }

    static String release(String tag, boolean draft, boolean prerelease) {
        String version = tag.startsWith("v") ? tag.substring(1) : tag;
        return "{\"tag_name\":\"" + tag + "\",\"name\":\"Allium " + tag + "\",\"draft\":" + draft + ",\"prerelease\":" + prerelease
                + ",\"html_url\":\"https://github.com/castledking/Allium/releases/tag/" + tag + "\""
                + ",\"published_at\":\"2026-12-05T04:35:00Z\",\"body\":\"## All platforms\\n\\n- Notes for " + version + "\""
                + ",\"assets\":[{\"name\":\"Allium-Paper-" + version + ".jar\",\"size\":10,"
                + "\"browser_download_url\":\"https://github.com/castledking/Allium/releases/download/" + tag + "/Allium-Paper-" + version + ".jar\"}]}";
    }

    private static final String NOTES = String.join("\n",
            "This release fixes **stalled** tab completion.",
            "",
            "## All platforms",
            "",
            "- `/sudo <player> <command>` (`/esudo`) runs a command. See [the docs](https://example.com).",
            "  - A nested point with §cno colour.",
            "",
            "## Paper, Spigot, Purpur, and Folia",
            "",
            "- **Ore alerts**: staff see rapid finds.",
            "",
            "## Addons",
            "",
            "- Curios keeps its cards.",
            "",
            "## Legacy Bukkit",
            "",
            "- Legacy point.",
            "",
            "## Fabric and NeoForge",
            "",
            "1. Native point.",
            "",
            "## Downloads",
            "",
            "- Put the JAR in plugins/.");

    @Test
    void releaseNotesKeepOnlyThisPlatformsSections() {
        List<String> paper = plain(ReleaseNotes.parse(NOTES, UpdatePlatform.PAPER));
        assertEquals(List.of("This release fixes stalled tab completion.", "All platforms",
                "/sudo <player> <command> (/esudo) runs a command. See the docs.", "A nested point with cno colour.",
                "Paper, Spigot, Purpur, and Folia", "Ore alerts: staff see rapid finds.", "Addons", "Curios keeps its cards."), paper);
        List<String> legacy = plain(ReleaseNotes.parse(NOTES, UpdatePlatform.LEGACY));
        assertTrue(legacy.contains("Legacy point."));
        assertFalse(legacy.contains("Ore alerts: staff see rapid finds."));
        assertFalse(legacy.contains("Curios keeps its cards."));
        List<String> fabric = plain(ReleaseNotes.parse(NOTES, UpdatePlatform.FABRIC));
        assertTrue(fabric.contains("Native point."));
        assertFalse(fabric.contains("Legacy point."));
        for (UpdatePlatform platform : UpdatePlatform.values()) {
            assertFalse(plain(ReleaseNotes.parse(NOTES, platform)).contains("Put the JAR in plugins/."));
        }
    }

    @Test
    void releaseNotesSplitBoldAndCodeAndDropLinks() {
        List<ReleaseNotes.Block> blocks = ReleaseNotes.parse(NOTES, UpdatePlatform.PAPER);
        ReleaseNotes.Block sudo = blocks.get(2);
        assertEquals(ReleaseNotes.Kind.BULLET, sudo.kind);
        assertTrue(sudo.spans.get(0).code);
        assertEquals("/sudo <player> <command>", sudo.spans.get(0).text);
        assertEquals(1, blocks.get(3).depth);
        ReleaseNotes.Block ore = blocks.get(5);
        assertTrue(ore.spans.get(0).bold);
        assertEquals("Ore alerts", ore.spans.get(0).text);
        assertFalse(ore.spans.get(1).bold);
        assertEquals(ReleaseNotes.Kind.HEADING, blocks.get(1).kind);
    }

    @Test
    void longNotesAreCapped() {
        StringBuilder notes = new StringBuilder();
        for (int i = 0; i < 200; i++) notes.append("- point ").append(i).append('\n');
        notes.append("- ").append("x".repeat(5000));
        List<ReleaseNotes.Block> blocks = ReleaseNotes.parse(notes.toString(), UpdatePlatform.PAPER);
        assertEquals(ReleaseNotes.MAX_BLOCKS + 1, blocks.size());
        assertEquals("…", blocks.get(blocks.size() - 1).plain());
        assertTrue(ReleaseNotes.parse("- " + "y".repeat(5000), UpdatePlatform.PAPER).get(0).plain().length()
                <= ReleaseNotes.MAX_BLOCK_CHARS);
    }

    @Test
    void headingsNameThePlatformsTheyCover() {
        String both = "Bukkit, Spigot, Paper, Purpur & Folia (1.20–26.3) & Legacy Bukkit (1.12.2–1.19.4)";
        assertTrue(UpdatePlatform.PAPER.coversHeading(both));
        assertTrue(UpdatePlatform.LEGACY.coversHeading(both));
        assertFalse(UpdatePlatform.FABRIC.coversHeading(both));
        assertTrue(UpdatePlatform.NEOFORGE.coversHeading("Fabric (1.14–26.3) & NeoForge (1.20.2–26.3)"));
        assertFalse(UpdatePlatform.PAPER.coversHeading("Fabric (1.14–26.3) & NeoForge (1.20.2–26.3)"));
        assertFalse(UpdatePlatform.LEGACY.coversHeading("Paper, Spigot, Purpur, and Folia"));
        assertTrue(UpdatePlatform.LEGACY.coversHeading("Highlights"));
        assertFalse(UpdatePlatform.PAPER.coversHeading("Downloads & installation"));
        assertEquals("Allium-NeoForge-1.1.0.jar", UpdatePlatform.NEOFORGE.assetName(v("1.1.0")));
    }

    @Test
    void onlyHttpsLeavesTheMachine() throws IOException {
        UpdateHttp.checkedUrl("https://api.github.com/repos/castledking/Allium/releases");
        UpdateHttp.checkedUrl("http://127.0.0.1:8080/releases");
        UpdateHttp.checkedUrl("http://localhost:8080/releases");
        assertThrows(IOException.class, () -> UpdateHttp.checkedUrl("http://github.com/castledking/Allium"));
        assertThrows(IOException.class, () -> UpdateHttp.checkedUrl("ftp://github.com/x"));
        assertThrows(IOException.class, () -> UpdateHttp.checkedUrl("https:///nohost"));
    }

    private static List<String> plain(List<ReleaseNotes.Block> blocks) {
        return blocks.stream().map(ReleaseNotes.Block::plain).toList();
    }
}
