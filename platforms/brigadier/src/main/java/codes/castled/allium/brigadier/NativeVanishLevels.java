package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativeYaml;
import codes.castled.allium.portable.VanishLevels;

import java.util.UUID;

/**
 * PremiumVanish-style vanish levels for the native loaders: the settings from
 * {@code moderation.vanish.layered-permissions}, a player's use/see levels from LuckPerms, and
 * whether one source may see a vanished target. These checks sit wherever vanish decides:
 * command lists, suggestions and name resolution, and (via {@code onVanishChanged} plus the
 * loaders' tracking mixins) entity spawning and the tab list on modern Fabric and NeoForge.
 */
public final class NativeVanishLevels {
    private NativeVanishLevels() {}

    static <S, P> VanishLevels.Settings settings(NativePlatform<S, P> platform, S source) {
        NativeYaml yaml = platform.config(source).raw();
        if (yaml == null) return VanishLevels.Settings.OFF;
        String base = "moderation.vanish.layered-permissions.";
        return new VanishLevels.Settings(
                yaml.getBoolean(base + "layered-see-and-use-permissions", false),
                yaml.getBoolean(base + "enable-see-permission", true),
                yaml.getInt(base + "max-level", VanishLevels.DEFAULT_MAX_LEVEL),
                yaml.getBoolean(base + "strict-setlevel-permission-checking", false));
    }

    static <S, P> int useLevel(NativePlatform<S, P> platform, S source, P player) {
        UUID id = platform.id(player);
        boolean gamemaster = platform.isGamemasterPlayer(player);
        return VanishLevels.useLevel(node -> NativePermissions.has(id, node, gamemaster), settings(platform, source));
    }

    static <S, P> int seeLevel(NativePlatform<S, P> platform, S source, P player) {
        UUID id = platform.id(player);
        boolean gamemaster = platform.isGamemasterPlayer(player);
        return VanishLevels.seeLevel(node -> NativePermissions.has(id, node, gamemaster), settings(platform, source));
    }

    /** Whether the player behind {@code source} (console: yes) may see {@code target} while vanished. */
    public static <S, P> boolean canSeeVanished(NativePlatform<S, P> platform, NativeModeration.SessionState modState,
                                        S source, P target) {
        UUID targetId = platform.id(target);
        if (!modState.isVanished(targetId)) return true;
        P viewer = platform.playerOrNull(source);
        if (viewer == null) return true;
        UUID viewerId = platform.id(viewer);
        if (viewerId.equals(targetId)) return true;
        return VanishLevels.canSee(seeLevel(platform, source, viewer), modState.vanishLevel(targetId),
                NativePermissions.has(viewerId, VanishLevels.SEE, platform.isGamemasterPlayer(viewer)),
                settings(platform, source));
    }

    /** Whether the actor may set {@code level} (PremiumVanish's pv.setlevel rules). */
    static <S, P> boolean maySetLevel(NativePlatform<S, P> platform, S source, int level) {
        P actor = platform.playerOrNull(source);
        if (actor == null) return true;
        UUID id = platform.id(actor);
        boolean gamemaster = platform.isGamemasterPlayer(actor);
        return VanishLevels.maySetLevel(node -> NativePermissions.has(id, node, gamemaster), level, settings(platform, source));
    }
}
