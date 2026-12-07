package codes.castled.allium.moderation;

import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * {@code moderation.group-lengths}: how long staff in a group may ban or mute for. A player is in a
 * group when {@code group.<name>} is set true for them, which LuckPerms does for every group a
 * player is in (being op alone puts nobody in a group). A ban or mute given with no time, or with a
 * longer one, lasts the group's length; with several groups the longest applies. The console,
 * staff in none of the listed groups, and {@code allium.ban.unlimited} / {@code allium.mute.unlimited}
 * are not limited.
 */
public final class GroupLengths {

    /** What a length limits. */
    public enum Action {
        BAN, MUTE;

        String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Lifts the limit for one person: {@code allium.ban.unlimited} or {@code allium.mute.unlimited}. */
        public String unlimitedPermission() {
            return "allium." + key() + ".unlimited";
        }
    }

    /**
     * The length to use: {@code millis} is null for permanent. {@code limited} is true when the
     * group's length replaced what was asked for (no time, or a longer one); {@code group} names it.
     */
    public record Decision(@Nullable Long millis, boolean limited, @Nullable String group) {
        static Decision asked(@Nullable Long millis) {
            return new Decision(millis, false, null);
        }
    }

    public static final GroupLengths NONE = new GroupLengths(Map.of());

    private final Map<String, Map<Action, Long>> groups;

    private GroupLengths(Map<String, Map<Action, Long>> groups) {
        this.groups = groups;
    }

    /** Reads {@code moderation.group-lengths} from the {@code moderation} section; a bad value is warned about and left out. */
    public static GroupLengths read(@Nullable ConfigurationSection moderation, Consumer<String> warn) {
        ConfigurationSection root = moderation == null ? null : moderation.getConfigurationSection("group-lengths");
        if (root == null) return NONE;
        Map<String, Map<Action, Long>> groups = new LinkedHashMap<>();
        for (String group : root.getKeys(false)) {
            ConfigurationSection lengths = root.getConfigurationSection(group);
            if (lengths == null) {
                warn.accept("moderation.group-lengths." + group + " must be a section with ban and/or mute");
                continue;
            }
            Map<Action, Long> limits = new EnumMap<>(Action.class);
            for (String key : lengths.getKeys(false)) {
                Action action = switch (key.toLowerCase(Locale.ROOT)) {
                    case "ban" -> Action.BAN;
                    case "mute" -> Action.MUTE;
                    default -> null;
                };
                String path = "moderation.group-lengths." + group + "." + key;
                if (action == null) {
                    warn.accept(path + " is not used; a group sets ban and mute");
                    continue;
                }
                String raw = lengths.getString(key, "");
                if (raw == null || raw.isBlank()) continue;
                OptionalLong millis = DurationParser.parseMillis(raw.trim());
                if (millis.isEmpty() || millis.getAsLong() <= 0) {
                    warn.accept(path + " must be a time such as 1d or 12h, not '" + raw + "'");
                    continue;
                }
                limits.put(action, millis.getAsLong());
            }
            if (!limits.isEmpty()) groups.put(group.toLowerCase(Locale.ROOT), Map.copyOf(limits));
        }
        return groups.isEmpty() ? NONE : new GroupLengths(Map.copyOf(groups));
    }

    /** The length {@code sender} gets for {@code action} when asking for {@code requested} (null = permanent). */
    public Decision apply(CommandSender sender, Action action, @Nullable Long requested) {
        if (groups.isEmpty() || !(sender instanceof Player player) || player.hasPermission(action.unlimitedPermission())) {
            return Decision.asked(requested);
        }
        return apply(group -> {
            String node = "group." + group;
            return player.isPermissionSet(node) && player.hasPermission(node);
        }, action, requested);
    }

    /** As {@link #apply(CommandSender, Action, Long)}, for someone in the groups {@code inGroup} accepts. */
    Decision apply(Predicate<String> inGroup, Action action, @Nullable Long requested) {
        String longestGroup = null;
        long longest = 0;
        for (Map.Entry<String, Map<Action, Long>> entry : groups.entrySet()) {
            Long limit = entry.getValue().get(action);
            if (limit == null || limit <= longest || !inGroup.test(entry.getKey())) continue;
            longest = limit;
            longestGroup = entry.getKey();
        }
        if (longestGroup == null) return Decision.asked(requested);
        if (requested != null && requested <= longest) return Decision.asked(requested);
        return new Decision(longest, true, longestGroup);
    }

    public boolean isEmpty() {
        return groups.isEmpty();
    }
}
