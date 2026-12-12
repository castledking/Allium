package codes.castled.allium.afk;

import codes.castled.allium.condition.Condition;
import codes.castled.allium.condition.ConditionContext;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Ordered AFK timer overrides from {@code info.afk.tiers}. */
public final class AfkTiers {
    public static final class Timers {
        private final long autoMillis;
        private final long kickMillis;

        private Timers(long autoSeconds, long kickSeconds) {
            autoMillis = TimeUnit.SECONDS.toMillis(autoSeconds);
            kickMillis = TimeUnit.SECONDS.toMillis(kickSeconds);
        }

        public boolean autoDue(long idleMillis) {
            return autoMillis > 0 && idleMillis >= autoMillis;
        }

        public boolean kickDue(long afkMillis) {
            return kickMillis > 0 && afkMillis >= kickMillis;
        }
    }

    private static final class Tier {
        final long priority;
        final String permission;
        final Condition condition;
        final Timers timers;

        Tier(long priority, String permission, Condition condition, Timers timers) {
            this.priority = priority;
            this.permission = permission;
            this.condition = condition;
            this.timers = timers;
        }
    }

    private final Timers defaults;
    private final List<Tier> tiers;

    private AfkTiers(Timers defaults, List<Tier> tiers) {
        this.defaults = defaults;
        this.tiers = tiers;
    }

    public static AfkTiers read(long autoSeconds, long kickSeconds, Map<String, ?> sections, Consumer<String> warn) {
        List<Tier> tiers = new ArrayList<>();
        for (Map.Entry<String, ?> entry : sections.entrySet()) {
            try {
                if (!(entry.getValue() instanceof Map<?, ?>)) throw new IllegalArgumentException("expected a tier section");
                Map<?, ?> section = (Map<?, ?>) entry.getValue();
                String permission = text(section, "permission").trim();
                if (permission.isEmpty()) throw new IllegalArgumentException("permission is required");
                long priority = number(section, "priority", 0);
                Condition condition = Condition.parse(text(section, "when"));
                long auto = number(section, "auto-afk-seconds", autoSeconds);
                long kick = number(section, "kick-after-seconds", kickSeconds);
                if (auto < -1 || kick < -1) throw new IllegalArgumentException("timers must be -1 or a nonnegative number of seconds");
                tiers.add(new Tier(priority, permission, condition, new Timers(auto, kick)));
            } catch (IllegalArgumentException invalid) {
                warn.accept("info.afk.tiers." + entry.getKey() + ": " + invalid.getMessage());
            }
        }
        // Stable sort keeps declaration order for equal priorities.
        tiers.sort(Comparator.comparingLong((Tier tier) -> tier.priority).reversed());
        return new AfkTiers(new Timers(autoSeconds, kickSeconds), Collections.unmodifiableList(tiers));
    }

    public Timers forPlayer(Predicate<String> permission, Supplier<ConditionContext> context) {
        ConditionContext facts = null;
        for (Tier tier : tiers) {
            if (!permission.test(tier.permission)) continue;
            if (tier.condition == Condition.ALWAYS) return tier.timers;
            if (facts == null) facts = context.get();
            if (tier.condition.test(facts)) return tier.timers;
        }
        return defaults;
    }

    private static String text(Map<?, ?> values, String key) {
        Object value = values.get(key);
        if (value == null) return "";
        if (value instanceof String) return (String) value;
        throw new IllegalArgumentException(key + " must be text");
    }

    private static long number(Map<?, ?> values, String key, long fallback) {
        Object value = values.get(key);
        if (value == null) return fallback;
        try {
            return new BigDecimal(value.toString()).longValueExact();
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new IllegalArgumentException(key + " must be a whole number");
        }
    }
}
