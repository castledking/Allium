package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativePermissions;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.ArrayList;
import java.util.List;

import static codes.castled.allium.brigadier.NativeCommands.resolvePlayer;
import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /sudo <player|*> <command|c:message>} on native Fabric and NeoForge, for operators as on Bukkit
 * (and as in Essentials): the player runs the command as if they had typed it, with their own
 * permission level, or with {@code c:} says the message in chat through Allium's chat channels and
 * mutes. {@code *} sudoes everyone online but the sender. A player holding {@code allium.sudo.exempt}
 * in LuckPerms can be sudoed only from the console.
 */
public final class NativeSudoCommands {
    private NativeSudoCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        // One greedy argument: a Brigadier word cannot hold the * that means everyone.
        LiteralArgumentBuilder<S> sudo = LiteralArgumentBuilder.<S>literal("allium:sudo")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("args", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            if (builder.getRemaining().contains(" ")) return builder.buildFuture();
                            if ("*".startsWith(builder.getRemaining())) builder.suggest("*");
                            return onlinePlayers.getSuggestions(ctx, builder);
                        })
                        .executes(ctx -> {
                            String args = StringArgumentType.getString(ctx, "args").trim();
                            int space = args.indexOf(' ');
                            if (space < 0) {
                                say(platform, ctx.getSource(), "error.invalid-args", "{prefix} &cUsage: &f{usage}",
                                        "{usage}", "/sudo <player> <command|c:message>");
                                return 0;
                            }
                            return sudo(platform, ctx.getSource(), args.substring(0, space), args.substring(space + 1));
                        }));
        NativeCommandTree.register(dispatcher, sudo, "sudo", "esudo");
    }

    static <S, P> int sudo(NativePlatform<S, P> platform, S source, String who, String raw) {
        String line = raw.trim();
        boolean chat = line.regionMatches(true, 0, "c:", 0, 2);
        String text = chat ? line.substring(2).trim() : line.replaceFirst("^/+", "").trim();
        if (text.isEmpty()) {
            say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", "/sudo <player> <command|c:message>");
            return 0;
        }
        P sender = platform.playerOrNull(source);
        List<P> targets = new ArrayList<P>();
        if (who.equals("*") || who.equals("**")) {
            for (P online : platform.onlinePlayers(source)) {
                if (sender == null || !platform.id(online).equals(platform.id(sender))) targets.add(online);
            }
            if (targets.isEmpty()) {
                say(platform, source, "sudo.none", "{prefix} &7No other players are online.");
                return 0;
            }
        } else {
            P target = resolvePlayer(platform, source, who);
            if (target == null) return 0;
            if (sender != null && platform.id(target).equals(platform.id(sender))) {
                say(platform, source, "sudo.self", "{prefix} &cYou can't sudo yourself; run it yourself instead.");
                return 0;
            }
            targets.add(target);
        }
        List<String> sudoed = new ArrayList<String>();
        for (P target : targets) {
            if (sender != null && NativePermissions.has(platform.id(target), "allium.sudo.exempt", false)) {
                say(platform, source, "sudo.exempt", "{prefix} &cYou cannot sudo &f{player}&c.", "{player}", platform.name(target));
                continue;
            }
            boolean done = chat ? platform.chatAs(target, text) : platform.runAs(target, text);
            if (!done) {
                say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
                return 0;
            }
            sudoed.add(platform.name(target));
            System.out.println("[Allium] Sudo audit actor=" + (sender == null ? "CONSOLE" : platform.name(sender))
                    + " target=" + platform.name(target) + (chat ? " chat=" : " command=/") + text);
        }
        if (sudoed.isEmpty()) return 0;
        String names = String.join(", ", sudoed);
        if (chat) {
            say(platform, source, "sudo.chat", "{prefix} &6Forcing &f{player} &6to say: &f{message}", "{player}", names, "{message}", text);
        } else {
            say(platform, source, "sudo.run", "{prefix} &6Forcing &f{player} &6to run: &f/{command}", "{player}", names, "{command}", text);
        }
        return sudoed.size();
    }
}
