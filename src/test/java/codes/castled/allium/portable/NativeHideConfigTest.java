package codes.castled.allium.portable;

import codes.castled.allium.hide.HidePolicyEngine;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NativeHideConfigTest {
    private static List<String> bundled() throws Exception {
        return Files.readAllLines(Paths.get("src/main/resources/modules/hide.yml"));
    }

    @Test
    void readsTheBundledFileAsPaperDoes() throws Exception {
        NativeHideConfig config = NativeHideConfig.read(bundled());
        assertFalse(config.enabled);
        assertTrue(config.useResolver);
        assertEquals(Arrays.asList("default", "moderator", "admin"), config.groupNames());
        assertTrue(config.unsafe.contains("bukkit:plugins"));
        HidePolicyEngine.Group group = config.policy.select(Collections.singletonList("default")).get(0);
        assertTrue(group.whitelist());
        assertTrue(group.commands().contains("tpa"));
        assertTrue(group.completions().contains("tpa"), "^ copies the commands into tabcompletes");
    }

    @Test
    void permissionOverridesRoundTripInPaperShape() throws Exception {
        List<String> lines = NativeHideConfig.setOverride(bundled(), "/Home", "allium.home");
        lines = NativeHideConfig.setOverride(lines, "warp", "allium.warp");
        assertTrue(lines.contains("- command: home"), lines.toString());
        assertTrue(lines.contains("  permission: allium.home"), lines.toString());
        NativeHideConfig config = NativeHideConfig.read(lines);
        assertEquals("allium.home", config.overrides.get("home"));
        assertEquals("allium.warp", config.overrides.get("warp"));
        assertTrue(config.groupNames().contains("admin"), "the sections after it survive");

        config = NativeHideConfig.read(NativeHideConfig.removeOverride(lines, "home"));
        assertNull(config.overrides.get("home"));
        assertEquals("allium.warp", config.overrides.get("warp"));
    }

    @Test
    void inlineOverrideItemsAreRead() {
        NativeHideConfig config = NativeHideConfig.read(Arrays.asList(
                "permission-overrides:", "  - {command: spawn, permission: 'my.spawn'}", "groups: {}"));
        assertEquals("my.spawn", config.overrides.get("spawn"));
    }

    @Test
    void refusesWhatPaperRefuses() {
        assertThrows(IllegalArgumentException.class,
                () -> NativeHideConfig.read(Arrays.asList("settings:", "  enabled: sometimes")));
        assertThrows(IllegalArgumentException.class,
                () -> NativeHideConfig.read(Arrays.asList("groups:", "  bad name!:", "    commands: [a]")));
        assertThrows(IllegalArgumentException.class,
                () -> NativeHideConfig.read(Arrays.asList("groups:", "  a:", "    commands: ['^']")));
        assertThrows(IllegalArgumentException.class,
                () -> NativeHideConfig.read(Arrays.asList("groups:", "  a:", "    inherits:", "      commands: [missing]")));
        assertThrows(IllegalArgumentException.class, () -> NativeHideConfig.createGroup(Arrays.asList(
                "groups:", "  default:", "    commands: []"), "DEFAULT", true));
    }

    @Test
    void groupEditsKeepBooleansAndSlashRules() throws Exception {
        List<String> lines = NativeHideConfig.createGroup(bundled(), "Builder", false);
        lines = NativeHideConfig.changeRules(lines, "builder", Arrays.asList("commands"),
                Arrays.asList(HidePolicyEngine.normalize("//wand"), "gamemode"), true);
        lines = NativeHideConfig.setInherits(lines, "builder", "commands", Arrays.asList("default"));
        assertTrue(lines.contains("  builder:"), lines.toString());
        assertTrue(lines.contains("    whitelist: false"), lines.toString());
        NativeHideConfig config = NativeHideConfig.read(lines);
        HidePolicyEngine.Group builder = config.policy.select(Collections.singletonList("builder")).get(0);
        assertTrue(builder.commands().contains("/wand"), "the file keeps //wand so it reads back as /wand: " + builder.commands());
        assertFalse(builder.whitelist());
        assertTrue(builder.inheritedAllowed().contains("tpa"), "a blacklist inheriting a whitelist allows its commands");

        lines = NativeHideConfig.changeRules(lines, "builder", Arrays.asList("commands"), Arrays.asList("gamemode"), false);
        assertFalse(NativeHideConfig.read(lines).policy.select(Collections.singletonList("builder")).get(0)
                .commands().contains("gamemode"));
    }

    @Test
    void namespacedLabelsFollowTheAllowList() {
        NativeHideConfig config = NativeHideConfig.read(Arrays.asList("settings:",
                "  allow-namespaced-suggestions: ['worldedit:*', 'allium:spawn']"));
        assertTrue(config.namespacedVisible("spawn", false));
        assertTrue(config.namespacedVisible("allium:spawn", false));
        assertTrue(config.namespacedVisible("worldedit:/wand", false));
        assertFalse(config.namespacedVisible("allium:tpa", false));
        assertTrue(config.namespacedVisible("allium:tpa", true));
        NativeHideConfig strict = NativeHideConfig.read(Arrays.asList("settings:", "  hide-namespaced-commands-for-ops: true"));
        assertFalse(strict.namespacedVisible("allium:tpa", true));
    }
}
