package codes.castled.allium.util;

import codes.castled.allium.PluginStart;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Debug lines by type: {@code settings.debug} is general, {@code settings.debug-types} lists the rest. */
class AlliumLoggerDebugTest {

    @Test
    void eachTypeIsReadFromItsOwnSetting() throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString("settings:\n  debug: false\n  debug-types: [' Hide ', chat]\n");
        assertFalse(AlliumLogger.debugging(config, AlliumLogger.GENERAL));
        assertTrue(AlliumLogger.debugging(config, AlliumLogger.HIDE), "case and spaces do not matter");
        assertTrue(AlliumLogger.debugging(config, AlliumLogger.CHAT));
        assertFalse(AlliumLogger.debugging(config, AlliumLogger.MODGUARD));
        assertFalse(AlliumLogger.debugging(new YamlConfiguration(), AlliumLogger.HIDE), "an older config.yml has none on");
        assertFalse(AlliumLogger.debugging(null, AlliumLogger.HIDE));
    }

    @Test
    void channelDiscordAndFilterAreTypesOfTheirOwn() throws Exception {
        assertEquals(List.of("general", "hide", "modguard", "chat", "channel", "discord", "filter"), AlliumLogger.DEBUG_TYPES);
        var config = new YamlConfiguration();
        config.loadFromString("settings:\n  debug-types: [filter, discord]\n");
        assertTrue(AlliumLogger.debugging(config, AlliumLogger.FILTER));
        assertTrue(AlliumLogger.debugging(config, AlliumLogger.DISCORD));
        assertFalse(AlliumLogger.debugging(config, AlliumLogger.CHANNEL));
        assertFalse(AlliumLogger.debugging(config, AlliumLogger.CHAT), "chat lines are separate from channel lines");
    }

    @Test
    void settingATypeKeepsTheOthers() {
        var config = new YamlConfiguration();
        AlliumLogger.setDebugging(config, AlliumLogger.CHAT, true);
        AlliumLogger.setDebugging(config, AlliumLogger.HIDE, true);
        AlliumLogger.setDebugging(config, AlliumLogger.CHAT, true);
        AlliumLogger.setDebugging(config, AlliumLogger.GENERAL, true);
        assertEquals(List.of("chat", "hide"), config.getStringList("settings.debug-types"));
        assertTrue(config.getBoolean("settings.debug"));
        AlliumLogger.setDebugging(config, AlliumLogger.CHAT, false);
        assertEquals(List.of("hide"), config.getStringList("settings.debug-types"));
    }

    @Test
    void linesCarryTheirTypeAndAreWrittenOnlyWhileItIsOn() {
        var config = new YamlConfiguration();
        PluginStart plugin = mock(PluginStart.class);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        List<String> seen = new ArrayList<>();
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { seen.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        });
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.getConfig()).thenReturn(config);
        var log = new AlliumLogger(plugin);

        log.debug("hidden");
        log.debug(AlliumLogger.HIDE, "hidden too");
        AlliumLogger.setDebugging(config, AlliumLogger.HIDE, true);
        log.debug("still hidden");
        log.debug(AlliumLogger.HIDE, "Refused /fly for Steve.");
        AlliumLogger.setDebugging(config, AlliumLogger.GENERAL, true);
        log.debug("Inserted missing key: chat.inventory");

        assertEquals(List.of("[DEBUG hide] Refused /fly for Steve.", "[DEBUG] Inserted missing key: chat.inventory"), seen);
    }
}
