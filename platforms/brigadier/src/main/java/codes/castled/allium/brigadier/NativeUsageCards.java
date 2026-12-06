package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeUsageTable;
import codes.castled.allium.portable.SilentActions;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.CommandNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The usage card a sender gets for a command typed with missing arguments, as on Paper: the
 * command's name and description, then one clickable line per form the sender may use from where
 * they stopped ({@code /allium hide group} lists only the {@code group} forms). Forms are read from
 * the command tree, so they are exactly what this server accepts; descriptions come from
 * {@code command-usages.tsv}.
 */
final class NativeUsageCards {
    private static final int MAX_FORMS = 40;

    private NativeUsageCards() {}

    static <S, P> int show(NativePlatform<S, P> platform, CommandContext<S> context, NativeCommandTree.UsageCard<S> card) {
        NativeCommandTree<S> tree = card.tree;
        S source = context.getSource();
        String label = typedLabel(context.getInput());
        CommandNode<S> node = card.node;
        List<String> forms = node == null ? Collections.<String>emptyList() : forms(node, source, card.path);
        String canonical = tree.canonicalOf(label);
        NativeUsageTable.Family family = NativeUsageTable.bundled().family(canonical != null ? canonical : label);
        send(platform, source, NativeCommandTree.bare(label), family, forms);
        P player = platform.playerOrNull(source);
        if (player != null) {
            NativeConfig.Message sound = platform.config(source).message("error.invalid-args", "");
            platform.playMessageSound(player, sound);
        }
        return 0;
    }

    /** Writes the card for {@code label} with these forms (each written after the label). */
    static <S, P> void send(NativePlatform<S, P> platform, S source, String label, NativeUsageTable.Family family,
                            List<String> forms) {
        NativeConfig config = platform.config(source);
        NativeMessages.line(platform, source, config.format("help.command-header",
                "&6&lCommand Help &8─ &e/{command}", "{command}", label));
        String description = family == null ? "" : family.description;
        if (!description.isEmpty()) {
            NativeMessages.line(platform, source, config.format("help.command-description",
                    "&6Description: &f{description}", "{description}", description));
        }
        sendForms(platform, source, label, family, forms);
    }

    /** The usage line or lines of a card or a {@code /help <command>} page. */
    static <S, P> void sendForms(NativePlatform<S, P> platform, S source, String label,
                                 NativeUsageTable.Family family, List<String> forms) {
        NativeConfig config = platform.config(source);
        List<String> shown = forms.isEmpty() ? Collections.singletonList("") : forms;
        if (shown.size() == 1) {
            String form = shown.get(0);
            String text = config.format("help.command-usage", "&6Usage: &f{usage}", "{usage}", colored(config, label, form));
            NativeMessages.line(platform, source, NativeText.suggesting(text, suggestion(label, form), hover(label, form)));
            return;
        }
        NativeMessages.line(platform, source, config.format("help.command-usages", "&6Usage(s):"));
        for (String form : shown) {
            String described = family == null ? "" : family.describe(form);
            String rendered = colored(config, label, form);
            String text = described.isEmpty()
                    ? config.format("help.usage-line-plain", "&f{usage}", "{usage}", rendered)
                    : config.format("help.usage-line", "{usage} &7- &f{description}", "{usage}", rendered,
                    "{description}", described);
            NativeMessages.line(platform, source, NativeText.suggesting(text, suggestion(label, form), hover(label, form)));
        }
    }

    /**
     * Every form the source may use from {@code node} on, written after the label and starting with
     * {@code path} (the tokens that reach {@code node}). Leaf words offered together, such as
     * {@code on} and {@code off}, are written once as {@code <on|off>}.
     */
    static <S> List<String> forms(CommandNode<S> node, S source, List<String> path) {
        List<String> out = new ArrayList<String>();
        walk(node, source, join(path), out);
        return out;
    }

    private static <S> void walk(CommandNode<S> node, S source, String prefix, List<String> out) {
        if (out.size() >= MAX_FORMS || !node.canUse(source)) return;
        CommandNode<S> optionalSilent = null;
        if (node.getCommand() != null && !NativeCommandTree.isCard(node)) {
            CommandNode<S> flag = node.getChild(SilentActions.FLAG);
            if (flag != null && NativeCommandTree.isLiteral(flag) && flag.getChildren().isEmpty()
                    && flag.getCommand() != null && !NativeCommandTree.isCard(flag) && flag.canUse(source)) {
                optionalSilent = flag;
            }
            out.add(optionalSilent == null ? prefix : append(prefix, "[-s]"));
        }
        if (node.getRedirect() != null) return;
        List<String> leaves = new ArrayList<String>();
        for (CommandNode<S> child : node.getChildren()) {
            if (child == optionalSilent) continue;
            if (NativeCommandTree.isLiteral(child) && child.getChildren().isEmpty() && child.getRedirect() == null
                    && child.getCommand() != null && !NativeCommandTree.isCard(child) && child.canUse(source)) {
                leaves.add(child.getName());
            }
        }
        if (leaves.size() >= 2) out.add(append(prefix, "<" + String.join("|", leaves) + ">"));
        for (CommandNode<S> child : node.getChildren()) {
            if (child == optionalSilent) continue;
            if (leaves.size() >= 2 && leaves.contains(child.getName()) && NativeCommandTree.isLiteral(child)) continue;
            walk(child, source, append(prefix, child.getUsageText()), out);
        }
    }

    /** The label as typed, without the slash: the first word of the input. */
    static String typedLabel(String input) {
        String trimmed = input == null ? "" : input.trim();
        if (trimmed.startsWith("/")) trimmed = trimmed.substring(1);
        int space = trimmed.indexOf(' ');
        return (space < 0 ? trimmed : trimmed.substring(0, space)).toLowerCase(Locale.ROOT);
    }

    static String colored(NativeConfig config, String label, String form) {
        StringBuilder out = new StringBuilder(config.format("help.usage-literal", "&f{token}", "{token}", "/" + label));
        for (String token : NativeUsageTable.tokens(form)) {
            boolean argument = NativeUsageTable.isArgument(token);
            out.append(' ').append(config.format(argument ? "help.usage-argument" : "help.usage-literal",
                    argument ? "&6{token}" : "&f{token}", "{token}", token));
        }
        return out.toString();
    }

    /** What clicking a form puts in the chat box: the label and the words before its first argument. */
    static String suggestion(String label, String form) {
        StringBuilder out = new StringBuilder("/").append(label).append(' ');
        for (String token : NativeUsageTable.tokens(form)) {
            if (NativeUsageTable.isArgument(token) || token.contains("|")) break;
            out.append(token).append(' ');
        }
        return out.toString();
    }

    private static String hover(String label, String form) {
        return "§7Click to insert §e" + suggestion(label, form).trim();
    }

    private static String join(List<String> tokens) {
        StringBuilder out = new StringBuilder();
        for (String token : tokens) {
            if (out.length() > 0) out.append(' ');
            out.append(token);
        }
        return out.toString();
    }

    private static String append(String prefix, String token) {
        return prefix.isEmpty() ? token : prefix + " " + token;
    }
}
