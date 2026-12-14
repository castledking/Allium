package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeSettings;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * The confirmation {@code /clearinventory} asks for, as on Paper: the same clear run again within 30
 * seconds goes ahead. Players turn it off with {@code /clearinventoryconfirmtoggle}.
 */
final class NativeClearConfirmation {
    static final long MILLIS = 30_000;
    /** Replaced in tests. */
    static LongSupplier clock = System::currentTimeMillis;

    private static final Object CONSOLE = new Object();
    private static final Map<Object, Pending> PENDING = new ConcurrentHashMap<Object, Pending>();

    private static final class Pending {
        final String command;
        final long expires;

        Pending(String command, long expires) {
            this.command = command;
            this.expires = expires;
        }
    }

    private NativeClearConfirmation() {}

    /** True when the clear may go ahead; otherwise asks for the repeat and returns false. */
    static <S, P> boolean confirmed(NativePlatform<S, P> platform, S source, String command) {
        P player = platform.playerOrNull(source);
        Object key = player == null ? CONSOLE : platform.id(player);
        if (player != null && !new NativeSettings(platform.dataDirectory(source))
                .get(platform.id(player), NativeSettings.Toggle.CLEAR_CONFIRM)) return true;
        long now = clock.getAsLong();
        PENDING.values().removeIf(entry -> entry.expires <= now);
        Pending last = PENDING.remove(key);
        if (last != null && last.command.equals(command)) return true;
        PENDING.put(key, new Pending(command, now + MILLIS));
        NativeMessages.say(platform, source, "utility.clear-confirm",
                "{prefix} &eRun the same clear command again within 30 seconds to confirm.");
        return false;
    }

    /** Forgets a player's pending clear, as when they change the setting. */
    static void forget(UUID player) {
        PENDING.remove(player);
    }

    /** For tests. */
    static void reset() {
        PENDING.clear();
        clock = System::currentTimeMillis;
    }
}
