package codes.castled.allium.portable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Command descriptions and usage-line descriptions from {@code command-usages.tsv}, the table the
 * build writes from the command specs. Native usage cards and {@code /help} read their wording
 * from it; the forms themselves come from the command tree, which is what the server accepts.
 */
public final class NativeUsageTable {
    public static final String RESOURCE = "command-usages.tsv";

    /** One command: its name, description and described forms. */
    public static final class Family {
        public final String name;
        public final String description;
        private final Map<String, String> lines = new HashMap<String, String>();

        Family(String name, String description) {
            this.name = name;
            this.description = description == null ? "" : description;
        }

        /** The description of the form written {@code syntax} (after the label), or "" when none. */
        public String describe(String syntax) {
            String found = lines.get(normalize(syntax));
            return found == null ? "" : found;
        }
    }

    private static final NativeUsageTable EMPTY = new NativeUsageTable(Collections.<String, Family>emptyMap());
    private static volatile NativeUsageTable bundled;

    private final Map<String, Family> byLabel;

    private NativeUsageTable(Map<String, Family> byLabel) {
        this.byLabel = byLabel;
    }

    /** The table bundled in this JAR; empty when it is missing. */
    public static NativeUsageTable bundled() {
        NativeUsageTable table = bundled;
        if (table != null) return table;
        table = EMPTY;
        InputStream in = NativeUsageTable.class.getClassLoader().getResourceAsStream(RESOURCE);
        if (in != null) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                table = parse(reader);
            } catch (IOException unreadable) {
                table = EMPTY;
            }
        }
        bundled = table;
        return table;
    }

    public static NativeUsageTable parse(BufferedReader reader) throws IOException {
        Map<String, Family> byLabel = new HashMap<String, Family>();
        Family current = null;
        for (String row; (row = reader.readLine()) != null; ) {
            if (row.isEmpty() || row.startsWith("#")) continue;
            String[] cells = row.split("\t", -1);
            if ("C".equals(cells[0]) && cells.length >= 4) {
                current = new Family(cells[1].toLowerCase(Locale.ROOT), cells[3]);
                byLabel.put(current.name, current);
                if (!cells[2].isEmpty()) {
                    for (String alias : cells[2].split(",")) {
                        String key = alias.trim().toLowerCase(Locale.ROOT);
                        if (!key.isEmpty() && !byLabel.containsKey(key)) byLabel.put(key, current);
                    }
                }
            } else if ("U".equals(cells[0]) && cells.length >= 3 && current != null) {
                String key = normalize(cells[1]);
                if (!current.lines.containsKey(key)) current.lines.put(key, cells[2]);
            }
        }
        return new NativeUsageTable(Collections.unmodifiableMap(byLabel));
    }

    /** The command named or aliased {@code label} ({@code allium:} prefix ignored), or null. */
    public Family family(String label) {
        if (label == null) return null;
        String bare = label.substring(label.lastIndexOf(':') + 1).toLowerCase(Locale.ROOT);
        return byLabel.get(bare);
    }

    /** The first family found among {@code labels}, or null. */
    public Family family(List<String> labels) {
        for (String label : labels) {
            Family found = family(label);
            if (found != null) return found;
        }
        return null;
    }

    public int size() {
        return byLabel.size();
    }

    /**
     * Lower case, single spaces, {@code <a|b>} and {@code (a|b)} written alike, and choices in one
     * order ({@code <whitelist|blacklist>} is {@code <blacklist|whitelist>}): older Brigadier lists
     * a node's words alphabetically.
     */
    static String normalize(String syntax) {
        if (syntax == null) return "";
        String text = syntax.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT).replace('(', '<').replace(')', '>');
        StringBuilder out = new StringBuilder();
        for (String token : tokens(text)) {
            if (out.length() > 0) out.append(' ');
            if (token.length() > 2 && token.startsWith("<") && token.endsWith(">") && token.contains("|")
                    && token.indexOf('<', 1) < 0) {
                List<String> choices = new ArrayList<String>(java.util.Arrays.asList(token.substring(1, token.length() - 1).split("\\|")));
                Collections.sort(choices);
                out.append('<').append(String.join("|", choices)).append('>');
            } else {
                out.append(token);
            }
        }
        return out.toString();
    }

    /** Splits a usage on spaces outside {@code <>}, {@code []} and {@code ()}. */
    public static List<String> tokens(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null || text.trim().isEmpty()) return out;
        StringBuilder current = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<' || c == '[' || c == '(') depth++;
            else if ((c == '>' || c == ']' || c == ')') && depth > 0) depth--;
            if (c == ' ' && depth == 0) {
                if (current.length() > 0) {
                    out.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }
            current.append(c);
        }
        if (current.length() > 0) out.add(current.toString());
        return out;
    }

    /** Whether a usage token is an argument ({@code <player>}, {@code [page]}) rather than a word to type. */
    public static boolean isArgument(String token) {
        return !token.isEmpty() && (token.charAt(0) == '<' || token.charAt(0) == '[');
    }
}
