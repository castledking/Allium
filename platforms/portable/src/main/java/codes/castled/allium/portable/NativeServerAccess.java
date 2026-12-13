package codes.castled.allium.portable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * {@code /lockdown} and {@code /maintenance} on Fabric and NeoForge, with the same settings
 * ({@code moderation.lockdown} and {@code moderation.maintenance} in modules/moderation.yml) and
 * the same {@value #STATE_FILE} as the Bukkit plugin. While a mode is on, players who may not
 * bypass it are refused before they join; maintenance can also disconnect players already online.
 */
public final class NativeServerAccess {
    public static final String STATE_FILE = "server-access.yml";

    /** A way of keeping players out. Maintenance is checked first, so its text wins when both are on. */
    public enum Mode {
        MAINTENANCE("Server is undergoing maintenance. Please try again later.", true),
        LOCKDOWN("Server is on lockdown. Please try again later.", false);

        private final String defaultReason;
        private final boolean defaultKickOnline;

        Mode(String defaultReason, boolean defaultKickOnline) {
            this.defaultReason = defaultReason;
            this.defaultKickOnline = defaultKickOnline;
        }

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        public String permission() {
            return "allium." + key();
        }

        public String bypassPermission() {
            return "allium." + key() + ".bypass";
        }

        public String defaultReason() {
            return defaultReason;
        }

        public static Mode of(String key) {
            for (Mode mode : values()) {
                if (mode.key().equalsIgnoreCase(key)) return mode;
            }
            return null;
        }
    }

    /** A mode that is on: its reason (null for the configured default), who turned it on and when. */
    public static final class Active {
        public final String reason;
        public final String by;
        public final long since;

        public Active(String reason, String by, long since) {
            this.reason = reason == null || reason.trim().isEmpty() ? null : reason;
            this.by = by == null || by.isEmpty() ? "Console" : by;
            this.since = since;
        }
    }

    /** {@code moderation.<mode>}: the text, the default reason, whether to disconnect those online, and who may join anyway. */
    public static final class Settings {
        public final String message;
        public final String defaultReason;
        public final boolean kickOnline;
        public final List<String> allowed;

        Settings(String message, String defaultReason, boolean kickOnline, List<String> allowed) {
            this.message = message;
            this.defaultReason = defaultReason;
            this.kickOnline = kickOnline;
            this.allowed = allowed;
        }

        public static Settings read(NativeYaml config, Mode mode) {
            String base = "moderation." + mode.key() + ".";
            if (config == null) return new Settings("&c{reason}", mode.defaultReason(), mode.defaultKickOnline, Collections.<String>emptyList());
            String reason = config.getString(base + "default-reason", mode.defaultReason());
            List<String> allowed = new ArrayList<String>();
            for (String entry : config.getStringList(base + "allowed")) {
                if (entry != null && !entry.trim().isEmpty()) allowed.add(entry.trim().toLowerCase(Locale.ROOT));
            }
            return new Settings(config.getString(base + "message", "&c{reason}"),
                    reason == null || reason.trim().isEmpty() ? mode.defaultReason() : reason,
                    config.getBoolean(base + "kick-online", mode.defaultKickOnline),
                    Collections.unmodifiableList(allowed));
        }

        /** Whether a name or UUID in {@link #allowed} matches. */
        public boolean listed(UUID id, String name) {
            return id != null && allowed.contains(id.toString())
                    || name != null && allowed.contains(name.toLowerCase(Locale.ROOT));
        }
    }

    /** Answers whether a player holds a permission, given its default. */
    public interface Permissions {
        boolean has(String permission, boolean fallback);
    }

    private final Path stateFile;
    private final Map<Mode, Active> active = new EnumMap<Mode, Active>(Mode.class);
    private String problem;

    public NativeServerAccess(Path dataDirectory) {
        this.stateFile = dataDirectory.resolve(STATE_FILE);
        load();
    }

    /** Reads which modes were on when the server stopped. A broken file leaves both off and is reported by {@link #problem}. */
    public synchronized void load() {
        active.clear();
        problem = null;
        if (!Files.isRegularFile(stateFile)) return;
        NativeYaml state;
        try {
            state = NativeYaml.load(stateFile);
        } catch (IOException | RuntimeException unreadable) {
            problem = STATE_FILE + " could not be read, so lockdown and maintenance start off: " + unreadable.getMessage();
            return;
        }
        for (Mode mode : Mode.values()) {
            if (!state.getBoolean(mode.key() + ".enabled", false)) continue;
            active.put(mode, new Active(state.getString(mode.key() + ".reason", ""),
                    state.getString(mode.key() + ".by", "Console"), state.getLong(mode.key() + ".since", 0L)));
        }
    }

    /** Why the state file could not be read on the last {@link #load}, or null. */
    public synchronized String problem() {
        return problem;
    }

    public synchronized Active active(Mode mode) {
        return active.get(mode);
    }

    /** The text a player kept out by {@code mode} sees, as written (with {@code &} colours). */
    public String text(NativeYaml config, Mode mode) {
        Settings settings = Settings.read(config, mode);
        Active on = active(mode);
        String reason = on != null && on.reason != null ? on.reason : settings.defaultReason;
        return settings.message.replace("{reason}", reason);
    }

    /** Whether a player may be on the server while {@code mode} is on: the bypass permission (operators have it) or the allowed list. */
    public boolean mayStay(NativeYaml config, Mode mode, UUID id, String name, boolean operator, Permissions permissions) {
        if (Settings.read(config, mode).listed(id, name)) return true;
        return permissions == null ? operator : permissions.has(mode.bypassPermission(), operator);
    }

    /**
     * The mode keeping out a joining player (maintenance first), or null when they may join. The
     * caller shows them {@link #text}.
     */
    public Mode refusal(NativeYaml config, UUID id, String name, boolean operator, Permissions permissions) {
        for (Mode mode : Mode.values()) {
            if (active(mode) == null) continue;
            if (!mayStay(config, mode, id, name, operator, permissions)) return mode;
        }
        return null;
    }

    /** Turns {@code mode} on with {@code reason} (null for the default) and saves it. The mode stays on when saving fails. */
    public void turnOn(Mode mode, String reason, String by, long now) throws IOException {
        synchronized (this) {
            active.put(mode, new Active(reason, by, now));
        }
        save();
    }

    /** Turns {@code mode} off and saves it; false when it was not on. */
    public boolean turnOff(Mode mode) throws IOException {
        synchronized (this) {
            if (active.remove(mode) == null) return false;
        }
        save();
        return true;
    }

    private void save() throws IOException {
        List<String> lines = new ArrayList<String>();
        lines.add("# Written by /lockdown and /maintenance; turn them off with the commands rather than editing this file.");
        synchronized (this) {
            for (Map.Entry<Mode, Active> entry : active.entrySet()) {
                Active on = entry.getValue();
                lines.add(entry.getKey().key() + ":");
                lines.add("  enabled: true");
                lines.add("  reason: " + quote(on.reason == null ? "" : on.reason));
                lines.add("  by: " + quote(on.by));
                lines.add("  since: " + on.since);
            }
        }
        Files.createDirectories(stateFile.getParent());
        NativeYaml.writeAtomically(stateFile, lines);
    }

    static String quote(String value) {
        return "'" + value.replace("\r", " ").replace("\n", " ").replace("'", "''") + "'";
    }

    /** "Lockdown" or "Maintenance". */
    public static String title(Mode mode) {
        String key = mode.key();
        return Character.toUpperCase(key.charAt(0)) + key.substring(1);
    }

    /** For tests: the state file's text. */
    String stateText() throws IOException {
        return new String(Files.readAllBytes(stateFile), StandardCharsets.UTF_8);
    }
}
