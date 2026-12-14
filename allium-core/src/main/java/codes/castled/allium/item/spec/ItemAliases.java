package codes.castled.allium.item.spec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/** A snapshot of itemdb aliases. Each platform supplies its own registry and material renames. */
public final class ItemAliases {
    public static final ItemAliases EMPTY = new ItemAliases(Map.of(), name -> false, UnaryOperator.identity());
    private static final Pattern NUMERIC = Pattern.compile("[0-9]+(?::[0-9]+)?");
    private static final int MAX_ALIAS_DEPTH = 16;
    private static final int MAX_ALIAS_ITEMS = 64;
    private static final ItemSpecParser ALIAS_PARSER = new ItemSpecParser(true);

    private final Map<String, String> values;
    private final Predicate<String> canonical;
    private final UnaryOperator<String> adapt;

    public ItemAliases(Map<String, String> aliases, Predicate<String> canonical, UnaryOperator<String> adapt) {
        this.values = Map.copyOf(aliases);
        this.canonical = canonical;
        this.adapt = adapt;
    }

    public static boolean numeric(String id) {
        return !id.isEmpty() && Character.isDigit(id.charAt(0)) && NUMERIC.matcher(id).matches();
    }

    public String lookup(String reference) {
        String id = reference.toLowerCase(Locale.ROOT);
        if (id.contains(":") && !numeric(id)) return null;
        if (canonical.test(reference)) return null;
        String value = values.get(id);
        if (value == null && numeric(id)) {
            value = id.contains(":") && id.endsWith(":0") ? values.get(id.substring(0, id.length() - 2)) : values.get(id + ":0");
        }
        return value == null ? null : adapt.apply(value);
    }

    /** A leaf of an alias, with its own amount and metadata followed by the command's metadata. */
    public record ResolvedItem(ItemReference reference, List<MetaToken> tokens) {
        public ResolvedItem {
            tokens = List.copyOf(tokens);
        }
    }

    public List<ResolvedItem> expand(GiveSpec request) {
        return expand(request, ALIAS_PARSER);
    }

    public List<ResolvedItem> expand(GiveSpec request, ItemSpecParser parser) {
        List<ResolvedItem> result = new ArrayList<>();
        for (ItemReference reference : request.items()) {
            expand(reference, request.amount(), request.tokens(), result, 0, result.size() + MAX_ALIAS_ITEMS, parser);
        }
        return List.copyOf(result);
    }

    private void expand(ItemReference reference, OptionalInt fallback, List<MetaToken> tokens,
                        List<ResolvedItem> result, int depth, int limit, ItemSpecParser parser) {
        if (result.size() >= limit) throw new ItemSpecException("an item alias may contain at most " + MAX_ALIAS_ITEMS + " items");
        String text = reference.text();
        int open = ItemSpecLexer.indexOfOpenGroup(text);
        String name = open < 0 ? text : text.substring(0, open);
        String alias = lookup(name);
        if (alias == null) {
            result.add(new ResolvedItem(reference.amount().isPresent() ? reference : reference.withAmount(fallback), tokens));
            return;
        }
        if (depth >= MAX_ALIAS_DEPTH) throw new ItemSpecException("recursive or deeply nested item alias '" + name + "'");
        List<String> members = ItemSpecLexer.splitTopLevel(alias, ',');
        if (open >= 0 && (members.size() != 1 || alias.contains(";") || alias.contains(" "))) {
            throw new ItemSpecException("raw data cannot override a complex item alias");
        }
        for (String member : members) {
            GiveSpec parsed = parser.parse(adapt.apply(member.trim()) + (open < 0 ? "" : text.substring(open)));
            if (parsed.equip() || parsed.overflow().isPresent()) {
                throw new ItemSpecException("put delivery flags on the command, outside the item alias");
            }
            List<MetaToken> local = new ArrayList<>(parsed.tokens());
            local.addAll(tokens);
            for (ItemReference child : parsed.items()) {
                OptionalInt amount = child.amount().isPresent() ? child.amount() : parsed.amount();
                if (reference.amount().isPresent()) amount = reference.amount();
                expand(child.withAmount(amount), fallback, local, result, depth + 1, limit, parser);
            }
        }
    }
}
