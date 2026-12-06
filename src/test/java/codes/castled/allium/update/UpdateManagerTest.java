package codes.castled.allium.update;

import codes.castled.allium.portable.update.Release;
import codes.castled.allium.portable.update.ReleaseVersion;
import codes.castled.allium.portable.update.UpdatePlatform;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateManagerTest {

    @TempDir
    Path tempDir;

    @Test
    void stagedAddonNamesParseOnlyForOfficialAddons() {
        UpdateManager.StagedAddon crops = UpdateManager.StagedAddon.parse("Addon-Crops-1.1.0.jar");
        assertEquals("crops", crops.key());
        assertEquals(ReleaseVersion.parse("1.1.0"), crops.version());
        assertEquals(ReleaseVersion.parse("1.1.0-beta.2"), UpdateManager.StagedAddon.parse("Addon-PartyLocator-1.1.0-beta.2.jar").version());
        assertNull(UpdateManager.StagedAddon.parse("Addon-Unknown-1.1.0.jar"));
        assertNull(UpdateManager.StagedAddon.parse("Addon-Crops.jar"));
        assertNull(UpdateManager.StagedAddon.parse("Crops-1.1.0.jar"));
        assertNull(UpdateManager.StagedAddon.parse("Addon-Crops-banana.jar"));
    }

    @Test
    void stagedAddonsInstallOnlyWithTheMatchingCore() throws Exception {
        Path data = tempDir.resolve("Allium");
        Path staged = data.resolve("updates/staged-addons");
        Path addons = data.resolve("addons");
        writeAddon(addons.resolve("Addon-Crops-1.0.5.jar"), "Crops", "1.0.5");
        writeAddon(staged.resolve("Addon-Crops-1.1.0.jar"), "Crops", "1.1.0");
        writeAddon(staged.resolve("Addon-Curios-1.0.4.jar"), "Curios", "1.0.4");
        writeAddon(staged.resolve("Addon-Menus-1.2.0.jar"), "Menus", "1.2.0");
        List<String> log = new ArrayList<>();

        // The old core started again (the update folder swap did not happen): nothing moves yet.
        UpdateManager.installStagedAddons(data.toFile(), "1.0.5", log::add);
        assertTrue(Files.exists(staged.resolve("Addon-Crops-1.1.0.jar")));
        assertTrue(Files.exists(addons.resolve("Addon-Crops-1.0.5.jar")));

        UpdateManager.installStagedAddons(data.toFile(), "1.1.0", log::add);
        assertTrue(Files.exists(addons.resolve("Addon-Crops-1.1.0.jar")), "the matching addon moves in");
        assertFalse(Files.exists(addons.resolve("Addon-Crops-1.0.5.jar")), "and replaces the older JAR");
        assertFalse(Files.exists(staged.resolve("Addon-Curios-1.0.4.jar")), "an older staged addon is dropped");
        assertFalse(Files.exists(addons.resolve("Addon-Curios-1.0.4.jar")));
        assertTrue(Files.exists(staged.resolve("Addon-Menus-1.2.0.jar")), "a newer one waits for its core");
        assertEquals(List.of("Installed the updated Addon-Crops-1.1.0.jar."), log);
    }

    @Test
    void updateMessagesNeverUseTheGlobalVersionPlaceholder() {
        // MessageManager fills {version} with the running plugin version before any replacement, so a
        // release number passed as {version} would always read as the running one.
        for (codes.castled.allium.message.Messages message : codes.castled.allium.message.Messages.values()) {
            String key = message.getKey();
            if (key.startsWith("core.update.") || key.startsWith("core.changelog.")) {
                assertFalse(message.getDefault().contains("{version}"), key);
            }
        }
    }

    @Test
    void settingsClampTheIntervalAndReadTheChannel() {
        YamlConfiguration config = new YamlConfiguration();
        assertEquals(UpdateManager.Settings.DEFAULTS, UpdateManager.Settings.read(config));
        config.set("updates.check", false);
        config.set("updates.channel", "BETA");
        config.set("updates.check-interval-hours", 0.01);
        config.set("updates.feed-url", "  ");
        UpdateManager.Settings settings = UpdateManager.Settings.read(config);
        assertFalse(settings.check());
        assertTrue(settings.beta());
        assertEquals(3_600_000L, settings.intervalMillis());
        assertNull(settings.feedUrl());
        config.set("updates.check-interval-hours", 10_000);
        config.set("updates.feed-url", "http://127.0.0.1:8080/releases.json");
        settings = UpdateManager.Settings.read(config);
        assertEquals(168 * 3_600_000L, settings.intervalMillis());
        assertEquals("http://127.0.0.1:8080/releases.json", settings.feedUrl());
    }

    @Test
    void agoReadsLikeAClock() {
        long now = System.currentTimeMillis();
        assertEquals("just now", UpdateManager.ago(now));
        assertEquals("5 min ago", UpdateManager.ago(now - 5 * 60_000L - 500));
        assertEquals("3 h ago", UpdateManager.ago(now - 3 * 3_600_000L - 500));
        assertEquals("4 days ago", UpdateManager.ago(now - 4 * 86_400_000L - 500));
    }

    @Test
    void releaseLinesKeepNotesLiteralAndHeadersFormatted() {
        Release release = release("v1.1.0", "Allium v1.1.0 — Updates in game", """
                ## Paper and Spigot
                - **New:** `/allium update` &cdownloads the next release
                  - nested
                ## Fabric
                - only on Fabric
                """);
        List<ChangelogView.Line> lines = ChangelogView.releaseLines(List.of(release), UpdatePlatform.PAPER, r -> "&dAllium " + r.version);
        assertEquals(ChangelogView.Style.RELEASE, lines.get(0).style());
        assertTrue(lines.get(0).formatted());
        assertEquals("Updates in game", lines.get(1).plain());
        assertEquals(ChangelogView.Style.HEADING, lines.get(2).style());
        ChangelogView.Line bullet = lines.get(3);
        assertFalse(bullet.formatted(), "release notes never parse colour codes");
        assertEquals("New: /allium update &cdownloads the next release", bullet.plain());
        assertTrue(bullet.runs().get(0).bold());
        assertTrue(bullet.runs().stream().anyMatch(run -> run.code() && run.text().equals("/allium update")));
        assertEquals(1, lines.get(4).depth());
        assertTrue(lines.stream().noneMatch(line -> line.plain().contains("only on Fabric")));
    }

    @Test
    void subtitlesComeFromTheTitleAfterADash() {
        assertEquals("Tab fixes", ChangelogView.subtitle("Allium v1.0.5 — Tab fixes"));
        assertEquals("Tab fixes", ChangelogView.subtitle("Allium v1.0.5 - Tab fixes"));
        assertEquals("", ChangelogView.subtitle("Allium v1.0.5"));
        assertEquals("", ChangelogView.subtitle(null));
        assertEquals("ab", ChangelogView.subtitle("x — a§b"));
    }

    @Test
    void bookPagesFitAndEndWithTheButtons() {
        StringBuilder notes = new StringBuilder();
        for (int i = 0; i < 40; i++) notes.append("- change number ").append(i).append(" with a few more words\n");
        ChangelogView view = new ChangelogView("&dWhat's new", ChangelogView.releaseLines(
                List.of(release("v1.1.0", "Allium v1.1.0", notes.toString())), UpdatePlatform.PAPER, r -> "&dAllium " + r.version),
                List.of(new ChangelogView.Button("&aDownload", "&7hover", "/allium update download", null),
                        new ChangelogView.Button("&7Close", null, null, null)));
        List<BaseComponent[]> pages = ChangelogScreens.pages(view);
        assertTrue(pages.size() > 5, "40 bullets need several pages");
        for (BaseComponent[] page : pages) {
            long lines = TextComponent.toPlainText(page).chars().filter(c -> c == '\n').count();
            assertTrue(lines <= 14, "a page has at most 14 lines: " + lines);
        }
        BaseComponent[] last = pages.get(pages.size() - 1);
        String text = TextComponent.toPlainText(last);
        assertTrue(text.contains("» Download"), text);
        assertFalse(text.contains("Close"), "a close button is pointless in a book");
        boolean clickable = false;
        for (BaseComponent component : last) {
            ClickEvent click = component.getClickEvent();
            if (click != null && click.getValue().equals("/allium update download")) clickable = true;
        }
        assertTrue(clickable);
    }

    @Test
    void aVeryLongParagraphIsSplitAcrossPages() {
        String paragraph = "word ".repeat(400).trim();
        ChangelogView view = new ChangelogView("&dTitle", ChangelogView.releaseLines(
                List.of(release("v1.1.0", "Allium v1.1.0", paragraph)), UpdatePlatform.PAPER, r -> "&d" + r.version), List.of());
        List<BaseComponent[]> pages = ChangelogScreens.pages(view);
        assertTrue(pages.size() >= 2);
        StringBuilder all = new StringBuilder();
        for (BaseComponent[] page : pages) all.append(TextComponent.toPlainText(page));
        // ReleaseNotes caps a block at 600 characters; every kept word survives the split.
        assertTrue(all.toString().replace("\n", " ").contains("word word word"));
    }

    private static Release release(String tag, String title, String body) {
        String json = "[{\"tag_name\":\"" + tag + "\",\"name\":\"" + title + "\",\"body\":" + quote(body)
                + ",\"html_url\":\"https://github.com/castledking/Allium/releases/tag/" + tag + "\",\"published_at\":\"2026-12-05T10:00:00Z\",\"assets\":[]}]";
        return Release.parseFeed(json).get(0);
    }

    private static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    private static void writeAddon(Path target, String name, String version) throws Exception {
        Files.createDirectories(target.getParent());
        String main = "codes.castled.test." + name;
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(target))) {
            out.putNextEntry(new JarEntry("plugin.yml"));
            out.write(("name: " + name + "\nmain: " + main + "\nversion: '" + version + "'\ndepend: [Allium]\nallium-api: '^1.1'\nallium-addon-dir: true\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new JarEntry(main.replace('.', '/') + ".class"));
            out.write(new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
            out.closeEntry();
        }
        assertTrue(new File(target.toString()).isFile());
    }
}
