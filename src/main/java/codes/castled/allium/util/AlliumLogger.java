package codes.castled.allium.util;

import codes.castled.allium.PluginStart;
import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class AlliumLogger {

    /**
     * Debug line types, each turned on with {@code /core debug <type>}. {@code general} is
     * {@code settings.debug}; the others are listed in {@code settings.debug-types}.
     */
    public static final String GENERAL = "general", HIDE = "hide", MODGUARD = "modguard", CHAT = "chat",
            CHANNEL = "channel", DISCORD = "discord", FILTER = "filter";
    public static final List<String> DEBUG_TYPES = List.of(GENERAL, HIDE, MODGUARD, CHAT, CHANNEL, DISCORD, FILTER);

    private final Logger logger;
    private final PluginStart plugin;

    public AlliumLogger(PluginStart plugin) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
    }

    public void info(String message) {
        logger.info(message);
    }

    public void warning(String message) {
        logger.warning(message);
    }

    public void severe(String message) {
        logger.severe(message);
    }

    /** A {@code general} debug line. */
    public void debug(String message) {
        debug(GENERAL, message);
    }

    /** A debug line of {@code type}, written while that type is on, as {@code [DEBUG type] message}. */
    public void debug(String type, String message) {
        if (debugging(type)) logger.log(Level.INFO, tag(type) + message);
    }

    public boolean debugging(String type) {
        return debugging(plugin.getConfig(), type);
    }

    /** Whether {@code config} (Allium's config.yml) has debug lines of {@code type} on. */
    public static boolean debugging(ConfigurationSection config, String type) {
        if (config == null || type == null) return false;
        if (GENERAL.equals(type)) return config.getBoolean("settings.debug", false);
        for (String on : config.getStringList("settings.debug-types")) {
            if (type.equals(on.trim().toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /** Turns debug lines of {@code type} on or off in {@code config}, keeping the other types as they are. */
    public static void setDebugging(ConfigurationSection config, String type, boolean on) {
        if (GENERAL.equals(type)) {
            config.set("settings.debug", on);
            return;
        }
        var types = new java.util.LinkedHashSet<String>();
        for (String one : config.getStringList("settings.debug-types")) {
            String normalized = one.trim().toLowerCase(Locale.ROOT);
            if (!normalized.isEmpty()) types.add(normalized);
        }
        if (on) types.add(type);
        else types.remove(type);
        config.set("settings.debug-types", new java.util.ArrayList<>(types));
    }

    static String tag(String type) {
        return GENERAL.equals(type) ? "[DEBUG] " : "[DEBUG " + type + "] ";
    }
}
