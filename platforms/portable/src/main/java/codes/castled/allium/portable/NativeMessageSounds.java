package codes.castled.allium.portable;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Each player's message sound volume ({@code /messagesounds}, {@code /mfx}) on native platforms,
 * kept in {@code message-sounds.properties}. A player's override replaces
 * {@code sounds.messages.fallback-volume} for every message sound they hear; without one they follow
 * the configured fallback, now and after it changes. The rules match the Bukkit command:
 * {@code volume 0} and {@code toggle} remember a positive override so a later toggle brings it back,
 * and {@code reset} forgets both.
 */
public final class NativeMessageSounds {
    public static final String FILE = "message-sounds.properties";

    /** What a toggle did, so the command can say so. */
    public enum Outcome { MUTED, RESTORED, FALLBACK, FALLBACK_SILENT }

    private static final Pattern PLAIN_DECIMAL = Pattern.compile("(?:\\d{1,9}(?:\\.\\d{1,9})?|\\.\\d{1,9})");
    /** Files read once and again only after they change, since every message sound asks. */
    private static final Map<Path, Snapshot> CACHE = new ConcurrentHashMap<Path, Snapshot>();

    private static final class Snapshot {
        final FileTime modified;
        final Properties values;

        Snapshot(FileTime modified, Properties values) {
            this.modified = modified;
            this.values = values;
        }
    }

    private final Path file;

    public NativeMessageSounds(Path dataDirectory) {
        this.file = dataDirectory.resolve(FILE);
    }

    /** The player's own volume, or null when they follow the configured fallback. */
    public Double override(UUID player) {
        return number(read().getProperty(player + ".volume"));
    }

    /** The positive override a toggle from 0 brings back, or null. */
    public Double restore(UUID player) {
        return number(read().getProperty(player + ".restore"));
    }

    /** The volume the player hears message sounds at: their override, else {@code fallback}. */
    public double volume(UUID player, double fallback) {
        Double own = override(player);
        return own != null ? own : fallback;
    }

    /**
     * How loud {@code message}'s sound plays for the player: its authored volume (or the default)
     * times their volume. Zero means silent.
     */
    public float played(UUID player, NativeConfig.Message message, double fallback) {
        if (message == null || message.sound == null) return 0F;
        double scale = Math.max(0D, Math.min(1D, volume(player, fallback)));
        return (float) Math.max(0D, message.authoredVolume * scale);
    }

    /** {@code /mfx volume <v>}: stores the override; muting with 0 remembers the previous positive override. */
    public boolean setVolume(UUID player, double volume) {
        if (!(volume >= 0D && volume <= 1D)) throw new IllegalArgumentException("volume must be from 0 to 1");
        Properties values = copy();
        Double previous = number(values.getProperty(player + ".volume"));
        values.setProperty(player + ".volume", Double.toString(volume));
        if (volume > 0D) values.remove(player + ".restore");
        else if (previous != null && previous > 0D) values.setProperty(player + ".restore", Double.toString(previous));
        return write(values);
    }

    /**
     * {@code /mfx toggle}: an audible volume goes to 0, remembering a positive override; from 0 the
     * remembered override comes back, or the fallback when there is none. Null when it could not be saved.
     */
    public Outcome toggle(UUID player, double fallback) {
        Properties values = copy();
        Double own = number(values.getProperty(player + ".volume"));
        double current = own != null ? own : fallback;
        Outcome outcome;
        if (current > 0D) {
            values.setProperty(player + ".volume", "0.0");
            if (own != null && own > 0D) values.setProperty(player + ".restore", Double.toString(own));
            else values.remove(player + ".restore");
            outcome = Outcome.MUTED;
        } else {
            Double back = number(values.getProperty(player + ".restore"));
            values.remove(player + ".restore");
            if (back != null && back > 0D) {
                values.setProperty(player + ".volume", Double.toString(back));
                outcome = Outcome.RESTORED;
            } else {
                values.remove(player + ".volume");
                outcome = fallback > 0D ? Outcome.FALLBACK : Outcome.FALLBACK_SILENT;
            }
        }
        return write(values) ? outcome : null;
    }

    /** {@code /mfx reset}: forgets the override and what a toggle would restore. */
    public boolean reset(UUID player) {
        Properties values = copy();
        values.remove(player + ".volume");
        values.remove(player + ".restore");
        return write(values);
    }

    /**
     * The {@code <0-1>} of {@code /mfx volume}: plain decimals only ({@code 0}, {@code .5}, {@code 1}),
     * never a sign, exponent, hex, {@code NaN} or infinity. Null when it is not a number from 0 to 1.
     */
    public static Double parseVolume(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (!PLAIN_DECIMAL.matcher(trimmed).matches()) return null;
        double value = Double.parseDouble(trimmed);
        return value >= 0D && value <= 1D ? value : null;
    }

    /** Up to three decimals without trailing zeros: 0.5, 0.35, 1. */
    public static String format(double volume) {
        return new java.math.BigDecimal(Double.toString(volume)).setScale(3, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }

    private static Double number(String raw) {
        if (raw == null) return null;
        try {
            double value = Double.parseDouble(raw.trim());
            return value >= 0D && value <= 1D ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private Properties read() {
        FileTime modified;
        try {
            modified = Files.getLastModifiedTime(file);
        } catch (IOException missing) {
            CACHE.remove(file);
            return new Properties();
        }
        Snapshot cached = CACHE.get(file);
        if (cached != null && cached.modified.equals(modified)) return cached.values;
        Properties values = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            values.load(reader);
        } catch (NoSuchFileException missing) {
            return values;
        } catch (IOException | IllegalArgumentException unreadable) {
            return values;
        }
        CACHE.put(file, new Snapshot(modified, values));
        return values;
    }

    private Properties copy() {
        Properties copy = new Properties();
        copy.putAll(read());
        return copy;
    }

    private boolean write(Properties values) {
        try {
            Path dir = file.getParent();
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "message-sounds-", ".tmp");
            try {
                try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                    values.store(writer, "Message sound volumes set with /mfx");
                }
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
            CACHE.remove(file);
            return true;
        } catch (IOException failure) {
            return false;
        }
    }
}
