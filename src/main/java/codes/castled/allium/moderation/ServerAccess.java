package codes.castled.allium.moderation;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.config.YamlFiles;
import codes.castled.allium.text.TextFormatter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerLoginEvent;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * {@code /lockdown} and {@code /maintenance}: while one is on, players who may not bypass it cannot
 * join. Each mode has its own text, allowed names or UUIDs and bypass permission in
 * {@code moderation.<mode>} (modules/moderation.yml). Maintenance also disconnects players already
 * online who may not bypass it. Which modes are on, and why, is kept in {@value #STATE_FILE} so it
 * lasts across restarts.
 */
public final class ServerAccess implements Listener {

    public static final String STATE_FILE = "server-access.yml";

    /** A way of keeping players out. */
    public enum Mode {
        LOCKDOWN("Server is on lockdown. Please try again later.", false),
        MAINTENANCE("Server is undergoing maintenance. Please try again later.", true);

        private final String defaultReason;
        private final boolean defaultKickOnline;

        Mode(String defaultReason, boolean defaultKickOnline) {
            this.defaultReason = defaultReason;
            this.defaultKickOnline = defaultKickOnline;
        }

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        public String bypassPermission() {
            return "allium." + key() + ".bypass";
        }

        public String defaultReason() {
            return defaultReason;
        }
    }

    /** A mode that is on: its reason ({@code null} for the configured default), who turned it on and when. */
    public record Active(@Nullable String reason, String by, long since) {}

    /** {@code moderation.<mode>}: the text, the default reason, whether to disconnect those online, and who may join anyway. */
    public record Settings(String message, String defaultReason, boolean kickOnline, List<String> allowed) {
        static Settings read(@Nullable ConfigurationSection config, Mode mode) {
            ConfigurationSection section = config == null ? null : config.getConfigurationSection("moderation." + mode.key());
            if (section == null) return new Settings("&c{reason}", mode.defaultReason(), mode.defaultKickOnline, List.of());
            String reason = section.getString("default-reason", mode.defaultReason());
            List<String> allowed = new ArrayList<>();
            for (String entry : section.getStringList("allowed")) {
                if (entry != null && !entry.isBlank()) allowed.add(entry.trim().toLowerCase(Locale.ROOT));
            }
            return new Settings(section.getString("message", "&c{reason}"),
                    reason == null || reason.isBlank() ? mode.defaultReason() : reason,
                    section.getBoolean("kick-online", mode.defaultKickOnline), List.copyOf(allowed));
        }

        /** Whether a name or UUID in {@link #allowed} matches. */
        public boolean listed(UUID id, String name) {
            return allowed.contains(id.toString()) || allowed.contains(name.toLowerCase(Locale.ROOT));
        }
    }

    private final PluginStart plugin;
    private final Path stateFile;
    private final Map<Mode, Active> active = new EnumMap<>(Mode.class);

    public ServerAccess(PluginStart plugin) {
        this.plugin = plugin;
        this.stateFile = plugin.getDataFolder().toPath().resolve(STATE_FILE);
    }

    /** Reads which modes were on when the server stopped, and says so in the console. */
    public void load() {
        synchronized (active) {
            active.clear();
            if (!Files.isRegularFile(stateFile)) return;
            YamlConfiguration state = new YamlConfiguration();
            try {
                state.load(stateFile.toFile());
            } catch (IOException | InvalidConfigurationException unreadable) {
                plugin.logger().warning(STATE_FILE + " could not be read, so lockdown and maintenance start off: " + unreadable.getMessage());
                return;
            }
            for (Mode mode : Mode.values()) {
                ConfigurationSection section = state.getConfigurationSection(mode.key());
                if (section == null || !section.getBoolean("enabled", false)) continue;
                String reason = section.getString("reason", "");
                active.put(mode, new Active(reason == null || reason.isBlank() ? null : reason,
                        section.getString("by", "Console"), section.getLong("since", 0L)));
            }
        }
        for (Mode mode : Mode.values()) {
            Active on = active(mode);
            if (on != null) plugin.logger().info(capitalised(mode) + " is still on (turned on by " + on.by() + "); /" + mode.key() + " off ends it.");
        }
    }

    public @Nullable Active active(Mode mode) {
        synchronized (active) {
            return active.get(mode);
        }
    }

    public Settings settings(Mode mode) {
        return Settings.read(plugin.getConfig(), mode);
    }

    /** The text a player kept out by {@code mode} sees, as written (with {@code &} colours). */
    public String text(Mode mode) {
        Settings settings = settings(mode);
        Active on = active(mode);
        String reason = on != null && on.reason() != null ? on.reason() : settings.defaultReason();
        return settings.message().replace("{reason}", reason);
    }

    /** {@link #text} in legacy colours, for a disconnect screen. */
    public String message(Mode mode) {
        return TextFormatter.parse(text(mode)).toLegacy();
    }

    /** Whether {@code player} may be on the server while {@code mode} is on. */
    public boolean mayStay(Player player, Mode mode) {
        return player.hasPermission(mode.bypassPermission()) || settings(mode).listed(player.getUniqueId(), player.getName());
    }

    /**
     * Turns {@code mode} on with {@code reason} (null for the default) and saves it. When the mode
     * disconnects players already online, those who may not stay are disconnected; returns how many.
     */
    public int turnOn(Mode mode, @Nullable String reason, String by) throws IOException {
        synchronized (active) {
            active.put(mode, new Active(reason == null || reason.isBlank() ? null : reason, by, System.currentTimeMillis()));
            save();
        }
        if (!settings(mode).kickOnline()) return 0;
        String text = message(mode);
        int kicked = 0;
        for (Player online : List.copyOf(plugin.getServer().getOnlinePlayers())) {
            if (online == null || mayStay(online, mode)) continue;
            kicked++;
            UtilitySupport.onOwner(plugin, online, () -> {
                if (online.isOnline()) online.kickPlayer(text);
            });
        }
        return kicked;
    }

    /** Turns {@code mode} off and saves it; false when it was not on. */
    public boolean turnOff(Mode mode) throws IOException {
        synchronized (active) {
            if (active.remove(mode) == null) return false;
            save();
            return true;
        }
    }

    private void save() throws IOException {
        YamlConfiguration state = new YamlConfiguration();
        for (Map.Entry<Mode, Active> entry : active.entrySet()) {
            String key = entry.getKey().key();
            state.set(key + ".enabled", true);
            state.set(key + ".reason", entry.getValue().reason() == null ? "" : entry.getValue().reason());
            state.set(key + ".by", entry.getValue().by());
            state.set(key + ".since", entry.getValue().since());
        }
        Files.createDirectories(stateFile.getParent());
        YamlFiles.replace(stateFile, state);
    }

    /** Keeps out players who may not join while maintenance or lockdown is on (maintenance's text first). */
    @EventHandler(priority = EventPriority.HIGH)
    public void onLogin(PlayerLoginEvent event) {
        if (event.getResult() != PlayerLoginEvent.Result.ALLOWED) return;
        for (Mode mode : List.of(Mode.MAINTENANCE, Mode.LOCKDOWN)) {
            if (active(mode) == null || mayStay(event.getPlayer(), mode)) continue;
            event.disallow(PlayerLoginEvent.Result.KICK_OTHER, message(mode));
            return;
        }
    }

    static String capitalised(Mode mode) {
        String key = mode.key();
        return Character.toUpperCase(key.charAt(0)) + key.substring(1);
    }
}
