package codes.castled.allium.brigadier;

import codes.castled.allium.afk.AfkPresence;
import codes.castled.allium.afk.AfkTiers;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativePlayerInfo;

import java.util.ArrayList;
import java.util.UUID;

/** Tracks native player activity and applies Allium's AFK timers. */
public final class NativeAfk {
    private NativeAfk() {}

    public static <S, P> void tick(NativePlatform<S, P> platform, S console, NativePlayerInfo.SessionState sessions,
                                   NativeModeration.SessionState moderation) {
        long now = sessions.now();
        if (!sessions.dueForAfkPoll(now)) return;
        NativeConfig config = platform.config(console);
        boolean timersEnabled = config.isModuleEnabled("info");
        boolean kick = config.raw().getBoolean("info.afk.kick-on-afk", false);
        for (P player : new ArrayList<>(platform.onlinePlayers(console))) {
            long stamp = platform.lastActionStamp(player);
            UUID id = platform.id(player);
            AfkPresence presence = sessions.afkPresence(id);
            boolean moved = sessions.observeAfkMovement(id, platform.positionOf(player));
            boolean returned = stamp != Long.MIN_VALUE && presence.observeAction(now, stamp);
            if (moved) returned = presence.active(now) || returned;
            if (returned) {
                announce(platform, console, player, false, "", moderation);
                continue;
            }
            boolean away = presence.isAfk();
            if (!timersEnabled || (away && !kick)) continue;
            AfkTiers.Timers timers = config.afkTiers().forPlayer(
                    permission -> NativePermissions.has(id, permission, platform.isGamemasterPlayer(player)),
                    () -> new NativeConditionContext<>(platform, player, id, sessions, moderation));
            if (!away && timers.autoDue(presence.idleFor(now))
                    && NativePermissions.has(id, "allium.afk.auto", true) && presence.enter(now, "")) {
                announce(platform, console, player, true, "", moderation);
            } else if (away && timers.kickDue(presence.awayFor(now))
                    && !NativePermissions.has(id, "allium.afk.kick.exempt", false)) {
                platform.kick(player, config.format("info.afk.kick", "&cYou were kicked for being AFK."));
            }
        }
    }

    static <S, P> void active(NativePlatform<S, P> platform, S source, P player,
                              NativePlayerInfo.SessionState sessions, NativeModeration.SessionState moderation) {
        UUID id = platform.id(player);
        AfkPresence presence = sessions.afkPresence(id);
        presence.seedAction(platform.lastActionStamp(player));
        sessions.seedAfkPosition(id, platform.positionOf(player));
        if (presence.active(sessions.now())) announce(platform, source, player, false, "", moderation);
    }

    static <S, P> void announce(NativePlatform<S, P> platform, S source, P subject, boolean away, String reason,
                                NativeModeration.SessionState moderation) {
        String name = platform.name(subject);
        if (away && !reason.isEmpty()) {
            NativeMessages.tell(platform, source, subject, "info.afk.self-enter-reason",
                    "{prefix} &7You are now AFK: &f{message}", "{message}", reason);
        } else {
            NativeMessages.tell(platform, source, subject, away ? "info.afk.self-enter" : "info.afk.self-leave",
                    away ? "{prefix} &7You are now AFK." : "{prefix} &7You are no longer AFK.");
        }
        if (!platform.config(source).raw().getBoolean("info.afk.broadcast", true)) return;
        String announcement = away && !reason.isEmpty()
                ? NativeMessages.text(platform, source, "player.afk-reason", "{prefix} &f{player} &7is now AFK: &f{reason}",
                        "{player}", name, "{reason}", reason)
                : NativeMessages.text(platform, source, "player.afk-toggle", "{prefix} &f{player} &7is {state} AFK.",
                        "{player}", name, "{state}", away ? "now" : "no longer");
        UUID id = platform.id(subject);
        boolean vanished = moderation != null && moderation.isVanished(id);
        for (P viewer : platform.onlinePlayers(source)) {
            UUID viewerId = platform.id(viewer);
            if (id.equals(viewerId)) continue;
            if (!vanished || NativePermissions.has(viewerId, "allium.vanish.see", platform.isGamemasterPlayer(viewer))) {
                platform.send(viewer, announcement);
            }
        }
        S console = platform.consoleSource(source);
        if (console != null) platform.reply(console, announcement);
    }
}
