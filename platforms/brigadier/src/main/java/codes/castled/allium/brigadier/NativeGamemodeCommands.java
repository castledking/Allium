package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeModeration;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.Locale;
import java.util.function.Predicate;

import static codes.castled.allium.brigadier.NativeMessages.say;

/** Online gamemode changes for /gm, /allium:gamemode and the single-mode shortcuts. */
final class NativeGamemodeCommands<S, P> {
    private static final String[] MODES = {"survival", "creative", "adventure", "spectator"};
    private final NativePlatform<S, P> platform;
    private final NativeModeration.SessionState moderation;
    private final SuggestionProvider<S> onlinePlayers;
    private final Predicate<S> allowed;

    NativeGamemodeCommands(NativePlatform<S, P> platform, NativeModeration.SessionState moderation,
                           SuggestionProvider<S> onlinePlayers) {
        this.platform = platform;
        this.moderation = moderation;
        this.onlinePlayers = onlinePlayers;
        this.allowed = platform.gamemasterRequirement();
    }

    void register(CommandDispatcher<S> dispatcher) {
        RequiredArgumentBuilder<S, String> mode = RequiredArgumentBuilder.<S, String>argument("mode", StringArgumentType.word())
                .suggests((ctx, builder) -> {
                    if (allowed.test(ctx.getSource())) {
                        String prefix = builder.getRemaining().toLowerCase(Locale.ROOT);
                        for (String name : MODES) if (name.startsWith(prefix)) builder.suggest(name);
                    }
                    return builder.buildFuture();
                });
        // The game keeps its own /gamemode, including its selectors and vanilla permissions.
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:gamemode")
                .requires(allowed).then(withTarget(mode, null)), "gm");
        shortcut(dispatcher, "gmc", "creative");
        shortcut(dispatcher, "gms", "survival");
        shortcut(dispatcher, "gma", "adventure");
        shortcut(dispatcher, "gmsp", "spectator");
    }

    private void shortcut(CommandDispatcher<S> dispatcher, String command, String mode) {
        NativeCommandTree.register(dispatcher, withTarget(LiteralArgumentBuilder.<S>literal("allium:" + command)
                .requires(allowed), mode), command, mode + "mode");
    }

    private <A extends ArgumentBuilder<S, A>> A withTarget(A branch, String fixedMode) {
        return branch.executes(ctx -> change(ctx, fixedMode, null, false))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(allowed)
                        .suggests((ctx, builder) -> allowed.test(ctx.getSource()) && mode(ctx, fixedMode) != null
                                ? onlinePlayers.getSuggestions(ctx, builder) : builder.buildFuture())
                        .executes(ctx -> change(ctx, fixedMode, StringArgumentType.getString(ctx, "player"), false))
                        .then(NativeMessages.silentFlag(platform,
                                ctx -> change(ctx, fixedMode, StringArgumentType.getString(ctx, "player"), true))));
    }

    private static String mode(CommandContext<?> ctx, String fixedMode) {
        if (fixedMode != null) return fixedMode;
        switch (StringArgumentType.getString(ctx, "mode").toLowerCase(Locale.ROOT)) {
            case "survival": case "s": case "0": return "survival";
            case "creative": case "c": case "1": return "creative";
            case "adventure": case "a": case "2": return "adventure";
            case "spectator": case "sp": case "3": return "spectator";
            default: return null;
        }
    }

    private int change(CommandContext<S> ctx, String fixedMode, String query, boolean silent) {
        S source = ctx.getSource();
        String mode = mode(ctx, fixedMode);
        if (mode == null) {
            say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}",
                    "/" + NativeUsageCards.typedLabel(ctx.getInput()) + " <" + String.join("|", MODES) + "> [player] [-s]");
            return 0;
        }
        P sender = platform.playerOrNull(source);
        P target = query == null ? NativeCommands.requirePlayer(platform, source)
                : NativeCommands.findPlayerSilently(platform, source, query);
        if (query != null && (target == null || !NativeVanishLevels.canSeeVanished(platform, moderation, source, target))) {
            say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
            return 0;
        }
        if (target == null) return 0;
        String label = NativeNames.title(mode);
        if (!platform.setGameMode(target, mode)) {
            say(platform, source, "player.gamemode-failed", "{prefix} &cCould not change the gamemode to &f{mode}&c.",
                    "{mode}", label);
            return 0;
        }
        boolean self = sender != null && platform.id(sender).equals(platform.id(target));
        if (!self) {
            say(platform, source, "player.gamemode-other", "{prefix} &aSet &f{player}&a's gamemode to &f{mode}&a.",
                    "{player}", platform.name(target), "{mode}", label);
        }
        NativeMessages.notifyTarget(platform, source, target, self, silent, "player.gamemode-self",
                "{prefix} &aGamemode set to &f{mode}&a.",
                "{prefix} &aGamemode set to &f{mode} &aby &f{staff}&a.", "{mode}", label);
        return 1;
    }
}
