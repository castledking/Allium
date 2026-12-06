package codes.castled.allium.preference;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * A patch of preference values. Each entry sets a value, or unsets it ({@link Optional#empty()})
 * so the configured default applies again. Fields not in the patch are never touched, so a patch
 * can never write defaults over stored data.
 */
public final class PreferenceChange {

    private final Map<PreferenceKey, Optional<Object>> entries;
    private final Map<String, Optional<Boolean>> toggles;

    private PreferenceChange(Map<PreferenceKey, Optional<Object>> entries) {
        this(entries, Map.of());
    }

    private PreferenceChange(Map<PreferenceKey, Optional<Object>> entries, Map<String, Optional<Boolean>> toggles) {
        this.entries = Collections.unmodifiableMap(entries);
        this.toggles = Map.copyOf(toggles);
    }

    public static PreferenceChange set(PreferenceKey key, Object value) {
        return new PreferenceChange(new EnumMap<>(Map.of(key, Optional.of(key.validate(value)))));
    }

    public static PreferenceChange unset(PreferenceKey key) {
        return new PreferenceChange(new EnumMap<>(Map.of(key, Optional.empty())));
    }

    public PreferenceChange andSet(PreferenceKey key, Object value) {
        EnumMap<PreferenceKey, Optional<Object>> copy = new EnumMap<>(PreferenceKey.class);
        copy.putAll(entries);
        copy.put(key, Optional.ofNullable(key.validate(value)));
        return new PreferenceChange(copy, toggles);
    }

    public PreferenceChange andUnset(PreferenceKey key) {
        EnumMap<PreferenceKey, Optional<Object>> copy = new EnumMap<>(PreferenceKey.class);
        copy.putAll(entries);
        copy.put(key, Optional.empty());
        return new PreferenceChange(copy, toggles);
    }

    /** A null value clears an override and restores the registered default. */
    public static PreferenceChange toggle(String id, Boolean value) {
        if (id.length() > 128 || !id.matches("[a-z0-9_-]+:[a-z0-9_.-]+")) {
            throw new IllegalArgumentException("Invalid toggle ID: " + id);
        }
        return new PreferenceChange(Map.of(), Map.of(id, Optional.ofNullable(value)));
    }

    public Map<String, Optional<Boolean>> toggles() {
        return toggles;
    }

    public Map<PreferenceKey, Optional<Object>> entries() {
        return entries;
    }

    public boolean isEmpty() {
        return entries.isEmpty() && toggles.isEmpty();
    }

    /** {@code {accept-messages=false, message-sound-restore=unset}}, in key order. */
    public String describe() {
        StringBuilder out = new StringBuilder("{");
        for (Map.Entry<PreferenceKey, Optional<Object>> e : entries.entrySet()) {
            if (out.length() > 1) {
                out.append(", ");
            }
            out.append(e.getKey().configName()).append('=').append(e.getValue().map(String::valueOf).orElse("unset"));
        }
        toggles.forEach((id, value) -> {
            if (out.length() > 1) out.append(", ");
            out.append(id).append('=').append(value.map(String::valueOf).orElse("unset"));
        });
        return out.append('}').toString();
    }

    @Override
    public String toString() {
        return describe();
    }
}
