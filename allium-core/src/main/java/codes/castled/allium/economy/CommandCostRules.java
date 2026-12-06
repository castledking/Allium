package codes.castled.allium.economy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * {@code command-policy.commands}: a price and a cooldown for any command, including other
 * plugins'. An entry names a command and, optionally, its first arguments ({@code kit starter}).
 * The command's aliases share its entry, and the entry with the most words wins.
 */
public final class CommandCostRules {

    public static final int MAX_KEY_LENGTH = 100;
    /** The cooldown table's action column holds at most this many characters. */
    static final int MAX_STORAGE_KEY_LENGTH = 32;

    public static final CommandCostRules EMPTY = new CommandCostRules(Map.of());

    /** A matched entry: its key as written in config (normalised) and its rule. */
    public record Match(String key, CommandActionPolicy.Rule rule) {
        /** How the command is named to the player: {@code /kit starter}. */
        public String display() {
            return "/" + key;
        }

        /** The key under which its cooldown is kept; never collides with a convenience action. */
        public String cooldownKey() {
            return storageKey(key);
        }

        /** The suffix of {@code allium.command.bypass.cost.<suffix>}: spaces become dots. */
        public String permissionSuffix() {
            return key.replace(' ', '.');
        }
    }

    private record Entry(String key, List<String> arguments, CommandActionPolicy.Rule rule) {}

    private final Map<String, List<Entry>> byCommand;
    private final int size;

    private CommandCostRules(Map<String, List<Entry>> byCommand) {
        this.byCommand = byCommand;
        int count = 0;
        for (List<Entry> entries : byCommand.values()) count += entries.size();
        this.size = count;
    }

    /**
     * Validates and indexes {@code rules}. Keys are normalised with {@link #normalize}; a key that
     * is empty, too long or written twice is refused. Free rules are left out.
     */
    public static CommandCostRules of(Map<String, CommandActionPolicy.Rule> rules) {
        Objects.requireNonNull(rules, "rules");
        Map<String, String> seen = new HashMap<>();
        Map<String, List<Entry>> byCommand = new LinkedHashMap<>();
        for (Map.Entry<String, CommandActionPolicy.Rule> each : rules.entrySet()) {
            String key = normalize(each.getKey());
            if (key.isEmpty()) {
                throw new IllegalArgumentException("command-policy.commands has an empty command name");
            }
            if (key.length() > MAX_KEY_LENGTH) {
                throw new IllegalArgumentException("command-policy.commands." + each.getKey() + " is longer than "
                        + MAX_KEY_LENGTH + " characters");
            }
            String earlier = seen.putIfAbsent(key, each.getKey());
            if (earlier != null) {
                throw new IllegalArgumentException("command-policy.commands has both '" + earlier + "' and '"
                        + each.getKey() + "', which name the same command");
            }
            CommandActionPolicy.Rule rule = Objects.requireNonNull(each.getValue(), "rule");
            if (rule.isFree()) continue;
            String[] words = key.split(" ");
            List<String> arguments = List.of(words).subList(1, words.length);
            byCommand.computeIfAbsent(words[0], ignored -> new ArrayList<>()).add(new Entry(key, arguments, rule));
        }
        if (byCommand.isEmpty()) return EMPTY;
        Map<String, List<Entry>> sorted = new LinkedHashMap<>();
        for (Map.Entry<String, List<Entry>> each : byCommand.entrySet()) {
            List<Entry> entries = new ArrayList<>(each.getValue());
            entries.sort(Comparator.comparingInt((Entry entry) -> entry.arguments().size()).reversed());
            sorted.put(each.getKey(), List.copyOf(entries));
        }
        return new CommandCostRules(Map.copyOf(sorted));
    }

    /**
     * A command line as rules compare it: lower case, without a leading slash, single spaces, and
     * the first word without its {@code plugin:} prefix.
     */
    public static String normalize(String raw) {
        if (raw == null) return "";
        String text = raw.trim();
        while (text.startsWith("/")) text = text.substring(1).trim();
        if (text.isEmpty()) return "";
        String[] words = text.toLowerCase(Locale.ROOT).split("\\s+");
        words[0] = withoutNamespace(words[0]);
        return String.join(" ", words).trim();
    }

    /** {@code essentials:kit} is {@code kit}. */
    public static String withoutNamespace(String label) {
        int colon = label.lastIndexOf(':');
        return colon >= 0 ? label.substring(colon + 1) : label;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public int size() {
        return size;
    }

    /** The command names entries start with. */
    public java.util.Set<String> commands() {
        return byCommand.keySet();
    }

    /** Whether any entry starts with one of these command names (each already normalised). */
    public boolean names(Collection<String> commandNames) {
        for (String name : commandNames) {
            if (byCommand.containsKey(name)) return true;
        }
        return false;
    }

    /**
     * The entry for a command known by {@code commandNames} (its typed label, name and aliases,
     * each normalised) run with {@code arguments}: the one with the most matching words.
     */
    public Optional<Match> match(Collection<String> commandNames, String[] arguments) {
        Entry best = null;
        for (String name : commandNames) {
            List<Entry> entries = byCommand.get(name);
            if (entries == null) continue;
            for (Entry entry : entries) {
                if (best != null && best.arguments().size() >= entry.arguments().size()) break;
                if (startsWith(arguments, entry.arguments())) {
                    best = entry;
                    break;
                }
            }
        }
        return best == null ? Optional.empty() : Optional.of(new Match(best.key(), best.rule()));
    }

    private static boolean startsWith(String[] arguments, List<String> expected) {
        if (arguments.length < expected.size()) return false;
        for (int i = 0; i < expected.size(); i++) {
            if (!expected.get(i).equals(arguments[i].toLowerCase(Locale.ROOT))) return false;
        }
        return true;
    }

    /**
     * {@code /<key>}, or when that is longer than the cooldown table allows, its start and a hash
     * of the whole key. Convenience actions never start with a slash, so the two never collide.
     */
    static String storageKey(String key) {
        String full = "/" + key;
        if (full.length() <= MAX_STORAGE_KEY_LENGTH) return full;
        String hash;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            hash = HexFormat.of().formatHex(digest, 0, 4);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        return full.substring(0, MAX_STORAGE_KEY_LENGTH - hash.length() - 1) + "~" + hash;
    }
}
