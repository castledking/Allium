package codes.castled.allium.chat;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * {@code chat.inventory}: writing {@code [inv]} or {@code [ender]} in chat shares a copy of the
 * writer's inventory or ender chest that others open, read-only, by clicking it.
 */
public record ChatSnapshotSettings(boolean enabled, List<String> inventoryTokens, List<String> enderTokens,
                                   List<String> armorTokens, String inventoryFormat, String enderFormat,
                                   String armorFormat, String hover, long keepMillis) {

    /** May share their inventory with [inv]. */
    public static final String INVENTORY_PERMISSION = "allium.chat.inventory";
    /** May share their ender chest with [ender]. */
    public static final String ENDER_PERMISSION = "allium.chat.enderchest";
    public static final String ARMOR_PERMISSION = "allium.chat.armor";
    public static final String DEFAULT_INVENTORY_FORMAT = "&7[&f{player}'s Inventory&7]";
    public static final String DEFAULT_ENDER_FORMAT = "&7[&f{player}'s Ender Chest&7]";
    public static final String DEFAULT_ARMOR_FORMAT = "&7[&f{player}'s Armor&7]";
    public static final String DEFAULT_HOVER = "&7Click to look inside";
    public static final ChatSnapshotSettings NONE = new ChatSnapshotSettings(false, List.of(), List.of(), List.of(),
            DEFAULT_INVENTORY_FORMAT, DEFAULT_ENDER_FORMAT, DEFAULT_ARMOR_FORMAT, DEFAULT_HOVER, 15 * 60_000L);

    public ChatSnapshotSettings {
        inventoryTokens = inventoryTokens == null ? List.of() : List.copyOf(inventoryTokens);
        enderTokens = enderTokens == null ? List.of() : List.copyOf(enderTokens);
        armorTokens = armorTokens == null ? List.of() : List.copyOf(armorTokens);
        hover = hover == null ? "" : hover;
    }

    public static ChatSnapshotSettings read(ConfigurationSection root, Consumer<String> warn) {
        ConfigurationSection section = root.getConfigurationSection("chat.inventory");
        if (section == null) return NONE;
        List<String> taken = new ArrayList<>();
        List<String> inventory = tokens(section, "inventory-tokens", List.of("[inv]", "[inventory]"), taken, warn);
        List<String> ender = tokens(section, "ender-tokens", List.of("[ender]", "[enderchest]", "[ec]", "[e]"), taken, warn);
        List<String> armor = tokens(section, "armor-tokens", List.of("[armor]", "[armour]"), taken, warn);
        double minutes = section.getDouble("keep-minutes", 15);
        return new ChatSnapshotSettings(section.getBoolean("enabled", true), inventory, ender, armor,
                format(section, "inventory-format", DEFAULT_INVENTORY_FORMAT, warn),
                format(section, "ender-format", DEFAULT_ENDER_FORMAT, warn),
                format(section, "armor-format", DEFAULT_ARMOR_FORMAT, warn),
                section.getString("hover", DEFAULT_HOVER),
                Math.round((Double.isFinite(minutes) ? Math.max(1, Math.min(1440, minutes)) : 15) * 60_000));
    }

    static List<String> tokens(ConfigurationSection section, String key, List<String> fallback, List<String> taken,
                                       Consumer<String> warn) {
        List<String> tokens = new ArrayList<>();
        for (String written : section.isList(key) ? section.getStringList(key) : fallback) {
            String normal = ChatItemSettings.token(written);
            if (normal == null) {
                warn.accept(section.getCurrentPath() + "." + key + ": '" + written + "' is skipped: a token is 1 to 32 characters, with no spaces or @.");
            } else if (tokens.contains(normal)) {
                continue;
            } else if (taken.contains(normal)) {
                warn.accept(section.getCurrentPath() + "." + key + ": '" + written + "' is skipped: another token already matches it.");
            } else {
                taken.add(normal);
                tokens.add(normal);
            }
        }
        return tokens;
    }

    private static String format(ConfigurationSection section, String key, String fallback, Consumer<String> warn) {
        String format = section.getString(key, fallback);
        if (format == null || format.isBlank()) {
            warn.accept("chat.inventory." + key + " is empty; using " + fallback + ".");
            return fallback;
        }
        return format;
    }
}
