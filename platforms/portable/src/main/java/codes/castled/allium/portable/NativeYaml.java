package codes.castled.allium.portable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure Java 8 zero-dependency YAML subset reader for {@code plugins/Allium/config.yml} and
 * {@code plugins/Allium/lang/*.yml} on native Fabric (1.14–26.3) and NeoForge (1.20.2–26.3).
 *
 * <p>Flattens nested mappings into dotted paths (e.g. {@code discord.channels.moderation.webhook}),
 * supports single/double quoted scalars, comments, inline {@code [a, b]} lists, inline flat
 * {@code {x: 1, z: 2}} maps, and block {@code - item} lists.
 *
 * <p>{@link #root()} gives the same document as nested {@link Section}s, for files whose keys may
 * themselves contain dots (such as portal names in {@code rtp.yml}), and
 * {@link #replaceTopLevel(List, String, Map)} rewrites one top-level section in place, keeping every
 * other line and comment of the file.
 */
public final class NativeYaml {
    private static final Pattern PLAIN_NUMBER = Pattern.compile("-?\\d{1,18}(\\.\\d{1,12})?");
    private static final Pattern PLAIN_WORD = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*");

    private final Map<String, String> scalars;
    private final Map<String, List<String>> lists;
    private final Map<String, Object> tree;

    private NativeYaml(Map<String, String> scalars, Map<String, List<String>> lists, Map<String, Object> tree) {
        this.scalars = scalars;
        this.lists = lists;
        this.tree = tree;
    }

    public static NativeYaml empty() {
        return new NativeYaml(Collections.<String, String>emptyMap(), Collections.<String, List<String>>emptyMap(),
                Collections.<String, Object>emptyMap());
    }

    public static NativeYaml load(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) return empty();
        return parse(Files.readAllLines(file, StandardCharsets.UTF_8));
    }

    public static NativeYaml parse(List<String> lines) {
        Map<String, String> scalars = new LinkedHashMap<String, String>();
        Map<String, List<String>> lists = new LinkedHashMap<String, List<String>>();
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        List<Integer> indents = new ArrayList<Integer>();
        List<String> path = new ArrayList<String>();
        // containers.get(i) holds the value of path.get(i); null below a key that is not a section.
        List<Map<String, Object>> containers = new ArrayList<Map<String, Object>>();
        String activeListKey = null;
        int activeListIndent = -1;

        for (String rawLine : lines) {
            if (rawLine == null) continue;
            int indent = countLeadingSpaces(rawLine);
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;

            // Block list item: "- value"
            if (trimmed.startsWith("- ") || "-".equals(trimmed)) {
                String itemRaw = trimmed.length() > 1 ? trimmed.substring(1).trim() : "";
                while (!indents.isEmpty() && indent < indents.get(indents.size() - 1)) {
                    indents.remove(indents.size() - 1);
                    path.remove(path.size() - 1);
                    containers.remove(containers.size() - 1);
                }
                String targetKey = (activeListKey != null && indent >= activeListIndent)
                        ? activeListKey
                        : joinPath(path);
                if (!targetKey.isEmpty()) {
                    List<String> list = lists.get(targetKey);
                    if (list == null) {
                        list = new ArrayList<String>();
                        lists.put(targetKey, list);
                    }
                    String val = unquote(stripInlineComment(itemRaw));
                    if (!val.isEmpty()) list.add(val);
                    Map<String, Object> holder = containers.isEmpty() ? null : containers.get(containers.size() - 1);
                    if (holder != null) {
                        String name = path.get(path.size() - 1);
                        Object existing = holder.get(name);
                        if (existing instanceof Map && ((Map<?, ?>) existing).isEmpty()) {
                            holder.put(name, list);
                        } else if (existing instanceof List && existing != list) {
                            holder.put(name, list);
                        }
                    }
                }
                continue;
            }

            activeListKey = null;
            activeListIndent = -1;

            int colon = findKeyColon(trimmed);
            if (colon <= 0) continue;

            String key = unquote(trimmed.substring(0, colon).trim());
            if (key.isEmpty()) continue;
            String rest = trimmed.substring(colon + 1).trim();

            while (!indents.isEmpty() && indent <= indents.get(indents.size() - 1)) {
                indents.remove(indents.size() - 1);
                path.remove(path.size() - 1);
                containers.remove(containers.size() - 1);
            }
            Map<String, Object> parent;
            if (containers.isEmpty()) {
                parent = root;
            } else {
                Map<String, Object> above = containers.get(containers.size() - 1);
                Object section = above == null ? null : above.get(path.get(path.size() - 1));
                parent = section instanceof Map ? castMap(section) : null;
            }
            indents.add(indent);
            path.add(key);
            containers.add(parent);
            String fullKey = joinPath(path);

            String valuePart = stripInlineComment(rest);
            if (valuePart.isEmpty() || "{}".equals(valuePart)) {
                activeListKey = fullKey;
                activeListIndent = indent;
                if (parent != null) parent.put(key, new LinkedHashMap<String, Object>());
            } else if (valuePart.startsWith("[") && valuePart.endsWith("]")) {
                List<String> items = parseInlineList(valuePart.substring(1, valuePart.length() - 1));
                lists.put(fullKey, items);
                if (parent != null) parent.put(key, items);
            } else if (valuePart.startsWith("{") && valuePart.endsWith("}")) {
                Map<String, Object> inline = new LinkedHashMap<String, Object>();
                for (String entry : splitTopLevel(valuePart.substring(1, valuePart.length() - 1))) {
                    int entryColon = findKeyColon(entry);
                    if (entryColon <= 0) continue;
                    String entryKey = unquote(entry.substring(0, entryColon).trim());
                    String entryValue = unquote(entry.substring(entryColon + 1).trim());
                    if (entryKey.isEmpty()) continue;
                    inline.put(entryKey, entryValue);
                    scalars.put(fullKey + "." + entryKey, entryValue);
                }
                if (parent != null) parent.put(key, inline);
            } else {
                String value = unquote(valuePart);
                scalars.put(fullKey, value);
                if (parent != null) parent.put(key, value);
            }
        }
        return new NativeYaml(scalars, lists, root);
    }

    /** The document as nested sections, keyed by each key's own text (dots included). */
    public Section root() {
        return new Section(tree);
    }

    /**
     * One level of the document: scalars are strings, lists are lists of strings and nested mappings
     * are sections. Keys keep their order and their own text, so {@code west.gate} is one key.
     */
    public static final class Section {
        private final Map<String, Object> values;

        Section(Map<String, Object> values) {
            this.values = values;
        }

        public Set<String> keys() {
            return Collections.unmodifiableSet(values.keySet());
        }

        public boolean contains(String key) {
            return values.containsKey(key);
        }

        /** The section under {@code key}, or null when there is none (or it is a scalar or a list). */
        public Section section(String key) {
            Object value = values.get(key);
            return value instanceof Map ? new Section(castMap(value)) : null;
        }

        public boolean isScalar(String key) {
            return values.get(key) instanceof String;
        }

        public String getString(String key, String fallback) {
            Object value = values.get(key);
            return value instanceof String ? (String) value : fallback;
        }

        public List<String> getStringList(String key) {
            Object value = values.get(key);
            if (!(value instanceof List)) return Collections.emptyList();
            List<String> out = new ArrayList<String>();
            for (Object item : (List<?>) value) out.add(String.valueOf(item));
            return Collections.unmodifiableList(out);
        }

        /** A deep, mutable copy, for editing and {@link #replaceTopLevel(List, String, Map)}. */
        public Map<String, Object> toMap() {
            return deepCopy(values);
        }
    }

    /**
     * {@code lines} with the top-level section {@code key} replaced by {@code value} (or appended when
     * the file has none). Lines and comments outside that section are kept as they are; comments at
     * the left margin just before the next top-level key stay with that key.
     */
    public static List<String> replaceTopLevel(List<String> lines, String key, Map<String, ?> value) {
        List<String> section = new ArrayList<String>();
        emit(section, 0, key, value);
        return replaceTopLevelLines(lines, key, section);
    }

    /**
     * As {@link #replaceTopLevel(List, String, Map)}, with the section already written as
     * {@code section} (its first line being {@code key:}), for shapes the emitter does not write,
     * such as a list of mappings.
     */
    public static List<String> replaceTopLevelLines(List<String> lines, String key, List<String> section) {
        int start = -1;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int colon = findKeyColon(line);
            if (colon > 0 && !line.startsWith(" ") && !line.startsWith("\t") && !line.startsWith("#")
                    && key.equals(unquote(line.substring(0, colon).trim()))) {
                start = i;
                break;
            }
        }
        List<String> out = new ArrayList<String>(lines.size() + section.size());
        if (start < 0) {
            out.addAll(lines);
            if (!out.isEmpty() && !out.get(out.size() - 1).trim().isEmpty()) out.add("");
            out.addAll(section);
            return out;
        }
        int end = start + 1;
        while (end < lines.size()) {
            String line = lines.get(end);
            if (!line.trim().isEmpty() && !Character.isWhitespace(line.charAt(0))
                    && line.charAt(0) != '#' && line.charAt(0) != '-') break;
            end++;
        }
        if (end < lines.size()) {
            while (end - 1 > start && (lines.get(end - 1).trim().isEmpty() || lines.get(end - 1).startsWith("#"))) end--;
        }
        out.addAll(lines.subList(0, start));
        out.addAll(section);
        out.addAll(lines.subList(end, lines.size()));
        return out;
    }

    /** Writes {@code lines} to {@code file} through a temporary file, so a crash never leaves half a file. */
    public static void writeAtomically(Path file, List<String> lines) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
        try {
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void emit(List<String> out, int indent, String key, Object value) {
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < indent; i++) pad.append(' ');
        String head = pad + quoteKey(key) + ":";
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            if (map.isEmpty()) {
                out.add(head + " {}");
            } else if (indent >= 4 && allScalars(map)) {
                StringBuilder flow = new StringBuilder(head).append(" {");
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) flow.append(", ");
                    first = false;
                    flow.append(quoteKey(String.valueOf(entry.getKey()))).append(": ").append(quote(entry.getValue()));
                }
                out.add(flow.append('}').toString());
            } else {
                out.add(head);
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    emit(out, indent + 2, String.valueOf(entry.getKey()), entry.getValue());
                }
            }
        } else if (value instanceof List) {
            StringBuilder flow = new StringBuilder(head).append(" [");
            boolean first = true;
            for (Object item : (List<?>) value) {
                if (!first) flow.append(", ");
                first = false;
                flow.append(quote(item));
            }
            out.add(flow.append(']').toString());
        } else {
            out.add(head + " " + quote(value));
        }
    }

    private static boolean allScalars(Map<?, ?> map) {
        for (Object value : map.values()) {
            if (value instanceof Map || value instanceof List) return false;
        }
        return true;
    }

    private static String quoteKey(String key) {
        return PLAIN_WORD.matcher(key).matches() || PLAIN_NUMBER.matcher(key).matches() ? key : quote(key);
    }

    /** A scalar as YAML: numbers and plain words bare, anything else single-quoted. */
    static String quote(Object value) {
        if (value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        String text = String.valueOf(value);
        String lower = text.toLowerCase(Locale.ROOT);
        boolean reserved = "true".equals(lower) || "false".equals(lower) || "yes".equals(lower) || "no".equals(lower)
                || "on".equals(lower) || "off".equals(lower) || "null".equals(lower) || "~".equals(lower);
        if (!reserved && (PLAIN_NUMBER.matcher(text).matches() || PLAIN_WORD.matcher(text).matches())) return text;
        return "'" + text.replace("'", "''") + "'";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    private static Map<String, Object> deepCopy(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map) value = deepCopy(castMap(value));
            else if (value instanceof List) value = new ArrayList<Object>((List<?>) value);
            copy.put(entry.getKey(), value);
        }
        return copy;
    }

    private static List<String> splitTopLevel(String inside) {
        List<String> parts = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < inside.length(); i++) {
            char c = inside.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle && (i == 0 || inside.charAt(i - 1) != '\\')) inDouble = !inDouble;
            if (c == ',' && !inSingle && !inDouble) {
                if (current.toString().trim().length() > 0) parts.add(current.toString().trim());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (current.toString().trim().length() > 0) parts.add(current.toString().trim());
        return parts;
    }

    public String getString(String key, String fallback) {
        String v = scalars.get(key);
        return v == null ? fallback : v;
    }

    public boolean getBoolean(String key, boolean fallback) {
        String v = scalars.get(key);
        if (v == null) return fallback;
        String lower = v.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(lower) || "yes".equals(lower) || "on".equals(lower)) return true;
        if ("false".equals(lower) || "no".equals(lower) || "off".equals(lower)) return false;
        return fallback;
    }

    public int getInt(String key, int fallback) {
        String v = scalars.get(key);
        if (v == null) return fallback;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public long getLong(String key, long fallback) {
        String v = scalars.get(key);
        if (v == null) return fallback;
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public List<String> getStringList(String key) {
        List<String> list = lists.get(key);
        return list == null ? Collections.<String>emptyList() : Collections.unmodifiableList(list);
    }

    public boolean contains(String key) {
        return scalars.containsKey(key) || lists.containsKey(key);
    }

    public int size() {
        return scalars.size() + lists.size();
    }

    private static int countLeadingSpaces(String line) {
        int count = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') count++;
            else if (c == '\t') count += 2;
            else break;
        }
        return count;
    }

    private static int findKeyColon(String line) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle && (i == 0 || line.charAt(i - 1) != '\\')) {
                inDouble = !inDouble;
            } else if (c == ':' && !inSingle && !inDouble) {
                if (i + 1 == line.length() || Character.isWhitespace(line.charAt(i + 1))) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String stripInlineComment(String raw) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle && (i == 0 || raw.charAt(i - 1) != '\\')) {
                inDouble = !inDouble;
            } else if (c == '#' && !inSingle && !inDouble && (i == 0 || Character.isWhitespace(raw.charAt(i - 1)))) {
                return raw.substring(0, i).trim();
            }
        }
        return raw.trim();
    }

    private static List<String> parseInlineList(String inside) {
        String trimmed = inside.trim();
        if (trimmed.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
                current.append(c);
            } else if (c == '"' && !inSingle && (i == 0 || trimmed.charAt(i - 1) != '\\')) {
                inDouble = !inDouble;
                current.append(c);
            } else if (c == ',' && !inSingle && !inDouble) {
                String val = unquote(current.toString().trim());
                if (!val.isEmpty()) out.add(val);
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        String last = unquote(current.toString().trim());
        if (!last.isEmpty()) out.add(last);
        return out;
    }

    private static String unquote(String value) {
        if (value == null) return "";
        String t = value.trim();
        if (t.length() >= 2 && t.startsWith("'") && t.endsWith("'")) {
            return t.substring(1, t.length() - 1).replace("''", "'");
        }
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            String inner = t.substring(1, t.length() - 1);
            StringBuilder sb = new StringBuilder(inner.length());
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '\\' && i + 1 < inner.length()) {
                    char next = inner.charAt(++i);
                    switch (next) {
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        default: sb.append(next); break;
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        return t;
    }

    private static String joinPath(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append('.');
            sb.append(parts.get(i));
        }
        return sb.toString();
    }
}
