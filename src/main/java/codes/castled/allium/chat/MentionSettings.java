package codes.castled.allium.chat;

import org.bukkit.configuration.ConfigurationSection;

/**
 * {@code chat.mentions} beyond the highlight and sound: what the mentioned player is shown, how
 * long a player waits before their mentions alert anyone again, and how many players one message
 * can alert.
 */
public record MentionSettings(String title, String subtitle, String actionBar,
                              int fadeIn, int stay, int fadeOut,
                              long cooldownMillis, int maxPerMessage) {

    /** Skips the cooldown and the per-message limit. */
    public static final String BYPASS = "allium.chat.mention.bypass";
    public static final MentionSettings NONE = new MentionSettings("", "", "", 5, 40, 10, 0, 0);

    public MentionSettings {
        title = title == null ? "" : title;
        subtitle = subtitle == null ? "" : subtitle;
        actionBar = actionBar == null ? "" : actionBar;
    }

    public boolean titled() {
        return !title.isBlank() || !subtitle.isBlank();
    }

    public static MentionSettings read(ConfigurationSection root) {
        ConfigurationSection section = root.getConfigurationSection("chat.mentions");
        if (section == null) return NONE;
        ConfigurationSection alert = section.getConfigurationSection("alert");
        return new MentionSettings(
                alert == null ? "" : alert.getString("title", ""),
                alert == null ? "" : alert.getString("subtitle", ""),
                alert == null ? "" : alert.getString("action-bar", ""),
                ticks(alert, "fade-in", 5), ticks(alert, "stay", 40), ticks(alert, "fade-out", 10),
                Math.round(bounded(section.getDouble("cooldown-seconds", 0), 0, 3600) * 1000),
                (int) bounded(section.getInt("max-per-message", 0), 0, 100));
    }

    private static int ticks(ConfigurationSection alert, String key, int fallback) {
        return alert == null ? fallback : (int) bounded(alert.getInt(key, fallback), 0, 200);
    }

    private static double bounded(double value, double min, double max) {
        return Double.isFinite(value) ? Math.max(min, Math.min(max, value)) : min;
    }
}
