package codes.castled.allium.portable;

import java.util.function.Predicate;

/**
 * PremiumVanish-style layered vanish levels, shared by every platform.
 *
 * <p>Each player has a <em>use level</em> (how strongly they vanish) and a <em>see level</em>
 * (how strong a vanish they can see through), derived from permissions: the plain permission
 * ({@code allium.vanish} / {@code allium.vanish.see}) is level 1, and {@code ...level<n>} raises
 * it to the highest n held, up to the configured maximum. A viewer sees a vanished player when
 * their see level is at least the vanished player's use level. Layering is off by default, as in
 * PremiumVanish; without it, {@code allium.vanish.see} alone decides.
 */
public final class VanishLevels {

    public static final String USE = "allium.vanish";
    public static final String SEE = "allium.vanish.see";
    public static final String SETLEVEL = "allium.vanish.setlevel";
    public static final int DEFAULT_MAX_LEVEL = 100;

    /** The {@code moderation.vanish.layered-permissions} settings. */
    public static final class Settings {
        public static final Settings OFF = new Settings(false, true, DEFAULT_MAX_LEVEL, false);

        public final boolean layered;
        public final boolean enableSeePermission;
        public final int maxLevel;
        public final boolean strictSetLevel;

        public Settings(boolean layered, boolean enableSeePermission, int maxLevel, boolean strictSetLevel) {
            this.layered = layered;
            this.enableSeePermission = enableSeePermission;
            this.maxLevel = Math.max(1, Math.min(1000, maxLevel));
            this.strictSetLevel = strictSetLevel;
        }
    }

    private VanishLevels() {}

    public static String useLevelPermission(int level) {
        return USE + ".level" + level;
    }

    public static String seeLevelPermission(int level) {
        return SEE + ".level" + level;
    }

    /** PremiumVanish accepts both {@code pv.setlevel.level<n>} and {@code pv.setlevel.<n>}; so does Allium. */
    public static boolean maySetLevel(Predicate<String> has, int level, Settings settings) {
        if (!has.test(SETLEVEL)) return false;
        if (!settings.strictSetLevel) return true;
        return has.test(SETLEVEL + ".level" + level) || has.test(SETLEVEL + "." + level);
    }

    /**
     * The layered level for one kind ({@code "use"} or {@code "see"}): the plain permission is
     * level 1, the highest held {@code level<n>} permission wins, capped at the configured maximum.
     * A see level is 0 while the see permission itself is disabled in the settings.
     */
    public static int level(Predicate<String> has, String kind, Settings settings) {
        boolean see = "see".equals(kind);
        if (see && !settings.enableSeePermission) return 0;
        String base = see ? SEE : USE;
        int level = has.test(base) ? 1 : 0;
        for (int i = 2; i <= settings.maxLevel; i++) {
            if (has.test(base + ".level" + i)) level = i;
        }
        if (level == 0 && has.test(base + ".level1")) level = 1;
        return level;
    }

    public static int useLevel(Predicate<String> has, Settings settings) {
        return level(has, "use", settings);
    }

    public static int seeLevel(Predicate<String> has, Settings settings) {
        return level(has, "see", settings);
    }

    /**
     * Whether a viewer may see a vanished target. The caller handles viewer == target (always
     * visible) and non-vanished targets (visible subject to other hiding).
     */
    public static boolean canSee(int viewerSeeLevel, int targetUseLevel, boolean flatSee, Settings settings) {
        if (settings.layered) {
            return viewerSeeLevel > 0 && viewerSeeLevel >= Math.max(1, targetUseLevel);
        }
        return settings.enableSeePermission && flatSee;
    }

    /** Parses {@code moderation.vanish.layered-permissions} out of a dotted-key config read. */
    public static Settings read(java.util.function.Function<String, String> get) {
        boolean layered = truthy(get.apply("moderation.vanish.layered-permissions.layered-see-and-use-permissions"));
        boolean see = !falsy(get.apply("moderation.vanish.layered-permissions.enable-see-permission"));
        boolean strict = truthy(get.apply("moderation.vanish.layered-permissions.strict-setlevel-permission-checking"));
        int max = DEFAULT_MAX_LEVEL;
        String rawMax = get.apply("moderation.vanish.layered-permissions.max-level");
        if (rawMax != null) {
            try {
                max = Integer.parseInt(rawMax.trim());
            } catch (NumberFormatException ignored) {
                max = DEFAULT_MAX_LEVEL;
            }
        }
        return new Settings(layered, see, max, strict);
    }

    private static boolean truthy(String value) {
        return value != null && value.trim().equalsIgnoreCase("true");
    }

    private static boolean falsy(String value) {
        return value != null && value.trim().equalsIgnoreCase("false");
    }
}
