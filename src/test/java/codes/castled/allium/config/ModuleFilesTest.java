package codes.castled.allium.config;

import codes.castled.allium.portable.ConfigLayout;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** Chat, moderation and creative manager settings in {@code modules/<file>}: moving them there once, and reading them back. */
class ModuleFilesTest {

    private static final Function<String, InputStream> RESOURCES = ModuleFilesTest.class.getClassLoader()::getResourceAsStream;

    @TempDir
    Path folder;

    private final List<String> info = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private static String resource(String name) throws Exception {
        try (InputStream in = Objects.requireNonNull(RESOURCES.apply(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static YamlConfiguration yaml(Path file) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        return yaml;
    }

    private Path module(String file) {
        return folder.resolve(ConfigLayout.FOLDER).resolve(file);
    }

    @Test
    void standaloneModulesMoveWithoutChangingTheirBytes() throws Exception {
        var names = ConfigLayout.BUKKIT_FEATURE_FILES;
        for (String name : names) {
            try (InputStream in = RESOURCES.apply(ConfigLayout.path(name))) {
                assertNotNull(in, name);
            }
            byte[] original = ("# Edited " + name + "\r\nsetting: 'keep me'\r\n").getBytes(StandardCharsets.UTF_8);
            Files.write(folder.resolve(name), original);
        }

        ConfigLayout.moveFeatureFiles(folder, names, info::add, warnings::add);

        assertEquals(names.size(), info.size());
        assertTrue(warnings.isEmpty(), warnings.toString());
        for (String name : names) {
            assertFalse(Files.exists(folder.resolve(name)), name);
            assertEquals(module(name), ConfigLayout.featureFile(folder, name));
            assertEquals("# Edited " + name + "\r\nsetting: 'keep me'\r\n", Files.readString(module(name)));
        }
        ConfigLayout.moveFeatureFiles(folder, names, info::add, warnings::add);
        assertEquals(names.size(), info.size(), "a second startup has nothing else to move");
    }

    @Test
    void standaloneModuleConflictsKeepBothFilesAndFailedMovesUseTheRootFile() throws Exception {
        Files.createDirectory(folder.resolve(ConfigLayout.FOLDER));
        Files.writeString(folder.resolve("hide.yml"), "root: true\n");
        Files.writeString(module("hide.yml"), "nested: true\n");
        Files.writeString(folder.resolve("rtp.yml"), "find-attempts: 3\n");
        Files.createDirectory(module("rtp.yml"));

        ConfigLayout.moveFeatureFiles(folder, ConfigLayout.SHARED_FEATURE_FILES, info::add, warnings::add);

        assertEquals(2, warnings.size(), warnings.toString());
        assertTrue(info.isEmpty());
        assertEquals("root: true\n", Files.readString(folder.resolve("hide.yml")));
        assertEquals("nested: true\n", Files.readString(ConfigLayout.featureFile(folder, "hide.yml")));
        assertEquals(folder.resolve("rtp.yml"), ConfigLayout.featureFile(folder, "rtp.yml"));
        assertEquals("find-attempts: 3\n", Files.readString(ConfigLayout.featureFile(folder, "rtp.yml")));
    }

    @Test
    void theBundledFilesSplitTheSettingsWithoutOverlap() throws Exception {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new java.io.StringReader(resource("config.yml")));
        for (String key : ConfigLayout.allSections()) {
            assertFalse(config.isSet(key), key + " is in modules/, not config.yml");
        }
        for (String file : ConfigLayout.files()) {
            YamlConfiguration module = YamlConfiguration.loadConfiguration(new java.io.StringReader(resource(ConfigLayout.path(file))));
            assertEquals(Set.copyOf(ConfigLayout.sections(file)), module.getKeys(false), file);
        }
        assertEquals("chat.yml", ConfigLayout.fileOf("join-and-quit-messages"));
        assertEquals("moderation.yml", ConfigLayout.fileOf("discord"));
        assertEquals("creativemanager.yml", ConfigLayout.fileOf("creative-manager"));
        assertNull(ConfigLayout.fileOf("teleport"));
    }

    @Test
    void anOlderConfigMovesOnceKeepingEveryValueAndComment() throws Exception {
        String before = resource("config-layout/config-before-modules.yml");
        Files.writeString(folder.resolve("config.yml"), before);
        YamlConfiguration old = yaml(folder.resolve("config.yml"));

        ModuleFiles.Moved moved = ModuleFiles.migrate(folder, RESOURCES, info::add, warnings::add);
        assertTrue(warnings.isEmpty(), String.join(" | ", warnings));
        assertEquals(Set.of(), moved.skipped());
        assertEquals(List.of("messaging", "enable-chat-formatting", "chat-format", "chat-hover", "join-and-quit-messages", "chat"),
                moved.keys().get("chat.yml"));
        assertEquals(List.of("discord", "moderation"), moved.keys().get("moderation.yml"));
        assertEquals(List.of("creative-manager"), moved.keys().get("creativemanager.yml"));
        assertEquals(1, info.size());
        assertTrue(info.get(0).contains("config.yml.before-modules"), info.get(0));
        assertEquals(before, Files.readString(folder.resolve(ModuleFiles.BACKUP)));

        YamlConfiguration config = yaml(folder.resolve("config.yml"));
        for (String key : old.getKeys(false)) {
            String file = ConfigLayout.fileOf(key);
            YamlConfiguration holder = file == null ? config : yaml(module(file));
            assertEquals(ModuleFiles.plain(old, key), ModuleFiles.plain(holder, key), key);
            if (file != null) assertFalse(config.isSet(key), key + " left config.yml");
        }
        String chat = Files.readString(module("chat.yml"));
        assertTrue(chat.startsWith("# Allium's chat settings"), "the bundled header comes first");
        assertTrue(chat.contains("  #   owner: '&c[Owner] <prefix><display_name>&f: <message>'"), "comments move with their settings");
        assertTrue(chat.contains("# Opt-in once-only welcome broadcast"), chat);
        String remaining = Files.readString(folder.resolve("config.yml"));
        assertTrue(remaining.contains("# Chat (formats"), "a pointer marks where chat was");
        assertTrue(remaining.contains("# Moderation"), remaining);
        assertTrue(remaining.contains("redeem-settings:"), "unrelated settings stay");

        info.clear();
        String afterFirst = Files.readString(folder.resolve("config.yml"));
        ModuleFiles.Moved again = ModuleFiles.migrate(folder, RESOURCES, info::add, warnings::add);
        assertTrue(again.keys().isEmpty());
        assertTrue(info.isEmpty() && warnings.isEmpty());
        assertEquals(afterFirst, Files.readString(folder.resolve("config.yml")));
    }

    @Test
    void editedValuesMoveAsWritten() throws Exception {
        Files.writeString(folder.resolve("config.yml"), String.join("\n",
                "config-version: 3",
                "# The chat",
                "chat:",
                "  max-message-length: 200",
                "  filter:",
                "    enabled: true",
                "    phrases:",
                "      tokens: ['bad word', \"quote's\"]",
                "",
                "teleport:",
                "  delay: 5",
                "discord:",
                "  channels:",
                "    moderation:",
                "      webhook: ''",
                ""));
        ModuleFiles.migrate(folder, RESOURCES, info::add, warnings::add);
        assertTrue(warnings.isEmpty(), String.join(" | ", warnings));

        YamlConfiguration chat = yaml(module("chat.yml"));
        assertEquals(200, chat.getInt("chat.max-message-length"));
        assertEquals(List.of("bad word", "quote's"), chat.getStringList("chat.filter.phrases.tokens"));
        assertFalse(chat.isSet("chat-format"), "only what config.yml had moves; the defaults fill the rest");
        assertTrue(Files.readString(module("chat.yml")).contains("# The chat\nchat:"));
        assertEquals("", yaml(module("moderation.yml")).getString("discord.channels.moderation.webhook"));
        assertFalse(Files.exists(module("creativemanager.yml")), "nothing to move, so no file yet");

        YamlConfiguration config = yaml(folder.resolve("config.yml"));
        assertEquals(5, config.getInt("teleport.delay"));
        assertEquals(Set.of("config-version", "teleport"), config.getKeys(false));
    }

    @Test
    void anExistingModuleFileWinsAndConfigYmlsCopyIsReported() throws Exception {
        Files.createDirectories(module("chat.yml").getParent());
        Files.writeString(module("chat.yml"), "chat:\n  max-message-length: 300\n");
        String config = "chat:\n  max-message-length: 100\ncreative-manager:\n  enabled: true\n";
        Files.writeString(folder.resolve("config.yml"), config);

        ModuleFiles.Moved moved = ModuleFiles.migrate(folder, RESOURCES, info::add, warnings::add);
        assertEquals(Map.of("creativemanager.yml", List.of("creative-manager")), moved.keys());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("config.yml still has chat") && warnings.get(0).contains("modules/chat.yml"), warnings.get(0));
        assertEquals("chat:\n  max-message-length: 300\n", Files.readString(module("chat.yml")));
        assertTrue(Files.readString(folder.resolve("config.yml")).contains("max-message-length: 100"), "left for the owner to remove");
    }

    @Test
    void anUnreadableConfigIsLeftAlone() throws Exception {
        String broken = "chat:\n  max-message-length: [\n";
        Files.writeString(folder.resolve("config.yml"), broken);
        ModuleFiles.Moved moved = ModuleFiles.migrate(folder, RESOURCES, info::add, warnings::add);
        assertEquals(Set.copyOf(ConfigLayout.files()), moved.skipped());
        assertEquals(1, warnings.size());
        assertEquals(broken, Files.readString(folder.resolve("config.yml")));
        assertFalse(Files.exists(folder.resolve(ModuleFiles.BACKUP)));
        assertFalse(Files.exists(folder.resolve(ConfigLayout.FOLDER)));
    }

    @Test
    void aMoveThatWouldChangeAValueIsNotWritten() throws Exception {
        String config = "chat:\n  max-message-length: 100\nteleport:\n  delay: 3\n";
        Files.writeString(folder.resolve("config.yml"), config);
        int[] reads = {0};
        // A reader that sees teleport differently once chat is cut out, as a block that did not cut cleanly would.
        ConfigLayout.Migration migration = ConfigLayout.migrate(folder, name -> List.of(), lines -> {
            reads[0]++;
            return reads[0] == 2 ? Map.of("teleport", 4) : Map.of("chat", Map.of("max-message-length", 100), "teleport", Map.of("delay", 3));
        }, info::add, warnings::add);
        assertEquals(Set.of("chat.yml"), migration.skipped);
        assertTrue(migration.moved.isEmpty());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("teleport would change") && warnings.get(0).contains("stay in config.yml"), warnings.get(0));
        assertEquals(config, Files.readString(folder.resolve("config.yml")));
        assertFalse(Files.exists(folder.resolve(ModuleFiles.BACKUP)));
        assertFalse(Files.exists(module("chat.yml")));
    }

    @Test
    void anInstalledModuleFileMovesOnceAndIsReadFromItsNewPlace() throws Exception {
        String installed = "addons/CreativeManager/config.yml";
        ConfigLayout.install("creativemanager.yml", installed);
        try {
            Files.createDirectories(module("creativemanager.yml").getParent());
            Files.writeString(module("creativemanager.yml"), "creative-manager:\n  separate-inventories: false\n");
            Files.writeString(folder.resolve("config.yml"), "a: 1\n\n# The creative manager (modules.creative) is in modules/creativemanager.yml.\n\nb: 2\n");

            assertTrue(ConfigLayout.moveInstalled(folder, "creativemanager.yml", info::add, warnings::add));
            assertFalse(Files.exists(module("creativemanager.yml")));
            assertEquals(List.of("Moved modules/creativemanager.yml to " + installed + "."), info);
            assertEquals("a: 1\n\n# The creative manager (modules.creative) is in " + installed + ".\n\nb: 2\n",
                    Files.readString(folder.resolve("config.yml")));

            YamlConfiguration root = new YamlConfiguration();
            root.setDefaults(new MemoryConfiguration());
            assertEquals(List.of("creative-manager"), ModuleFiles.merge(root, folder, RESOURCES, Set.of()));
            assertFalse(root.getBoolean("creative-manager.separate-inventories", true));

            Files.writeString(module("creativemanager.yml"), "creative-manager: {}\n");
            assertFalse(ConfigLayout.moveInstalled(folder, "creativemanager.yml", info::add, warnings::add));
            assertTrue(warnings.get(0).contains("Allium uses " + installed), warnings.get(0));
        } finally {
            ConfigLayout.install("creativemanager.yml", ConfigLayout.path("creativemanager.yml"));
        }
    }

    @Test
    void creativeManagerSettingsInConfigYmlMoveStraightToTheInstalledFile() throws Exception {
        String installed = "addons/CreativeManager/config.yml";
        ConfigLayout.install("creativemanager.yml", installed);
        try {
            Files.writeString(folder.resolve("config.yml"), "creative-manager:\n  separate-inventories: false\n");
            ModuleFiles.migrate(folder, RESOURCES, info::add, warnings::add);
            assertTrue(warnings.isEmpty(), String.join(" | ", warnings));
            assertFalse(yaml(folder.resolve(installed)).getBoolean("creative-manager.separate-inventories", true));
            assertFalse(Files.exists(module("creativemanager.yml")));
            assertTrue(Files.readString(folder.resolve("config.yml")).contains("is in " + installed + "."));
        } finally {
            ConfigLayout.install("creativemanager.yml", ConfigLayout.path("creativemanager.yml"));
        }
    }

    @Test
    void theMergedConfigReadsModuleFilesOverTheirDefaults() throws Exception {
        Files.createDirectories(module("chat.yml").getParent());
        Files.writeString(module("chat.yml"), "chat:\n  max-message-length: 300\n");
        YamlConfiguration root = new YamlConfiguration();
        root.set("teleport.delay", 3);
        root.setDefaults(new MemoryConfiguration());

        List<String> merged = ModuleFiles.merge(root, folder, RESOURCES, Set.of());
        assertEquals(List.of("chat"), merged);
        assertEquals(300, root.getInt("chat.max-message-length"));
        assertTrue(root.getBoolean("chat.signed-chat"), "a key missing from the file comes from the bundled defaults");
        assertTrue(root.getDefaults().isSet("moderation"), "moderation defaults are there without a moderation.yml");
        assertEquals(3, root.getInt("teleport.delay"));

        Files.writeString(module("moderation.yml"), "moderation:\n  bans: [\n");
        InvalidConfigurationException broken = assertThrows(InvalidConfigurationException.class,
                () -> ModuleFiles.merge(new YamlConfiguration(), folder, RESOURCES, Set.of()));
        assertTrue(broken.getMessage().startsWith("modules/moderation.yml: "), broken.getMessage());

        YamlConfiguration skipped = new YamlConfiguration();
        skipped.set("moderation.example", true);
        ModuleFiles.merge(skipped, folder, RESOURCES, Set.of("moderation.yml"));
        assertTrue(skipped.getBoolean("moderation.example"), "a skipped file is not read; config.yml's copy stays");
    }

    @Test
    void savingConfigYmlLeavesModuleSettingsInTheirFiles() throws Exception {
        Files.createDirectories(module("chat.yml").getParent());
        Files.writeString(module("chat.yml"), "chat:\n  max-message-length: 300\n");
        YamlConfiguration config = new YamlConfiguration();
        config.set("teleport.delay", 3);
        config.set("chat.max-message-length", 300);
        config.set("moderation.example", true);

        Map<String, Object> lifted = ModuleFiles.lift(config, folder);
        assertEquals(Set.of("chat"), lifted.keySet(), "moderation has no file yet, so it stays in config.yml");
        assertFalse(config.saveToString().contains("max-message-length"));
        assertTrue(config.saveToString().contains("example: true"));
        ModuleFiles.restore(config, lifted);
        assertEquals(300, config.getInt("chat.max-message-length"));
    }

    @Test
    void aLegacyImportWritesModuleSettingsIntoTheirFiles() throws Exception {
        YamlConfiguration target = new YamlConfiguration();
        target.set("teleport.delay", 3);
        target.set("chat-format.default", "<display_name>: <message>");
        target.set("moderation.mute.default-reason", "Be nice");
        target.createSection("chat-hover.groups");

        List<String> routed = ModuleFiles.route(target, folder, RESOURCES);
        assertEquals(List.of("chat-format", "chat-hover", "moderation"), routed);
        assertEquals(Set.of("teleport"), target.getKeys(false));
        YamlConfiguration chat = yaml(module("chat.yml"));
        assertEquals("<display_name>: <message>", chat.getString("chat-format.default"));
        assertTrue(chat.isConfigurationSection("chat-hover.groups"));
        assertTrue(chat.getBoolean("chat.signed-chat"), "a new file starts from the bundled one");
        assertTrue(Files.readString(module("chat.yml")).startsWith("# Allium's chat settings"));
        assertEquals("Be nice", yaml(module("moderation.yml")).getString("moderation.mute.default-reason"));
    }
}
