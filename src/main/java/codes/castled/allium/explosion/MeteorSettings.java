package codes.castled.allium.explosion;

import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.function.Consumer;

/** A strike keeps the speed, radius and timings shown when it launched. */
public record MeteorSettings(List<Integer> radii, int defaultPower, int borderTicks, int range, int countdownTicks,
                             int descentTicks, int aftermathTicks, double knockback, int blocksPerSecond,
                             boolean fallingBlocks) {
    static final MeteorSettings DEFAULT = new MeteorSettings(List.of(3, 4, 5, 6, 7), 3, 2, 96, 60, 40, 80, 1.6, 160, true);

    public MeteorSettings {
        radii = List.copyOf(radii);
    }

    public int radius(int power) {
        return radii.get(power - 1);
    }

    static MeteorSettings read(ConfigurationSection root, Consumer<String> warn) {
        if (!root.contains("meteor")) return DEFAULT;
        List<Integer> radii = DEFAULT.radii;
        if (root.contains("meteor.radii")) {
            List<?> raw = root.getList("meteor.radii", List.of());
            if (validRadii(raw)) {
                radii = root.getIntegerList("meteor.radii");
            } else {
                warn.accept("explosions.yml: meteor.radii needs five increasing integers from 2 to 10; using " + radii + ".");
            }
        }
        double knockback = root.getDouble("meteor.knockback", DEFAULT.knockback);
        if (!(root.get("meteor.knockback", DEFAULT.knockback) instanceof Number)
                || !Double.isFinite(knockback) || knockback < 0 || knockback > 4) {
            warn.accept("explosions.yml: meteor.knockback must be 0 to 4; using 1.6.");
            knockback = DEFAULT.knockback;
        }
        return new MeteorSettings(radii,
                bounded(root, "default-power", DEFAULT.defaultPower, 1, 5, warn),
                bounded(root, "border-ticks", DEFAULT.borderTicks, 1, 20, warn),
                bounded(root, "range", DEFAULT.range, 1, 192, warn),
                bounded(root, "countdown-seconds", DEFAULT.countdownTicks / 20, 1, 10, warn) * 20,
                bounded(root, "descent-ticks", DEFAULT.descentTicks, 10, 120, warn),
                bounded(root, "aftermath-seconds", DEFAULT.aftermathTicks / 20, 1, 30, warn) * 20,
                knockback,
                bounded(root, "blocks-per-second", DEFAULT.blocksPerSecond, 1, 1000, warn),
                ExplosionSettings.fallingBlocks(root, "meteor.animation", DEFAULT.fallingBlocks, warn));
    }

    private static boolean validRadii(List<?> values) {
        int previous = 1;
        for (Object value : values) {
            if (!(value instanceof Integer radius) || radius <= previous || radius > 10) return false;
            previous = radius;
        }
        return values.size() == 5;
    }

    private static int bounded(ConfigurationSection root, String key, int fallback, int min, int max, Consumer<String> warn) {
        String path = "meteor." + key;
        if (!root.contains(path)) return fallback;
        int value = root.getInt(path);
        if (root.isInt(path) && value >= min && value <= max) return value;
        warn.accept("explosions.yml: " + path + " must be " + min + " to " + max + "; using " + fallback + ".");
        return fallback;
    }
}
