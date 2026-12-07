package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.message.Messages;
import codes.castled.allium.placeholder.AlliumPlaceholders;
import codes.castled.allium.placeholder.PlayerPlaceholders;
import codes.castled.allium.text.InteractiveText;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * {@code /checkplaceholder [player] <text>} and {@code /core placeholder}: text with a player's
 * placeholders filled, as Allium fills them in its own messages ({@code %allium_...%} itself, the rest
 * through PlaceholderAPI); {@code /core placeholder list} lists Allium's.
 */
public final class PlaceholderCheck {

    private static final Pattern CODES = Pattern.compile("[&§]([0-9a-fk-orx#])", Pattern.CASE_INSENSITIVE);

    private PlaceholderCheck() {
    }

    /** {@code allium_ping} alone means {@code %allium_ping%}. */
    static String input(String text) {
        String trimmed = text.trim();
        return trimmed.indexOf('%') < 0 && trimmed.indexOf(' ') < 0 ? "%" + trimmed + "%" : trimmed;
    }

    static List<Line> lines(String player, String input, String result, boolean placeholderApi) {
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(Messages.CHECK_PLACEHOLDER_RESULT, "{text}", asWritten(input), "{player}", player, "{result}", result));
        if (CODES.matcher(result).find()) lines.add(new Line(Messages.CHECK_PLACEHOLDER_RAW, "{raw}", asWritten(result)));
        if (result.equals(input)) lines.add(new Line(placeholderApi ? Messages.CHECK_PLACEHOLDER_UNCHANGED : Messages.CHECK_PLACEHOLDER_NO_PAPI));
        return lines;
    }

    /** {@code text} with its colour codes shown as written rather than applied (InteractiveText's escape). */
    static String asWritten(String text) {
        return InteractiveText.escape(text.replace('§', '&').replace("&", "\\&"));
    }

    static boolean placeholderApi(PluginStart plugin) {
        return plugin.getServer().getPluginManager() != null && plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI");
    }

    /** Fills {@code text} for {@code target} on its thread and sends the result to {@code sender}. */
    static void run(PluginStart plugin, CommandSender sender, Player target, String text) {
        String input = input(text);
        UtilitySupport.onTarget(plugin, sender, target, () -> {
            String result = PlayerPlaceholders.fill(plugin, target, input);
            List<Line> lines = lines(target.getName(), input, result == null ? "" : result, placeholderApi(plugin));
            UtilitySupport.onOwner(plugin, sender, () -> Line.sendAll(plugin, sender, lines));
        });
    }

    /** Allium's placeholder names: the built-in ones and those other parts of Allium registered, sorted. */
    static List<String> keys(AlliumPlaceholders placeholders) {
        TreeSet<String> keys = new TreeSet<>(AlliumPlaceholders.PLAYER_KEYS);
        if (placeholders != null) keys.addAll(placeholders.registeredKeys());
        return List.copyOf(keys);
    }

    static List<Line> list(List<String> keys, List<String> expansions, boolean placeholderApi, CommandCheck.Resolver resolver) {
        List<String> shown = new ArrayList<>();
        for (String key : keys) shown.add(resolver.resolve(Messages.CHECK_PLACEHOLDER_LIST_ENTRY, "{key}", key));
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(Messages.CHECK_PLACEHOLDER_LIST, "{placeholders}", String.join("&7, ", shown)));
        lines.add(new Line(Messages.CHECK_PLACEHOLDER_LIST_PATTERNS));
        lines.add(placeholderApi
                ? new Line(Messages.CHECK_PLACEHOLDER_LIST_PAPI, "{expansions}", expansions.isEmpty() ? "-" : String.join(", ", expansions))
                : new Line(Messages.CHECK_PLACEHOLDER_LIST_NO_PAPI));
        return lines;
    }

    /** Answers {@code /core placeholder list}. */
    static void list(PluginStart plugin, CommandSender sender) {
        boolean papi = placeholderApi(plugin);
        List<String> expansions = List.of();
        if (papi) {
            try {
                expansions = Papi.expansions();
            } catch (LinkageError | RuntimeException unavailable) {
                expansions = List.of();
            }
        }
        Line.sendAll(plugin, sender, list(keys(plugin.getPlaceholders()), expansions, papi, plugin.getMessageManager()::resolve));
    }

    /** PlaceholderAPI's classes are touched only when it is installed. */
    private static final class Papi {
        static List<String> expansions() {
            return me.clip.placeholderapi.PlaceholderAPIPlugin.getInstance().getLocalExpansionManager().getIdentifiers()
                    .stream().sorted().toList();
        }
    }
}
