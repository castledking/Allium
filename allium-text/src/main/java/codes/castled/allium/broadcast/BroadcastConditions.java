package codes.castled.allium.broadcast;

import codes.castled.allium.condition.Condition;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * {@code broadcasts.conditions} in config.yml: a broadcast with a condition goes only to the players
 * who match it. A condition with a mistake is reported and keeps its broadcast from everyone until
 * it is fixed, so a typo never sends a private broadcast to all.
 */
public final class BroadcastConditions {

    public static final BroadcastConditions NONE = new BroadcastConditions(Collections.<String, Condition>emptyMap());
    private static final Condition NOBODY = Condition.parse("false");

    private final Map<String, Condition> conditions;

    private BroadcastConditions(Map<String, Condition> conditions) {
        this.conditions = conditions;
    }

    /** Reads the section's values (broadcast name to condition text); null or empty is none. */
    public static BroadcastConditions read(Map<String, ?> section, Consumer<String> warn) {
        if (section == null || section.isEmpty()) return NONE;
        Map<String, Condition> read = new HashMap<String, Condition>();
        for (Map.Entry<String, ?> entry : section.entrySet()) {
            String name = entry.getKey().toLowerCase(Locale.ROOT);
            try {
                if (!(entry.getValue() instanceof String)) throw new IllegalArgumentException("Expected the condition as text");
                read.put(name, Condition.parse((String) entry.getValue()));
            } catch (IllegalArgumentException mistake) {
                warn.accept("broadcasts.conditions." + entry.getKey() + ": " + mistake.getMessage()
                        + "; nobody receives that broadcast until it is fixed");
                read.put(name, NOBODY);
            }
        }
        return new BroadcastConditions(Collections.unmodifiableMap(read));
    }

    /** Who may receive the broadcast named {@code name}: everyone when it has no condition. */
    public Condition condition(String name) {
        Condition condition = name == null ? null : conditions.get(name.toLowerCase(Locale.ROOT));
        return condition == null ? Condition.ALWAYS : condition;
    }
}
