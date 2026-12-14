package codes.castled.allium.portable;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;

/** Per-player persisted settings (TPA, TP-auto, MSG, reply mode) and ignores for native mod platforms. */
public final class NativeSettings {
    private static final Object SETTINGS_LOCK = new Object();
    private static final String BROADCAST_SUFFIX = ".toggle.allium:broadcast";

    public enum Toggle {
        TPA("tpa", true, "Teleport requests"),
        TP_AUTO("tpauto", false, "Auto-accepting teleport requests"),
        MSG("msg", true, "Private messages"),
        REPLY_LAST_RECIPIENT("rtoggle", false, "Reply to last recipient"),
        SOCIAL_SPY("socialspy", false, "Social spy"),
        PVP("pvp", true, "PvP"),
        SLOW_FALL("slowfall", true, "Slow fall protection"),
        CLEAR_CONFIRM("clearconfirm", true, "Inventory clear confirmation");

        public final String key;
        public final boolean defaultValue;
        public final String title;

        Toggle(String key, boolean defaultValue, String title) {
            this.key = key;
            this.defaultValue = defaultValue;
            this.title = title;
        }
    }

    private final Path settingsFile;
    private final Path ignoresDir;

    public NativeSettings(Path dataDirectory) {
        this.settingsFile = dataDirectory.resolve("settings.properties");
        this.ignoresDir = dataDirectory.resolve("ignores");
    }

    public boolean get(UUID player, Toggle toggle) {
        synchronized (SETTINGS_LOCK) {
            try {
                Properties props = readCached(settingsFile);
                String raw = props.getProperty(player + "." + toggle.key);
                return raw == null ? toggle.defaultValue : Boolean.parseBoolean(raw);
            } catch (IOException | IllegalArgumentException failure) {
                return toggle.defaultValue;
            }
        }
    }

    public boolean set(UUID player, Toggle toggle, boolean value) {
        synchronized (SETTINGS_LOCK) {
            try {
                Properties props = readProperties(settingsFile);
                String k = player + "." + toggle.key;
                if (value == toggle.defaultValue) {
                    props.remove(k);
                } else {
                    props.setProperty(k, Boolean.toString(value));
                }
                saveSettings(props);
                return true;
            } catch (IOException | IllegalArgumentException failure) {
                return false;
            }
        }
    }

    /** Reads the preferences once for the full audience. Empty means the file could not be read. */
    public Optional<BroadcastPreferences> broadcasts(boolean fallback) {
        synchronized (SETTINGS_LOCK) {
            try {
                return Optional.of(new BroadcastPreferences(readCached(settingsFile), fallback));
            } catch (IOException | IllegalArgumentException failure) {
                return Optional.empty();
            }
        }
    }

    public static final class BroadcastPreferences {
        private final Properties values;
        private final boolean fallback;

        private BroadcastPreferences(Properties values, boolean fallback) {
            this.values = values;
            this.fallback = fallback;
        }

        /** A missing override uses the default. A malformed explicit value is unavailable. */
        public Optional<Boolean> enabled(UUID player) {
            String stored = values.getProperty(player + BROADCAST_SUFFIX);
            if (stored == null) return Optional.of(fallback);
            if ("true".equalsIgnoreCase(stored)) return Optional.of(true);
            if ("false".equalsIgnoreCase(stored)) return Optional.of(false);
            return Optional.empty();
        }
    }

    /** Sets an explicit value or flips the saved value when requested is null. */
    public Optional<Boolean> changeBroadcasts(UUID player, boolean fallback, Boolean requested) {
        synchronized (SETTINGS_LOCK) {
            try {
                Properties props = readProperties(settingsFile);
                Optional<Boolean> next = requested == null
                        ? new BroadcastPreferences(props, fallback).enabled(player).map(previous -> !previous)
                        : Optional.of(requested);
                if (!next.isPresent()) return next;
                props.setProperty(player + BROADCAST_SUFFIX, next.get().toString());
                saveSettings(props);
                return next;
            } catch (IOException | IllegalArgumentException failure) {
                return Optional.empty();
            }
        }
    }

    private void saveSettings(Properties props) throws IOException {
        saveProperties(settingsFile, props, "settings-");
        CACHE.remove(settingsFile);
    }

    public boolean isIgnoring(UUID owner, UUID target) {
        try {
            return readProperties(ignoreFile(owner)).containsKey(target.toString());
        } catch (IOException failure) {
            return false;
        }
    }

    public boolean ignore(UUID owner, UUID target, String targetName) {
        try {
            Path file = ignoreFile(owner);
            Properties props = readProperties(file);
            if (props.containsKey(target.toString())) return false;
            props.setProperty(target.toString(), targetName == null ? target.toString() : targetName);
            saveProperties(file, props, "ignore-");
            return true;
        } catch (IOException failure) {
            return false;
        }
    }

    public boolean unignore(UUID owner, UUID target) {
        try {
            Path file = ignoreFile(owner);
            Properties props = readProperties(file);
            if (props.remove(target.toString()) == null) return false;
            saveProperties(file, props, "ignore-");
            return true;
        } catch (IOException failure) {
            return false;
        }
    }

    public Map<UUID, String> ignoredPlayers(UUID owner) {
        try {
            Properties props = readProperties(ignoreFile(owner));
            List<String> keys = new ArrayList<String>(props.stringPropertyNames());
            Collections.sort(keys);
            Map<UUID, String> out = new LinkedHashMap<UUID, String>();
            for (String k : keys) {
                try {
                    out.put(UUID.fromString(k), props.getProperty(k, k));
                } catch (IllegalArgumentException ignored) {
                }
            }
            return out;
        } catch (IOException failure) {
            return Collections.emptyMap();
        }
    }

    private Path ignoreFile(UUID owner) {
        return ignoresDir.resolve(owner + ".properties");
    }

    /** Settings as last read, so checks made on every hit (PvP) do not read the file each time. */
    private static final java.util.Map<Path, Cached> CACHE = new java.util.concurrent.ConcurrentHashMap<Path, Cached>();

    private static final class Cached {
        final long modified;
        final long size;
        final Properties props;

        Cached(long modified, long size, Properties props) {
            this.modified = modified;
            this.size = size;
            this.props = props;
        }
    }

    /** The file's properties, read again only when its time or size changed; callers must not change them. */
    private static Properties readCached(Path file) throws IOException {
        if (!Files.exists(file)) {
            CACHE.remove(file);
            return new Properties();
        }
        long modified = Files.getLastModifiedTime(file).toMillis();
        long size = Files.size(file);
        Cached cached = CACHE.get(file);
        if (cached != null && cached.modified == modified && cached.size == size) return cached.props;
        Properties props = readProperties(file);
        CACHE.put(file, new Cached(modified, size, props));
        return props;
    }

    private static Properties readProperties(Path file) throws IOException {
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (NoSuchFileException missing) {
            return props;
        }
        return props;
    }

    private static void saveProperties(Path file, Properties props, String prefix) throws IOException {
        Path dir = file.getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, prefix, ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                props.store(writer, null);
            }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
