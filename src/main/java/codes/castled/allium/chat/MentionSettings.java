package codes.castled.allium.chat;

import org.bukkit.configuration.ConfigurationSection;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * {@code chat.mentions} beyond the highlight and sound: what the mentioned player is shown, how
 * long a player waits before their mentions alert anyone again, how many players one message
 * can alert, and the {@code @<group>} names that mention many players at once.
 */
public record MentionSettings(String title, String subtitle, String actionBar,
                              int fadeIn, int stay, int fadeOut,
                              long cooldownMillis, int maxPerMessage,
                              Map<String, Group> groups) {

    /** Skips the cooldown and the per-message limit. */
    public static final String BYPASS = "allium.chat.mention.bypass";
    /** Followed by a group's name: may write {@code @<group>}. */
    public static final String GROUP_PERMISSION = "allium.chat.mention.group.";
    public static final MentionSettings NONE = new MentionSettings("", "", "", 5, 40, 10, 0, 0, Map.of());
    /** The names a mention can match, as in chat: letters, digits and underscores, up to 16. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");

    /**
     * One {@code @<name>} group: it mentions every player in the chat line who has {@code members}
     * (everyone who can be mentioned when it is empty).
     */
    public record Group(String name, String members) {
        public Group {
            members = members == null ? "" : members.trim();
        }

        public String permission() {
            return GROUP_PERMISSION + name.toLowerCase(Locale.ROOT);
        }
    }

    public MentionSettings {
        title = title == null ? "" : title;
        subtitle = subtitle == null ? "" : subtitle;
        actionBar = actionBar == null ? "" : actionBar;
        groups = groups == null ? Map.of() : Map.copyOf(groups);
    }

    public boolean titled() {
        return !title.isBlank() || !subtitle.isBlank();
    }

    /** The group written as {@code @<name>}, in any case. */
    public Group group(String name) {
        return groups.get(name.toLowerCase(Locale.ROOT));
    }

    public static MentionSettings read(ConfigurationSection root) {
        return read(root, message -> {});
    }

    public static MentionSettings read(ConfigurationSection root, Consumer<String> warn) {
        ConfigurationSection section = root.getConfigurationSection("chat.mentions");
        if (section == null) return NONE;
        ConfigurationSection alert = section.getConfigurationSection("alert");
        return new MentionSettings(
                alert == null ? "" : alert.getString("title", ""),
                alert == null ? "" : alert.getString("subtitle", ""),
                alert == null ? "" : alert.getString("action-bar", ""),
                ticks(alert, "fade-in", 5), ticks(alert, "stay", 40), ticks(alert, "fade-out", 10),
                Math.round(bounded(section.getDouble("cooldown-seconds", 0), 0, 3600) * 1000),
                (int) bounded(section.getInt("max-per-message", 0), 0, 100),
                groups(section.getConfigurationSection("groups"), warn));
    }

    private static Map<String, Group> groups(ConfigurationSection section, Consumer<String> warn) {
        if (section == null) return Map.of();
        Map<String, Group> groups = new LinkedHashMap<>();
        for (String name : section.getKeys(false)) {
            if (!NAME.matcher(name).matches()) {
                warn.accept("chat.mentions.groups." + name + " is skipped: a group name is up to 16 letters, digits or underscores.");
                continue;
            }
            String key = name.toLowerCase(Locale.ROOT);
            if (groups.containsKey(key)) {
                warn.accept("chat.mentions.groups." + name + " is skipped: " + groups.get(key).name() + " already uses that name.");
                continue;
            }
            ConfigurationSection group = section.getConfigurationSection(name);
            groups.put(key, new Group(name, group == null ? section.getString(name, "") : group.getString("members", "")));
        }
        return groups;
    }

    private static int ticks(ConfigurationSection alert, String key, int fallback) {
        return alert == null ? fallback : (int) bounded(alert.getInt(key, fallback), 0, 200);
    }

    private static double bounded(double value, double min, double max) {
        return Double.isFinite(value) ? Math.max(min, Math.min(max, value)) : min;
    }
}
