package codes.castled.allium.teleport;

import codes.castled.allium.text.TextAnimator;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.configuration.ConfigurationSection;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * {@code teleport.warmup-bar}: a boss bar shown while a teleport warms up. It empties as the time runs
 * out ({@code progress: drain}) or fills up ({@code progress: fill}); empty text shows no bar.
 */
public record WarmupBar(String text, BarColor color, BarStyle style, boolean fill) {

    public static final String PATH = "teleport.warmup-bar";
    /** The bar's id for {@link TextAnimator#showBar}. */
    public static final String ID = "teleport-warmup";
    public static final WarmupBar NONE = new WarmupBar("", BarColor.YELLOW, BarStyle.SOLID, false);

    public WarmupBar {
        text = text == null ? "" : text;
    }

    public boolean enabled() {
        return !text.isBlank();
    }

    /** The text with {@code {time}} and {@code {warmup}} set to the seconds left. */
    public String text(long secondsLeft) {
        String seconds = Long.toString(secondsLeft);
        return text.replace("{time}", seconds).replace("{warmup}", seconds);
    }

    /** How full the bar is with {@code remaining} of {@code total} milliseconds to go. */
    public double progress(long remaining, long total) {
        if (total <= 0) return fill ? 1 : 0;
        double left = Math.max(0, Math.min(1, remaining / (double) total));
        return fill ? 1 - left : left;
    }

    /** Reads the section, falling back to the defaults for a colour, style or progress it doesn't know. */
    public static WarmupBar read(ConfigurationSection root, Consumer<String> warn) {
        ConfigurationSection section = root.getConfigurationSection(PATH);
        if (section == null) return NONE;
        String text = section.getString("text", "");
        BarColor color = parse(BarColor.class, section.getString("color", "yellow"), BarColor.YELLOW, "color", warn);
        BarStyle style = parse(BarStyle.class, section.getString("style", "solid"), BarStyle.SOLID, "style", warn);
        String progress = section.getString("progress", "drain").trim().toLowerCase(Locale.ROOT);
        if (!progress.equals("drain") && !progress.equals("fill")) {
            warn.accept(PATH + ".progress must be drain or fill, not '" + progress + "'; using drain");
            progress = "drain";
        }
        return new WarmupBar(text, color, style, progress.equals("fill"));
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String raw, E fallback, String key, Consumer<String> warn) {
        String name = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException unknown) {
            StringBuilder known = new StringBuilder();
            for (E value : type.getEnumConstants()) {
                if (known.length() > 0) known.append(", ");
                known.append(value.name().toLowerCase(Locale.ROOT).replace('_', '-'));
            }
            warn.accept(PATH + "." + key + " '" + raw + "' is not one of " + known + "; using "
                    + fallback.name().toLowerCase(Locale.ROOT).replace('_', '-'));
            return fallback;
        }
    }
}
