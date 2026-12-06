package codes.castled.menus;

import codes.castled.allium.api.AddonConditions;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class MenuVariables {
    private static final String KEY = "[a-z0-9_.-]{1,64}";
    private static final Pattern OUTPUT = Pattern.compile("%(?:data:|data_)(" + KEY + ")%");
    private MenuVariables() {}

    static String get(Player player, String key) {
        return player.getPersistentDataContainer().get(new NamespacedKey("menus", "data." + key), PersistentDataType.STRING);
    }

    static String expand(Player player, String text) {
        return OUTPUT.matcher(text).replaceAll(match -> {
            String value = get(player, match.group(1));
            return Matcher.quoteReplacement(value == null ? "" : value);
        });
    }

    static void set(Player player, String key, String value) {
        var data = player.getPersistentDataContainer();
        var namespaced = new NamespacedKey("menus", "data." + key);
        if (value == null) data.remove(namespaced);
        else data.set(namespaced, PersistentDataType.STRING, value);
    }

    /**
     * {@code when} (all must match) and {@code when-any} (one must) in Allium's condition syntax, plus
     * {@code data:<key>} and {@code data:<key>=<value>}.
     */
    static Predicate<Player> conditions(ConfigurationSection section, AddonConditions conditions) {
        List<AddonConditions.PlayerCondition> all = parse(section, "when", conditions);
        List<AddonConditions.PlayerCondition> any = parse(section, "when-any", conditions);
        if (all.isEmpty() && any.isEmpty()) return player -> true;
        return player -> all.stream().allMatch(check -> check.test(player))
                && (any.isEmpty() || any.stream().anyMatch(check -> check.test(player)));
    }

    private static List<AddonConditions.PlayerCondition> parse(ConfigurationSection section, String key, AddonConditions conditions) {
        if (!section.contains(key)) return List.of();
        var scalar = section.get(key);
        String path = section.getCurrentPath().isEmpty() ? key : section.getCurrentPath() + "." + key;
        if (scalar instanceof String text) return List.of(condition(text, path, conditions));
        if (scalar instanceof List<?> list && list.stream().allMatch(String.class::isInstance)) {
            return list.stream().map(String.class::cast).map(text -> condition(text, path, conditions)).toList();
        }
        throw new IllegalArgumentException(path + " must contain condition strings");
    }

    private static AddonConditions.PlayerCondition condition(String raw, String path, AddonConditions conditions) {
        try {
            return conditions.parse(raw, Map.of("data", DATA));
        } catch (IllegalArgumentException mistake) {
            throw new IllegalArgumentException(path + ": " + mistake.getMessage() + " in '" + raw + "'", mistake);
        }
    }

    /** {@code data:<key>} is set, or {@code data:<key>=<value>} has that value. */
    static final AddonConditions.Check DATA = new AddonConditions.Check() {
        @Override
        public boolean test(Player player, String argument) {
            String[] parts = argument.split("=", 2);
            String actual = get(player, parts[0]);
            return parts.length == 1 ? actual != null : parts[1].equals(actual);
        }

        @Override
        public void validate(String argument) {
            if (!argument.split("=", 2)[0].matches(KEY)) {
                throw new IllegalArgumentException("keys are 1-64 of a-z, 0-9, _ . and -");
            }
        }
    };

    static boolean isAction(String action) {
        if (action.startsWith("clear-data:")) return action.substring(11).matches(KEY);
        if (!action.startsWith("set-data:")) return false;
        String[] parts = action.substring(9).split("=", 2);
        return parts.length == 2 && parts[0].matches(KEY) && parts[1].length() <= 256
                && parts[1].codePoints().noneMatch(Character::isISOControl);
    }

    static void apply(Player player, String action) {
        if (action.startsWith("clear-data:")) set(player, action.substring(11), null);
        else {
            String[] parts = action.substring(9).split("=", 2);
            set(player, parts[0], parts[1]);
        }
    }
}
