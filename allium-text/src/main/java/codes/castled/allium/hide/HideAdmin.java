package codes.castled.allium.hide;

import codes.castled.allium.hide.HidePolicyEngine.GroupDefinition;
import codes.castled.allium.hide.HidePolicyEngine.SelectedGroup;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/** Hide reports and rule input shared by Bukkit and Brigadier. */
public final class HideAdmin {
    private HideAdmin() {}

    public interface Output {
        void send(String key, String fallback, String... replacements);
    }

    public static final String GROUP = "{prefix} &7Group &f{group} &7({mode})";
    public static final String PARENTS = "{prefix} &7Command parents &f{commands} &8| &7Tab parents &f{tabs}";
    public static final String COMMAND_RULES = "{prefix} &7Command rules ({count}) &f{rules}";
    public static final String TAB_RULES = "{prefix} &7Tab rules ({count}) &f{rules}";
    public static final String USER = "{prefix} &f{player} &8| &7Hide groups &f{groups} &8| &7Enabled {enabled} &8| &7Bypass {bypass}";
    public static final String COMMANDS = "{prefix} &7Available commands ({count}) &f{rules}";

    public static void listGroup(GroupDefinition group, String none, Output output) {
        output.send("hide.group-list", GROUP, "{group}", group.name(), "{mode}", group.whitelist() ? "whitelist" : "blacklist");
        if (!group.commandParents().isEmpty() || !group.completionParents().isEmpty()) {
            output.send("hide.group-parents", PARENTS, "{commands}", joined(group.commandParents(), none),
                    "{tabs}", joined(group.completionParents(), none));
        }
        lines(output, "hide.command-rules", COMMAND_RULES, group.commands(), false, none);
        lines(output, "hide.tab-rules", TAB_RULES, group.completions(), false, none);
    }

    public static void userInfo(String player, Collection<? extends SelectedGroup> groups, String enabled, String bypass,
                                Collection<String> commands, String none, Output output) {
        Set<String> names = new TreeSet<>();
        for (SelectedGroup group : groups) names.add(group.name());
        output.send("hide.user-info", USER, "{player}", player, "{groups}", joined(names, none),
                "{enabled}", enabled, "{bypass}", bypass);
        lines(output, "hide.user-commands", COMMANDS, commands, true, none);
    }

    private static String joined(Collection<String> values, String none) {
        return values.isEmpty() ? none : String.join(", ", values);
    }

    private static void lines(Output output, String key, String fallback, Collection<String> values, boolean slash, String none) {
        String count = Integer.toString(values.size());
        StringBuilder line = new StringBuilder();
        for (String value : values) {
            String label = slash ? "/" + value : ruleText(value);
            if (line.length() > 0 && line.length() + label.length() > 200) {
                output.send(key, fallback, "{count}", count, "{rules}", line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) line.append(", ");
            line.append(label);
        }
        output.send(key, fallback, "{count}", count, "{rules}", line.length() == 0 ? none : line.toString());
    }

    /** Include execution-only subcommands, even if the player's Tab list is empty. */
    public static Set<String> availableCommands(Set<String> registered, Collection<? extends SelectedGroup> groups,
                                                 Predicate<String> allowed) {
        Set<String> candidates = new TreeSet<>();
        for (String root : registered) {
            // Skip redundant namespace aliases, keeping namespaced-only labels and explicit rules.
            if (!root.contains(":") || !registered.contains(HidePolicyEngine.plainOfPath(root))) candidates.add(root);
        }
        for (SelectedGroup group : groups) {
            for (List<String> rules : Arrays.asList(group.commands(), group.inheritedAllowed())) {
                for (String path : rules) {
                    if (path.contains("*") || (!path.contains(" ") && !path.contains(":"))) continue;
                    if (registered.contains(HidePolicyEngine.rootOfPath(path))) candidates.add(path);
                    if (path.contains(":")) {
                        String plain = HidePolicyEngine.plainOfPath(path);
                        if (registered.contains(HidePolicyEngine.rootOfPath(plain))) candidates.add(plain);
                    }
                }
            }
        }
        candidates.removeIf(allowed.negate());
        return candidates;
    }

    /** Restore the dispatch slash for WorldEdit labels. A normal rule is entered without a slash. */
    private static String ruleText(String normalized) {
        return normalized.startsWith("/") ? "/" + normalized : normalized;
    }

    /** Match a stored rule exactly as the policy does, preserving unrelated YAML spelling. */
    public static List<String> changeRules(Collection<String> current, List<String> rules, boolean add) {
        Set<String> pending = new LinkedHashSet<>(rules);
        List<String> result = new ArrayList<>();
        for (String stored : current) {
            String normalized = HidePolicyEngine.normalize(stored);
            if (!add && pending.contains(normalized)) continue;
            result.add(stored);
            if (add) pending.remove(normalized);
        }
        if (add) for (String rule : pending) result.add(ruleText(rule));
        return result;
    }

    /** Suggestions replace the current word only, including any comma-separated prefix in that word. */
    public static List<String> completeRules(GroupDefinition group, boolean add, String input) {
        if (group == null) return Collections.emptyList();
        int space = input.indexOf(' ');
        String scope = "";
        Set<String> choices = new TreeSet<>();
        if (space < 0) choices.addAll(Arrays.asList("-c", "-t", "-tc"));
        if (input.startsWith("-") && space >= 0) {
            scope = input.substring(0, space).toLowerCase(Locale.ROOT);
            if (!Arrays.asList("-c", "-t", "-tc", "-ct").contains(scope)) return Collections.emptyList();
            input = input.substring(space + 1);
        }

        int start = input.lastIndexOf(',') + 1;
        Set<String> entered = new HashSet<>();
        for (String part : input.substring(0, start).split(",")) entered.add(HidePolicyEngine.normalize(part));
        while (start < input.length() && input.charAt(start) == ' ') start++;
        String prefix = input.substring(start).toLowerCase(Locale.ROOT);
        int word = input.lastIndexOf(' ') + 1;
        Set<String> rules = new LinkedHashSet<>();
        if (!scope.equals("-t")) rules.addAll(group.commands());
        if (!scope.equals("-c")) rules.addAll(group.completions());
        if (add && !scope.equals("-t")) rules.remove("^"); // A caret is invalid in commands.
        for (String rule : rules) {
            if (entered.contains(rule)) continue;
            String text = ruleText(rule);
            if (prefix.startsWith("/") && !text.startsWith("/")) text = "/" + text;
            if (text.startsWith(prefix)) choices.add((input.substring(0, start) + text).substring(word));
        }
        String typed = input.substring(word).toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String choice : choices) {
            if (choice.toLowerCase(Locale.ROOT).startsWith(typed)) result.add(choice);
            if (result.size() == 128) break;
        }
        return result;
    }
}
