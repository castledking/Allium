package codes.castled.allium.voting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A read-only view of one YAML file, or one section of it, as nested maps. Each platform parses the
 * file its own way (Bukkit's YAML on Paper, Allium's reader on Fabric and NeoForge) and hands the
 * result here, so the voting service never touches a platform type. Paths use dots.
 */
public final class VoteSettings {
    private final Map<String, Object> values;

    public VoteSettings(Map<String, ?> values) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (values != null) copy.putAll(values);
        this.values = copy;
    }

    public static VoteSettings empty() {
        return new VoteSettings(Collections.emptyMap());
    }

    private Object raw(String path) {
        if (values.containsKey(path)) return values.get(path);
        Object current = values;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) return null;
            current = map.get(part);
            if (current == null) return null;
        }
        return current;
    }

    public boolean contains(String path) {
        return raw(path) != null;
    }

    public String string(String path, String fallback) {
        Object value = raw(path);
        if (value == null || value instanceof Map || value instanceof List) return fallback;
        return String.valueOf(value);
    }

    public boolean bool(String path, boolean fallback) {
        String value = string(path, null);
        if (value == null) return fallback;
        if (value.equalsIgnoreCase("true") || value.equalsIgnoreCase("yes") || value.equalsIgnoreCase("on")) return true;
        if (value.equalsIgnoreCase("false") || value.equalsIgnoreCase("no") || value.equalsIgnoreCase("off")) return false;
        return fallback;
    }

    public int integer(String path, int fallback) {
        String value = string(path, null);
        if (value == null) return fallback;
        try {
            return (int) Double.parseDouble(value.trim());
        } catch (NumberFormatException bad) {
            return fallback;
        }
    }

    public long longValue(String path, long fallback) {
        String value = string(path, null);
        if (value == null) return fallback;
        try {
            return (long) Double.parseDouble(value.trim());
        } catch (NumberFormatException bad) {
            return fallback;
        }
    }

    /** A list of scalars; a single scalar reads as a one-item list. */
    public List<String> strings(String path) {
        Object value = raw(path);
        if (value == null || value instanceof Map) return Collections.emptyList();
        if (value instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) if (item != null && !(item instanceof Map)) out.add(String.valueOf(item));
            return out;
        }
        return List.of(String.valueOf(value));
    }

    /** The section at {@code path}, or an empty one. */
    public VoteSettings section(String path) {
        Object value = raw(path);
        if (!(value instanceof Map<?, ?> map)) return empty();
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) copy.put(String.valueOf(entry.getKey()), entry.getValue());
        return new VoteSettings(copy);
    }

    public boolean isSection(String path) {
        return raw(path) instanceof Map;
    }

    /** The keys of this level, in file order. */
    public Set<String> keys() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(values.keySet()));
    }

    public boolean isEmpty() {
        return values.isEmpty();
    }
}
