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
import java.util.Collection;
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
    private static final List<String> PATTERNS = List.of("baltop_player_<n>", "baltop_player_stripped_<n>",
            "baltop_balance_<n>", "baltop_balance_commas_<n>", "baltop_balance_fixed_<n>",
            "baltop_balance_formatted_<n>", "baltop_balance_display_<n>", "worth_<item>", "worth_display_<item>");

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

    static List<String> catalogue(PluginStart plugin) {
        List<String> names = new ArrayList<>();
        names.addAll(expansionNames("allium", keys(plugin.getPlaceholders()), PATTERNS));
        if (placeholderApi(plugin)) {
            try {
                names.addAll(Papi.catalogue());
            } catch (LinkageError | RuntimeException unavailable) {
                // The Allium names are available even if the optional provider is reloading.
            }
        }
        return names;
    }

    /** PAPI's completion metadata uses percent-wrapped names. Accept bare names and suffixes too. */
    static List<String> expansionNames(String identifier, Collection<String> declared, Collection<String> cached) {
        TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        addExpansionNames(names, identifier, declared);
        addExpansionNames(names, identifier, cached);
        if (names.isEmpty()) names.add("%" + identifier + "_…%");
        return List.copyOf(names);
    }

    private static void addExpansionNames(Collection<String> names, String identifier, Collection<String> entries) {
        if (entries == null) return;
        String prefix = identifier + "_";
        for (String entry : entries) {
            if (entry == null) continue;
            String name = entry.trim();
            if (name.startsWith("%") && name.endsWith("%") && name.length() > 2) {
                name = name.substring(1, name.length() - 1);
                if (!name.regionMatches(true, 0, prefix, 0, prefix.length())) continue;
            }
            if (name.isEmpty() || name.indexOf('%') >= 0 || name.chars().anyMatch(Character::isISOControl)) continue;
            if (!name.regionMatches(true, 0, prefix, 0, prefix.length())) name = prefix + name;
            if (name.length() > prefix.length()) names.add("%" + name + "%");
        }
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

        static List<String> catalogue() {
            var papi = me.clip.placeholderapi.PlaceholderAPIPlugin.getInstance();
            List<String> names = new ArrayList<>();
            for (var expansion : papi.getLocalExpansionManager().getExpansions()) {
                String identifier = expansion.getIdentifier();
                List<String> declared = List.of();
                List<String> cached = List.of();
                try {
                    declared = expansion.getPlaceholders();
                } catch (LinkageError | RuntimeException unavailable) {
                    // Metadata is optional and an expansion can fail independently of the others.
                }
                try {
                    cached = papi.getCloudExpansionManager().findCloudExpansionByName(expansion.getName())
                            .map(me.clip.placeholderapi.expansion.cloud.CloudExpansion::getPlaceholders).orElse(List.of());
                } catch (LinkageError | RuntimeException unavailable) {
                    // Only read the in-memory cloud catalogue when the provider exposes it.
                }
                names.addAll(expansionNames(identifier, declared, cached));
            }
            return names;
        }
    }
}
