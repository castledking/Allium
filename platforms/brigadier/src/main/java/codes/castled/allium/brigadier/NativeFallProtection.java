package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeSettings;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Slow falling for a player whose flight was taken away in mid-air, as on Paper: a short effect
 * without particles, renewed while they fall and left to run out once they land. Players turn it off
 * with {@code /toggleslowfall}. Server thread only.
 */
public final class NativeFallProtection {
    /** How long each renewal lasts, and how often a falling player is checked. */
    static final int SECONDS = 2, CHECK_TICKS = 10;

    private static final Set<UUID> FALLING = ConcurrentHashMap.newKeySet();
    private static int ticks;

    private NativeFallProtection() {}

    /** After flight was turned off: protects the player if they are falling and want it. */
    public static <S, P> void flightRemoved(NativePlatform<S, P> platform, S source, P player) {
        if (!wanted(platform, source, player) || !platform.airborne(player)) return;
        if (platform.giveSlowFall(player, SECONDS)) FALLING.add(platform.id(player));
    }

    /** Renews the effect for players still falling; stops for those who landed, left or opted out. */
    public static <S, P> void tick(NativePlatform<S, P> platform, S console) {
        if (FALLING.isEmpty() || ++ticks % CHECK_TICKS != 0) return;
        Map<UUID, P> online = new HashMap<UUID, P>();
        for (P player : platform.onlinePlayers(console)) online.put(platform.id(player), player);
        for (Iterator<UUID> it = FALLING.iterator(); it.hasNext(); ) {
            P player = online.get(it.next());
            if (player == null || !platform.airborne(player) || !wanted(platform, console, player)
                    || !platform.giveSlowFall(player, SECONDS)) {
                it.remove();
            }
        }
    }

    /** Stops renewing for one player, as when they turn protection off. */
    static <P> void stop(UUID player) {
        FALLING.remove(player);
    }

    /** Forgets every falling player; for tests. */
    static void reset() {
        FALLING.clear();
        ticks = 0;
    }

    static boolean protecting(UUID player) {
        return FALLING.contains(player);
    }

    private static <S, P> boolean wanted(NativePlatform<S, P> platform, S source, P player) {
        String mode = platform.gameMode(player);
        if ("creative".equals(mode) || "spectator".equals(mode)) return false;
        return new NativeSettings(platform.dataDirectory(source)).get(platform.id(player), NativeSettings.Toggle.SLOW_FALL);
    }
}
