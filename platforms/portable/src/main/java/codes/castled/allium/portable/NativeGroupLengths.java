package codes.castled.allium.portable;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code moderation.group-lengths} on Fabric and NeoForge: how long staff in a LuckPerms group may
 * ban or mute for. A player is in a group when LuckPerms sets {@code group.<name>} true for them.
 * A ban or mute given with no time, or with a longer one, lasts the group's length; with several
 * groups the longest applies. Durations are in milliseconds and 0 means permanent, as in
 * {@link NativeModeration}.
 */
public final class NativeGroupLengths {

    /** What a length limits. */
    public enum Action {
        BAN, MUTE;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Lifts the limit: {@code allium.ban.unlimited} or {@code allium.mute.unlimited}. */
        public String unlimitedPermission() {
            return "allium." + key() + ".unlimited";
        }
    }

    /** Whether a staff member is in a group. */
    public interface Membership {
        boolean in(String group);
    }

    /** The length to use (0 = permanent); {@code group} names the group whose length replaced the one asked for, else null. */
    public static final class Decision {
        public final long millis;
        public final String group;

        Decision(long millis, String group) {
            this.millis = millis;
            this.group = group;
        }

        public boolean limited() {
            return group != null;
        }
    }

    public static final NativeGroupLengths NONE = new NativeGroupLengths(Collections.<String, Map<Action, Long>>emptyMap());

    private final Map<String, Map<Action, Long>> groups;

    private NativeGroupLengths(Map<String, Map<Action, Long>> groups) {
        this.groups = groups;
    }

    /** Reads {@code moderation.group-lengths}; a bad value is reported to {@code warnings} and left out. */
    public static NativeGroupLengths read(NativeYaml config, List<String> warnings) {
        NativeYaml.Section moderation = config == null ? null : config.root().section("moderation");
        NativeYaml.Section root = moderation == null ? null : moderation.section("group-lengths");
        if (root == null) return NONE;
        Map<String, Map<Action, Long>> groups = new LinkedHashMap<String, Map<Action, Long>>();
        for (String group : root.keys()) {
            NativeYaml.Section lengths = root.section(group);
            if (lengths == null) {
                if (warnings != null) warnings.add("moderation.group-lengths." + group + " must be a section with ban and/or mute");
                continue;
            }
            Map<Action, Long> limits = new EnumMap<Action, Long>(Action.class);
            for (String key : lengths.keys()) {
                String path = "moderation.group-lengths." + group + "." + key;
                Action action = "ban".equalsIgnoreCase(key) ? Action.BAN : "mute".equalsIgnoreCase(key) ? Action.MUTE : null;
                if (action == null) {
                    if (warnings != null) warnings.add(path + " is not used; a group sets ban and mute");
                    continue;
                }
                String raw = lengths.getString(key, "").trim();
                if (raw.isEmpty()) continue;
                long millis = NativeModeration.parseDurationMillis(raw);
                if (millis <= 0L) {
                    if (warnings != null) warnings.add(path + " must be a time such as 1d or 12h, not '" + raw + "'");
                    continue;
                }
                limits.put(action, millis);
            }
            if (!limits.isEmpty()) groups.put(group.toLowerCase(Locale.ROOT), limits);
        }
        return groups.isEmpty() ? NONE : new NativeGroupLengths(groups);
    }

    /** The length for someone in the groups {@code membership} accepts, asking for {@code requested} (0 = permanent). */
    public Decision apply(Membership membership, Action action, long requested) {
        String longestGroup = null;
        long longest = 0L;
        for (Map.Entry<String, Map<Action, Long>> entry : groups.entrySet()) {
            Long limit = entry.getValue().get(action);
            if (limit == null || limit <= longest || !membership.in(entry.getKey())) continue;
            longest = limit;
            longestGroup = entry.getKey();
        }
        if (longestGroup == null) return new Decision(requested, null);
        if (requested > 0L && requested <= longest) return new Decision(requested, null);
        return new Decision(longest, longestGroup);
    }

    public boolean isEmpty() {
        return groups.isEmpty();
    }
}
