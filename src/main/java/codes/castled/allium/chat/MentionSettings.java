package codes.castled.allium.chat;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * {@code chat.mentions} beyond the highlight and sound: what the mentioned player is shown, how
 * long a player waits before their mentions alert anyone again, how many players one message
 * can alert, the {@code @<group>} names that mention many players at once, the console commands a
 * mention runs, and what changes while the mentioned player is AFK.
 */
public record MentionSettings(String title, String subtitle, String actionBar,
                              int fadeIn, int stay, int fadeOut,
                              long cooldownMillis, int maxPerMessage,
                              Map<String, Group> groups, List<String> commands, Afk afk) {

    /** Skips the cooldown and the per-message limit. */
    public static final String BYPASS = "allium.chat.mention.bypass";
    /** Followed by a group's name: may write {@code @<group>}. */
    public static final String GROUP_PERMISSION = "allium.chat.mention.group.";
    public static final MentionSettings NONE = new MentionSettings("", "", "", 5, 40, 10, 0, 0, Map.of(), List.of(), Afk.NONE);
    /** The most commands one mention runs, so a long list cannot stall the server. */
    static final int MAX_COMMANDS = 20;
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

    /**
     * {@code chat.mentions.afk}: used while the mentioned player is AFK. A blank value, or no
     * commands, keeps the one from {@code chat.mentions}.
     */
    public record Afk(String sound, String title, String subtitle, String actionBar, List<String> commands) {
        public static final Afk NONE = new Afk("", "", "", "", List.of());

        public Afk {
            sound = sound == null ? "" : sound.trim();
            title = title == null ? "" : title;
            subtitle = subtitle == null ? "" : subtitle;
            actionBar = actionBar == null ? "" : actionBar;
            commands = commands == null ? List.of() : List.copyOf(commands);
        }
    }

    public MentionSettings {
        title = title == null ? "" : title;
        subtitle = subtitle == null ? "" : subtitle;
        actionBar = actionBar == null ? "" : actionBar;
        groups = groups == null ? Map.of() : Map.copyOf(groups);
        commands = commands == null ? List.of() : List.copyOf(commands);
        afk = afk == null ? Afk.NONE : afk;
    }

    /** Whether being AFK changes anything, so the AFK state is only looked up when it matters. */
    public boolean changesWhileAfk() {
        return !afk.equals(Afk.NONE);
    }

    /** These settings with {@code chat.mentions.afk} applied, for a mentioned player who is AFK. */
    public MentionSettings whileAfk() {
        return new MentionSettings(or(afk.title(), title), or(afk.subtitle(), subtitle), or(afk.actionBar(), actionBar),
                fadeIn, stay, fadeOut, cooldownMillis, maxPerMessage, groups,
                afk.commands().isEmpty() ? commands : afk.commands(), Afk.NONE);
    }

    private static String or(String preferred, String fallback) {
        return preferred.isBlank() ? fallback : preferred;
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
                groups(section.getConfigurationSection("groups"), warn),
                commands(section, "chat.mentions.commands", warn),
                afk(section.getConfigurationSection("afk"), warn));
    }

    private static Afk afk(ConfigurationSection section, Consumer<String> warn) {
        if (section == null) return Afk.NONE;
        return new Afk(section.getString("sound", ""), section.getString("title", ""), section.getString("subtitle", ""),
                section.getString("action-bar", ""), commands(section, "chat.mentions.afk.commands", warn));
    }

    /** The commands under {@code commands}, without a leading slash or blank lines, at most {@link #MAX_COMMANDS}. */
    private static List<String> commands(ConfigurationSection section, String path, Consumer<String> warn) {
        List<String> commands = new ArrayList<>();
        for (String line : section.getStringList("commands")) {
            String command = line == null ? "" : line.trim();
            while (command.startsWith("/")) command = command.substring(1).trim();
            if (command.isEmpty()) continue;
            if (commands.size() == MAX_COMMANDS) {
                warn.accept(path + " runs only its first " + MAX_COMMANDS + " commands.");
                break;
            }
            commands.add(command);
        }
        return commands;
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
