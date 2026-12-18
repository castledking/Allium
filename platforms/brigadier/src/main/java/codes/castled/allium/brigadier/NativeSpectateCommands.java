package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.SpectateCommands;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.List;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /spectate <player>} on native Fabric and NeoForge, as on Paper: the {@code spectate-commands}
 * from config.yml run as the server (or, with a {@code player:} prefix, as the staff member) with
 * {@code {player}} the spectator and {@code {target}} the player watched.
 */
public final class NativeSpectateCommands {
    private NativeSpectateCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       NativeModeration.SessionState modState, SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> spectate = LiteralArgumentBuilder.<S>literal("allium:spectate")
                .requires(platform.operatorPermission("allium.spectate"))
                .executes(ctx -> usage(platform, ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> spectate(platform, modState, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"))));
        NativeCommandTree.register(dispatcher, spectate, "spectate");
    }

    static <S, P> int spectate(NativePlatform<S, P> platform, NativeModeration.SessionState modState,
                               S source, String query) {
        P staff = NativeCommands.requirePlayer(platform, source);
        if (staff == null) return 0;
        P target = NativeCommands.resolvePlayer(platform, source, query);
        if (target == null) return 0;
        if (modState.isVanished(platform.id(target)) && !platform.isGamemaster(source)
                && !platform.id(target).equals(platform.id(staff))) {
            say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
            return 0;
        }
        if (platform.id(target).equals(platform.id(staff))) {
            say(platform, source, "chat.spectate-self", "{prefix} &cYou cannot spectate yourself.");
            return 0;
        }
        String actor = platform.name(staff);
        String watched = platform.name(target);
        if (!actor.matches("[A-Za-z0-9_.-]{1,32}") || !watched.matches("[A-Za-z0-9_.-]{1,32}")) {
            say(platform, source, "chat.spectate-none", "{prefix} &cNone of the configured spectate commands ran.");
            return 0;
        }
        List<String> configured = platform.config(source).raw().getStringList("spectate-commands");
        boolean ran = false;
        for (SpectateCommands.Invocation invocation : SpectateCommands.expand(configured, actor, watched)) {
            try {
                if (invocation.asPlayer) {
                    if (!platform.runAs(staff, invocation.command)) {
                        say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
                        return 0;
                    }
                    ran = true;
                } else {
                    Integer result = platform.runAsServer(source, invocation.command);
                    if (result == null) {
                        say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
                        return 0;
                    }
                    ran = true;
                }
            } catch (RuntimeException refused) {
                // The game refused one configured line; the rest still run, as on Paper.
            }
        }
        if (!ran) {
            say(platform, source, "chat.spectate-none", "{prefix} &cNone of the configured spectate commands ran.");
            return 0;
        }
        System.out.println("[Allium] Spectate audit actor=" + platform.id(staff) + " target=" + platform.id(target));
        say(platform, source, "chat.spectate-started", "{prefix} &aNow spectating &f{player}&a.", "{player}", watched);
        return 1;
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: {usage}", "{usage}", "/spectate <player>");
        return 0;
    }
}
