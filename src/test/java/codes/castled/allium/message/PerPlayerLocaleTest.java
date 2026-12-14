package codes.castled.allium.message;

import codes.castled.allium.portable.NativeConfig;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerPlayerLocaleTest {
    private static final List<String> FILES = List.of("en_US", "es_ES", "zh_CN", "pt_BR");

    @Test
    void clientLanguageFindsTheSameFileThenTheSameLanguageThenTheServer() {
        assertEquals("zh_CN", ClientLocales.match("zh_cn", FILES, "en_US"));
        assertEquals("zh_CN", ClientLocales.match("zh_tw", FILES, "en_US"), "same language, other country");
        assertEquals("es_ES", ClientLocales.match("es_mx", FILES, "en_US"));
        assertEquals("pt_BR", ClientLocales.match("PT-br", FILES, "en_US"));
        assertEquals("en_US", ClientLocales.match("en_gb", FILES, "en_US"));
        assertEquals("en_US", ClientLocales.match("fr_fr", FILES, "en_US"), "no French file: the server's locale");
        assertEquals("en_GB", ClientLocales.match("en_au", List.of("es_ES", "en_US", "en_GB"), "es_ES"), "first file of the language");
        assertEquals("en_GB", ClientLocales.match("en_au", List.of("es_ES", "en_GB"), "es_ES"));
        assertEquals("en_US", ClientLocales.match(null, FILES, "en_US"));
        assertEquals("en_US", ClientLocales.match(" ", FILES, "en_US"));
    }

    @Test
    void paperReadsEachPlayersFileOnlyWhenPerPlayerLocaleIsOn(@TempDir Path root) throws Exception {
        write(root, "en_US", "teleport:\n  success: ['{prefix} hello', '[sound] block.note_block.pling']\nprefix: '[A]'\n");
        write(root, "zh_CN", "teleport:\n  success: ['{prefix} 你好']\nprefix: '[甲]'\n");
        var off = manager(root, false);
        assertFalse(off.isPerPlayer());
        assertEquals("en_US", off.localeFor("zh_cn"));
        assertEquals("{prefix} hello", off.get("teleport.success", "x", "zh_CN"), "zh_CN is not loaded while off");

        var on = manager(root, true);
        assertTrue(on.isPerPlayer());
        assertEquals("zh_CN", on.localeFor("zh_cn"));
        assertEquals("en_US", on.localeFor("fr_fr"));
        assertEquals("{prefix} 你好", on.get("teleport.success", "x", "zh_CN"));
        assertEquals("{prefix} hello", on.get("teleport.success", "x", null), "null is the server's locale");
        assertEquals("[甲]", on.get("prefix", "x", "zh_CN"));
        // A translation without a [sound] line keeps the English sound.
        assertEquals("minecraft:block.note_block.pling", on.getSound("teleport.success", "zh_CN").soundId());
        assertTrue(Files.isRegularFile(root.resolve("lang/es_ES.yml")), "the bundled locales are loaded too");
    }

    @Test
    void messagesFollowTheRecipientsClient(@TempDir Path root) throws Exception {
        write(root, "en_US", "teleport:\n  success: ['{prefix} hello {target}']\nprefix: '[A]'\n");
        write(root, "zh_CN", "teleport:\n  success: ['{prefix} 你好 {target}']\nprefix: '[甲]'\n");
        var plugin = plugin(root, true);
        var languages = new LanguageManager(plugin, org.mockito.Mockito.mock(codes.castled.allium.config.ResourceSyncManager.class));
        languages.load();
        var messages = new MessageManager(plugin, languages);
        var chinese = org.mockito.Mockito.mock(org.bukkit.entity.Player.class);
        org.mockito.Mockito.when(chinese.getLocale()).thenReturn("zh_cn");
        var french = org.mockito.Mockito.mock(org.bukkit.entity.Player.class);
        org.mockito.Mockito.when(french.getLocale()).thenReturn("fr_fr");
        var console = org.mockito.Mockito.mock(org.bukkit.command.ConsoleCommandSender.class);
        assertEquals("[甲] 你好 Alex", messages.resolveFor(chinese, Messages.TELEPORT_SUCCESS, "{target}", "Alex"));
        assertEquals("[A] hello Alex", messages.resolveFor(french, Messages.TELEPORT_SUCCESS, "{target}", "Alex"));
        assertEquals("[A] hello Alex", messages.resolveFor(console, Messages.TELEPORT_SUCCESS, "{target}", "Alex"));
        assertEquals("[A] hello Alex", messages.resolve(Messages.TELEPORT_SUCCESS, "{target}", "Alex"));
    }

    @Test
    void nativeViewsSpeakTheClientsFileAndShareTheConfig(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("lang"));
        Files.writeString(dir.resolve("config.yml"), "settings:\n  locale: en_US\n  per-player-locale: true\nsome:\n  value: 7\n");
        Files.writeString(dir.resolve("lang/en_US.yml"), "prefix: '[A]'\ncore:\n  reload-success: ['{prefix} Reloaded {who}.']\n");
        Files.writeString(dir.resolve("lang/zh_CN.yml"), "prefix: '[甲]'\ncore:\n  reload-success: ['{prefix} 已重新加载 {who}。']\n");
        NativeConfig config = new NativeConfig(dir);
        assertTrue(config.perPlayerLocale());
        NativeConfig chinese = config.forClient("zh_cn");
        assertEquals("zh_CN", chinese.activeLocale());
        assertEquals("[甲] 已重新加载 Alex。", chinese.format("core.reload-success", "x", "{who}", "Alex"));
        assertEquals("[A] Reloaded Alex.", config.format("core.reload-success", "x", "{who}", "Alex"));
        assertEquals(7, chinese.raw().getInt("some.value", 0));
        assertSame(config, config.forClient("fr_fr"));
        assertSame(config, config.forClient(null));
        assertSame(chinese, config.forClient("zh_tw"), "views are cached per file");

        Files.writeString(dir.resolve("config.yml"), "settings:\n  locale: en_US\n  per-player-locale: false\n");
        chinese.reload();
        assertFalse(config.perPlayerLocale());
        assertSame(config, config.forClient("zh_cn"));
        assertEquals("en_US", chinese.activeLocale(), "an old view falls back to the server's locale");
    }

    @Test
    void bundledChineseCarriesEveryPlaceholderOfEnglish() throws Exception {
        YamlConfiguration zh = new YamlConfiguration();
        try (var in = getClass().getClassLoader().getResourceAsStream("lang/zh_CN.yml")) {
            zh.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        assertEquals("{prefix} {success}已传送到 {highlight}{target}{success}。",
                LanguageEntry.read(zh.get("teleport.success")).text());
        assertNull(zh.get("teleport.nonexistent"));
    }

    private static void write(Path root, String locale, String text) throws Exception {
        Files.createDirectories(root.resolve("lang"));
        Files.writeString(root.resolve("lang/" + locale + ".yml"), text);
    }

    private static LanguageManager manager(Path root, boolean perPlayer) {
        var manager = new LanguageManager(plugin(root, perPlayer), org.mockito.Mockito.mock(codes.castled.allium.config.ResourceSyncManager.class));
        manager.load();
        return manager;
    }

    private static codes.castled.allium.PluginStart plugin(Path root, boolean perPlayer) {
        var plugin = org.mockito.Mockito.mock(codes.castled.allium.PluginStart.class);
        var config = new YamlConfiguration();
        config.set("settings.locale", "en_US");
        config.set("settings.per-player-locale", perPlayer);
        org.mockito.Mockito.when(plugin.getConfig()).thenReturn(config);
        org.mockito.Mockito.when(plugin.getDataFolder()).thenReturn(root.toFile());
        org.mockito.Mockito.when(plugin.logger()).thenReturn(org.mockito.Mockito.mock(codes.castled.allium.util.AlliumLogger.class));
        return plugin;
    }
}
