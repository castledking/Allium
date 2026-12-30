package codes.castled.allium.chat;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * {@code chat.item}: writing {@code [item]} or {@code [i]} in chat shows the held item, with a
 * tooltip of its name, enchantments, durability and lore.
 */
public record ChatItemSettings(boolean enabled, List<String> tokens, List<String> offhandTokens,
                               String format, long cooldownMillis, int maxNameLength) {

    /** May show the held item in chat. */
    public static final String PERMISSION = "allium.chat.item";
    public static final String OFFHAND_PERMISSION = "allium.chat.offhand";
    /** Skips {@code chat.item.cooldown-seconds}. */
    public static final String BYPASS = "allium.chat.item.bypass";
    public static final String DEFAULT_FORMAT = "&7[&f{item}{amount}&7]";
    public static final ChatItemSettings NONE = new ChatItemSettings(false, List.of(), List.of(), DEFAULT_FORMAT, 0, 40);

    public ChatItemSettings {
        tokens = tokens == null ? List.of() : List.copyOf(tokens);
        offhandTokens = offhandTokens == null ? List.of() : List.copyOf(offhandTokens);
        format = format == null || !format.contains("{item}") ? DEFAULT_FORMAT : format;
    }

    /** A token as it is matched (lowercase), or null when it is empty, too long, or has a space or {@code @}. */
    static String token(String written) {
        String normal = written == null ? "" : written.strip().toLowerCase(Locale.ROOT);
        return normal.isEmpty() || normal.length() > 32 || normal.contains("@") || normal.codePoints().anyMatch(Character::isWhitespace)
                ? null : normal;
    }

    public static ChatItemSettings read(ConfigurationSection root, Consumer<String> warn) {
        ConfigurationSection section = root.getConfigurationSection("chat.item");
        if (section == null) return NONE;
        List<String> taken = new ArrayList<>();
        List<String> tokens = ChatSnapshotSettings.tokens(section, "tokens", List.of("[item]", "[i]", "[hand]"), taken, warn);
        List<String> offhand = ChatSnapshotSettings.tokens(section, "offhand-tokens", List.of("[offhand]", "[off]"), taken, warn);
        String format = section.getString("format", DEFAULT_FORMAT);
        if (format == null || !format.contains("{item}")) {
            warn.accept("chat.item.format needs {item}; using " + DEFAULT_FORMAT + ".");
            format = DEFAULT_FORMAT;
        }
        double cooldown = section.getDouble("cooldown-seconds", 0);
        return new ChatItemSettings(section.getBoolean("enabled", true), tokens, offhand, format,
                Math.round((Double.isFinite(cooldown) ? Math.max(0, Math.min(3600, cooldown)) : 0) * 1000),
                Math.max(8, Math.min(64, section.getInt("max-name-length", 40))));
    }
}
