package codes.castled.allium.placeholder;

import codes.castled.allium.PluginStart;
import org.bukkit.entity.Player;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fills a player's placeholders in text: {@code %allium_...%} from Allium itself (with or without
 * PlaceholderAPI), then the rest through PlaceholderAPI when it is installed. Call it on the
 * player's owning thread.
 */
public final class PlayerPlaceholders {

    private static final Pattern ALLIUM = Pattern.compile("%allium_([A-Za-z0-9_]+)%");

    private PlayerPlaceholders() {
    }

    public static String fill(PluginStart plugin, Player player, String text) {
        if (text == null || text.indexOf('%') < 0) return text;
        String result = allium(plugin, player, text);
        if (result.indexOf('%') < 0 || !placeholderApi(plugin)) return result;
        try {
            return Papi.apply(player, result);
        } catch (LinkageError | RuntimeException unavailable) {
            return result;
        }
    }

    /** PlaceholderAPI's relational placeholders ({@code %rel_...%}) between two players. */
    public static String relational(PluginStart plugin, Player one, Player two, String text) {
        if (text == null || !text.toLowerCase(java.util.Locale.ROOT).contains("%rel_") || !placeholderApi(plugin)) return text;
        try {
            return Papi.relational(one, two, text);
        } catch (LinkageError | RuntimeException unavailable) {
            return text;
        }
    }

    private static boolean placeholderApi(PluginStart plugin) {
        return plugin.getServer().getPluginManager() != null
                && plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI");
    }

    private static String allium(PluginStart plugin, Player player, String text) {
        AlliumPlaceholders placeholders = plugin.getPlaceholders();
        if (placeholders == null || !text.contains("%allium_")) return text;
        Matcher matcher = ALLIUM.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String value = placeholders.request(player, matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? matcher.group() : value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static final class Papi {
        static String apply(Player player, String text) {
            return me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(player, text);
        }

        static String relational(Player one, Player two, String text) {
            return me.clip.placeholderapi.PlaceholderAPI.setRelationalPlaceholders(one, two, text);
        }
    }
}
