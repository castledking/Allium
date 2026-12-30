package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.PlayerNameSearch;
import codes.castled.allium.portable.SilentActions;
import codes.castled.allium.portable.Spawns;
import codes.castled.allium.portable.TeleportRequests;
import codes.castled.allium.portable.Warps;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.CommandNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static codes.castled.allium.brigadier.NativeMessages.notifyTarget;
import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * Shared Brigadier command suite for all native Fabric (1.14–26.3) and NeoForge (1.20.2–26.3) adapters.
 *
 * <p>Every command is registered under {@code allium:<name>} first and exposed as bare aliases only
 * when the root dispatcher does not already own that literal, preserving vanilla commands.
 */
public final class NativeCommands {

    private NativeCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState());
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       TeleportRequests teleports, DirectMessages messages) {
        register(dispatcher, platform, teleports, messages, new NativeEconomy.PendingConfirmations(),
                new NativePlayerInfo.SessionState());
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       TeleportRequests teleports, DirectMessages messages,
                                       NativeEconomy.PendingConfirmations payConfirmations) {
        register(dispatcher, platform, teleports, messages, payConfirmations,
                new NativePlayerInfo.SessionState());
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       TeleportRequests teleports, DirectMessages messages,
                                       NativeEconomy.PendingConfirmations payConfirmations,
                                       NativePlayerInfo.SessionState playerSessions) {
        register(dispatcher, platform, teleports, messages, payConfirmations, playerSessions,
                new NativeTextPages.BroadcastState());
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       TeleportRequests teleports, DirectMessages messages,
                                       NativeEconomy.PendingConfirmations payConfirmations,
                                       NativePlayerInfo.SessionState playerSessions,
                                       NativeTextPages.BroadcastState broadcastState) {
        register(dispatcher, platform, teleports, messages, payConfirmations, playerSessions,
                broadcastState, new NativeModeration.SessionState(), new NativeDiscordRelay());
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       TeleportRequests teleports, DirectMessages messages,
                                       NativeEconomy.PendingConfirmations payConfirmations,
                                       NativePlayerInfo.SessionState playerSessions,
                                       NativeTextPages.BroadcastState broadcastState,
                                       NativeModeration.SessionState modState,
                                       NativeDiscordRelay discord) {
        register(dispatcher, platform, teleports, messages, payConfirmations, playerSessions, broadcastState,
                modState, discord, new NativeRtpRuntime());
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       TeleportRequests teleports, DirectMessages messages,
                                       NativeEconomy.PendingConfirmations payConfirmations,
                                       NativePlayerInfo.SessionState playerSessions,
                                       NativeTextPages.BroadcastState broadcastState,
                                       NativeModeration.SessionState modState,
                                       NativeDiscordRelay discord,
                                       NativeRtpRuntime rtp) {
        register(dispatcher, platform, teleports, messages, payConfirmations, playerSessions, broadcastState,
                modState, discord, rtp, new NativeHide());
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       TeleportRequests teleports, DirectMessages messages,
                                       NativeEconomy.PendingConfirmations payConfirmations,
                                       NativePlayerInfo.SessionState playerSessions,
                                       NativeTextPages.BroadcastState broadcastState,
                                       NativeModeration.SessionState modState,
                                       NativeDiscordRelay discord,
                                       NativeRtpRuntime rtp,
                                       NativeHide hide) {
        NativeCommandTree<S> tree = NativeCommandTree.bind(dispatcher, platform.config(null),
                (context, card) -> NativeUsageCards.show(platform, context, card));
        SuggestionProvider<S> onlinePlayers = onlinePlayers(platform, modState);

        SuggestionProvider<S> warpNames = (ctx, builder) -> {
            Warps warps = new Warps(platform.dataDirectory(ctx.getSource()));
            for (String w : warps.suggestions(builder.getRemaining())) {
                builder.suggest(w);
            }
            return builder.buildFuture();
        };

        SuggestionProvider<S> homeNames = (ctx, builder) -> {
            Homes homes = homesFor(platform, teleports, ctx.getSource());
            if (homes != null) {
                for (String h : homes.suggestions(builder.getRemaining())) {
                    builder.suggest(h);
                }
            }
            return builder.buildFuture();
        };

        SuggestionProvider<S> onOff = (ctx, builder) -> {
            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
            if ("on".startsWith(rem)) builder.suggest("on");
            if ("off".startsWith(rem)) builder.suggest("off");
            return builder.buildFuture();
        };

        registerHomes(dispatcher, platform, teleports, homeNames);
        registerWarps(dispatcher, platform, teleports, warpNames);
        registerSpawn(dispatcher, platform, teleports, onlinePlayers);
        registerTeleports(dispatcher, platform, teleports, modState, onlinePlayers, onOff);
        registerSocial(dispatcher, platform, messages, modState, onlinePlayers, onOff);
        NativeEconomyCommands.register(dispatcher, platform, payConfirmations, onlinePlayers, onOff);
        NativeInfoCommands.register(dispatcher, platform, playerSessions, modState, onlinePlayers);
        NativeTextCommands.register(dispatcher, platform, broadcastState, playerSessions, modState, onlinePlayers);
        NativeModerationCommands.register(dispatcher, platform, modState, discord, onlinePlayers);
        NativeAccessCommands.register(dispatcher, platform);
        NativeDiagnosticsCommands.register(dispatcher, platform, onlinePlayers);
        NativeActionBarCommands.register(dispatcher, platform, modState, onlinePlayers);
        NativeChatCommands.register(dispatcher, platform, playerSessions, modState, discord);
        NativeRtpCommands.register(dispatcher, platform, rtp, teleports, modState, onlinePlayers);
        NativeGameplayCommands.register(dispatcher, platform, teleports, onlinePlayers);
        NativeStatusCommands.register(dispatcher, platform, onlinePlayers);
        NativeTravelCommands.register(dispatcher, platform, teleports, modState, onlinePlayers, warpNames);
        NativePreferenceCommands.register(dispatcher, platform, onOff);
        NativeServerCommands.register(dispatcher, platform, modState);
        NativeStaffToolCommands.register(dispatcher, platform, onlinePlayers);
        NativeFunCommands.register(dispatcher, platform, onlinePlayers);
        NativeItemCommands.register(dispatcher, platform);
        NativePlayerClockCommands.register(dispatcher, platform, onlinePlayers);
        NativeAutoRestart.register(dispatcher, platform, NativeAutoRestart.shared());
        NativeGlowCommands.register(dispatcher, platform, onlinePlayers);
        NativeSudoCommands.register(dispatcher, platform, onlinePlayers);
        NativeSpectateCommands.register(dispatcher, platform, modState, onlinePlayers);
        NativeCompanionCommands.register(dispatcher, platform, onlinePlayers);
        registerUtilities(dispatcher, platform, modState, onlinePlayers);
        NativeHelpCommands.register(dispatcher, platform, tree);
        registerAllium(dispatcher, platform, tree, hide, modState);
    }

    // ==================== /allium ====================

    /** {@code /allium} ({@code /core}): help, version, reload and the hide.yml editor. */
    private static <S, P> void registerAllium(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                              NativeCommandTree<S> tree, NativeHide hide,
                                              NativeModeration.SessionState modState) {
        LiteralArgumentBuilder<S> allium = LiteralArgumentBuilder.<S>literal("allium:allium")
                .then(LiteralArgumentBuilder.<S>literal("help")
                        .executes(ctx -> NativeHelpCommands.alliumPage(platform, tree, ctx.getSource(), 1))
                        .then(RequiredArgumentBuilder.<S, Integer>argument("page", IntegerArgumentType.integer(1))
                                .executes(ctx -> NativeHelpCommands.alliumPage(platform, tree, ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "page")))))
                .then(LiteralArgumentBuilder.<S>literal("version").executes(ctx -> {
                    NativeMessages.line(platform, ctx.getSource(), platform.versionLine(ctx.getSource()));
                    return 1;
                }))
                .then(LiteralArgumentBuilder.<S>literal("reload").requires(platform.gamemasterRequirement()).executes(ctx -> {
                    S source = ctx.getSource();
                    String reply = platform.reloadAll(source);
                    if (platform.updates() != null) platform.updates().configure(platform.config(source));
                    String hideProblem = hide.reload(platform.dataDirectory(source));
                    List<String> restart = tree.policy.reload(platform.config(source));
                    NativeMessages.line(platform, source, reply);
                    if (!restart.isEmpty()) {
                        NativeMessages.say(platform, source, "core.disabled-commands-restart",
                                "{prefix} &ePlease restart to release or reclaim command labels for &f{commands}&e.",
                                "{commands}", String.join(", ", restart));
                    }
                    for (P player : platform.onlinePlayers(source)) platform.refreshCommands(player);
                    if (hideProblem != null) {
                        NativeMessages.say(platform, source, "hide.failed",
                                "{prefix} &cHide configuration was refused. Check console for details.");
                    }
                    return 1;
                }))
                .then(hide.adminCommand(platform, modState))
                .then(LiteralArgumentBuilder.<S>literal("status").requires(platform.operatorPermission(NativeDiagnosticsCommands.STATUS))
                        .executes(ctx -> NativeDiagnosticsCommands.status(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("commands").requires(platform.operatorPermission(NativeDiagnosticsCommands.STATUS))
                        .executes(ctx -> NativeDiagnosticsCommands.commands(dispatcher, platform, ctx.getSource(), 1))
                        .then(RequiredArgumentBuilder.<S, Integer>argument("page", IntegerArgumentType.integer(1))
                                .executes(ctx -> NativeDiagnosticsCommands.commands(dispatcher, platform, ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "page")))))
                .then(LiteralArgumentBuilder.<S>literal("dump").requires(platform.operatorPermission(NativeDiagnosticsCommands.DUMP))
                        .executes(ctx -> NativeDiagnosticsCommands.dump(dispatcher, platform, ctx.getSource())));
        if (platform.updates() != null) platform.updates().register(allium, platform);
        registerAliases(dispatcher, allium, "allium", "core");
    }

    // ==================== Homes ====================

    private static <S, P> void registerHomes(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                             TeleportRequests teleports, SuggestionProvider<S> homeNames) {
        HomeCommands.registerLocalized(dispatcher, source -> homesFor(platform, teleports, source),
                source -> NativeMessages.sayer(platform, source));

        LiteralArgumentBuilder<S> rename = LiteralArgumentBuilder.<S>literal("allium:renamehome")
                .then(RequiredArgumentBuilder.<S, String>argument("oldName", StringArgumentType.word())
                        .suggests(homeNames)
                        .then(RequiredArgumentBuilder.<S, String>argument("newName", StringArgumentType.word())
                                .executes(ctx -> {
                                    S source = ctx.getSource();
                                    Homes homes = homesFor(platform, teleports, source);
                                    if (homes == null) {
                                        say(platform, source, "error.player-only", "{prefix} &cThis command can only be used by players.");
                                        return 0;
                                    }
                                    return homes.rename(
                                            StringArgumentType.getString(ctx, "oldName"),
                                            StringArgumentType.getString(ctx, "newName"),
                                            NativeMessages.sayer(platform, source));
                                })));
        registerAliases(dispatcher, rename, "renamehome");

        NativeCommandTree.Permission<S> bedPermission = NativeCommandTree.permission(platform, BED_PERMISSION, true);
        LiteralArgumentBuilder<S> bed = LiteralArgumentBuilder.<S>literal("allium:bed")
                .requires(bedPermission)
                .executes(ctx -> {
                    S source = ctx.getSource();
                    if (!platform.respawnPointsSupported()) {
                        say(platform, source, "error.unsupported-version",
                                "{prefix} &cThis feature is not supported on this server version.");
                        return 0;
                    }
                    Homes homes = homesFor(platform, teleports, source);
                    if (homes == null) {
                        say(platform, source, "error.player-only", "{prefix} &cThis command can only be used by players.");
                        return 0;
                    }
                    return homes.visitBed(NativeMessages.sayer(platform, source));
                });
        NativeCommandTree.register(dispatcher, bed, "bed");
    }

    /** {@code /bed}, {@code /home bed} and the bed entry of {@code /homes}; everyone by default, as on Paper. */
    static final String BED_PERMISSION = "allium.home.bed";

    private static <S, P> Homes homesFor(NativePlatform<S, P> platform, TeleportRequests teleports, S source) {
        P player = platform.playerOrNull(source);
        if (player == null) return null;
        int limit = platform.isGamemaster(source) ? Homes.MAX_LIMIT : Homes.DEFAULT_LIMIT;
        return new Homes(
                platform.dataDirectory(source).resolve("homes"),
                platform.id(player),
                limit,
                () -> platform.positionOf(player),
                dest -> teleportWithBack(platform, teleports, source, player, dest),
                platform.respawnPointsSupported() && codes.castled.allium.portable.NativePermissions.has(platform.id(player), BED_PERMISSION, true)
                        ? () -> platform.respawnPoint(player) : null
        );
    }

    // ==================== Warps ====================

    private static <S, P> void registerWarps(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                             TeleportRequests teleports, SuggestionProvider<S> warpNames) {
        LiteralArgumentBuilder<S> setWarp = LiteralArgumentBuilder.<S>literal("allium:setwarp")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P player = requirePlayer(platform, source);
                            if (player == null) return 0;
                            Warps warps = new Warps(platform.dataDirectory(source));
                            return warps.set(StringArgumentType.getString(ctx, "name"),
                                    platform.positionOf(player), NativeMessages.sayer(platform, source));
                        }));
        registerAliases(dispatcher, setWarp, "setwarp", "createwarp");

        LiteralArgumentBuilder<S> warp = LiteralArgumentBuilder.<S>literal("allium:warp")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    return new Warps(platform.dataDirectory(source)).list(NativeMessages.sayer(platform, source));
                })
                .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                        .suggests(warpNames)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P player = requirePlayer(platform, source);
                            if (player == null) return 0;
                            Warps warps = new Warps(platform.dataDirectory(source));
                            return warps.visit(StringArgumentType.getString(ctx, "name"),
                                    dest -> teleportWithBack(platform, teleports, source, player, dest),
                                    NativeMessages.sayer(platform, source));
                        }));
        registerAliases(dispatcher, warp, "warp");

        LiteralArgumentBuilder<S> delWarp = LiteralArgumentBuilder.<S>literal("allium:delwarp")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                        .suggests(warpNames)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            Warps warps = new Warps(platform.dataDirectory(source));
                            return warps.delete(StringArgumentType.getString(ctx, "name"),
                                    NativeMessages.sayer(platform, source));
                        }));
        registerAliases(dispatcher, delWarp, "delwarp", "remwarp", "rmwarp");

        LiteralArgumentBuilder<S> warpsList = LiteralArgumentBuilder.<S>literal("allium:warps")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    return new Warps(platform.dataDirectory(source)).list(NativeMessages.sayer(platform, source));
                });
        registerAliases(dispatcher, warpsList, "warps");
    }

    // ==================== Spawn ====================

    private static <S, P> void registerSpawn(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                             TeleportRequests teleports, SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> setSpawn = LiteralArgumentBuilder.<S>literal("allium:setspawn")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    return new Spawns(platform.dataDirectory(source))
                            .set(platform.positionOf(player), NativeMessages.sayer(platform, source));
                });
        registerAliases(dispatcher, setSpawn, "setspawn");

        LiteralArgumentBuilder<S> spawn = LiteralArgumentBuilder.<S>literal("allium:spawn")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    return new Spawns(platform.dataDirectory(source)).visit(
                            () -> platform.defaultSpawn(source),
                            dest -> teleportWithBack(platform, teleports, source, player, dest),
                            NativeMessages.sayer(platform, source));
                })
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(platform.gamemasterRequirement())
                        .suggests(onlinePlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P target = resolvePlayer(platform, source, StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            int ok = new Spawns(platform.dataDirectory(source)).visit(
                                    () -> platform.defaultSpawn(source),
                                    dest -> teleportWithBack(platform, teleports, source, target, dest),
                                    NativeMessages.teller(platform, source, target));
                            if (ok == 1) {
                                say(platform, source, "spawn.sent-other", "{prefix} &aSent &f{player} &ato spawn.",
                                        "{player}", platform.name(target));
                            }
                            return ok;
                        }));
        registerAliases(dispatcher, spawn, "spawn");
    }

    // ==================== TPA, Back, TpHere, Settings ====================

    private static <S, P> void registerTeleports(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                 TeleportRequests teleports, NativeModeration.SessionState modState,
                                                 SuggestionProvider<S> onlinePlayers,
                                                 SuggestionProvider<S> onOff) {
        LiteralArgumentBuilder<S> tpa = LiteralArgumentBuilder.<S>literal("allium:tpa")
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> handleTpa(platform, teleports, modState, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), false)));
        registerAliases(dispatcher, tpa, "tpa", "tpask");

        LiteralArgumentBuilder<S> tpaHere = LiteralArgumentBuilder.<S>literal("allium:tpahere")
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> handleTpa(platform, teleports, modState, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), true)));
        registerAliases(dispatcher, tpaHere, "tpahere");

        LiteralArgumentBuilder<S> tpAccept = LiteralArgumentBuilder.<S>literal("allium:tpaccept")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P target = requirePlayer(platform, source);
                    if (target == null) return 0;
                    TeleportRequests.Request req = teleports.consumeIncoming(platform.id(target));
                    if (req == null) {
                        say(platform, source, "teleport.no-pending", "{prefix} &cYou have no pending teleport requests.");
                        return 0;
                    }
                    P from = findById(platform, source, req.sender);
                    if (from == null) {
                        say(platform, source, "teleport.requester-offline", "{prefix} &cThat player is no longer online.");
                        return 0;
                    }
                    if (!acceptRequest(platform, teleports, source, from, target, req.here)) return 0;
                    if (req.here) {
                        say(platform, source, "teleport.success", "{prefix} &aTeleported to &f{target}&a.",
                                "{target}", platform.name(from));
                        tell(platform, source, from, "teleport.accepted", "{prefix} &aTeleport request accepted.");
                    } else {
                        tell(platform, source, from, "teleport.success", "{prefix} &aTeleported to &f{target}&a.",
                                "{target}", platform.name(target));
                        say(platform, source, "teleport.accepted", "{prefix} &aTeleport request accepted.");
                    }
                    return 1;
                });
        registerAliases(dispatcher, tpAccept, "tpaccept", "tpyes");

        LiteralArgumentBuilder<S> tpDeny = LiteralArgumentBuilder.<S>literal("allium:tpdeny")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P target = requirePlayer(platform, source);
                    if (target == null) return 0;
                    TeleportRequests.Request req = teleports.consumeIncoming(platform.id(target));
                    if (req == null) {
                        say(platform, source, "teleport.no-pending", "{prefix} &cYou have no pending teleport requests.");
                        return 0;
                    }
                    say(platform, source, "teleport.denied", "{prefix} &cTeleport request denied.");
                    tell(platform, source, findById(platform, source, req.sender), "teleport.denied",
                            "{prefix} &cTeleport request denied.");
                    return 1;
                });
        registerAliases(dispatcher, tpDeny, "tpdeny", "tpno");

        LiteralArgumentBuilder<S> tpCancel = LiteralArgumentBuilder.<S>literal("allium:tpacancel")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P sender = requirePlayer(platform, source);
                    if (sender == null) return 0;
                    UUID cancelledTarget = teleports.cancelOutgoing(platform.id(sender));
                    if (cancelledTarget == null) {
                        say(platform, source, "teleport.no-pending-outgoing",
                                "{prefix} &cYou have no pending outgoing teleport requests.");
                        return 0;
                    }
                    say(platform, source, "teleport.request-cancelled", "{prefix} &cTeleport request cancelled.");
                    tell(platform, source, findById(platform, source, cancelledTarget), "teleport.request-cancelled",
                            "{prefix} &cTeleport request cancelled.");
                    return 1;
                });
        registerAliases(dispatcher, tpCancel, "tpacancel", "tpcancel");

        LiteralArgumentBuilder<S> tpHere = LiteralArgumentBuilder.<S>literal("allium:tphere")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> {
                    P staff = requirePlayer(platform, ctx.getSource());
                    if (staff == null) return 0;
                    if (NativeCompanionCommands.moveHere(platform, ctx.getSource(), staff)) return 1;
                    say(platform, ctx.getSource(), "error.invalid-args", "{prefix} &cUsage: {usage}",
                            "{usage}", "/tphere <player>");
                    return 0;
                })
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P staff = requirePlayer(platform, source);
                            if (staff == null) return 0;
                            P target = resolvePlayer(platform, source, StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            if (!teleportWithBack(platform, teleports, source, target, platform.positionOf(staff))) {
                                say(platform, source, "teleport.failed", "{prefix} &cThe teleport could not be completed.");
                                return 0;
                            }
                            say(platform, source, "teleport.here-success", "{prefix} &aTeleported &f{player} &ato you.",
                                    "{player}", platform.name(target));
                            tell(platform, source, target, "teleport.here-target", "{prefix} &f{player} &abrought you to them.",
                                    "{player}", platform.name(staff), "{target}", platform.name(staff));
                            return 1;
                        }));
        registerAliases(dispatcher, tpHere, "tphere", "s");

        LiteralArgumentBuilder<S> back = LiteralArgumentBuilder.<S>literal("allium:back")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    return player == null ? 0 : back(platform, teleports, source, player, false);
                }).then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, "allium.back.others")))
                        .suggests(onlinePlayers)
                        .executes(ctx -> backFor(platform, teleports, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), false))
                        .then(NativeMessages.silentFlag(platform, ctx -> backFor(platform, teleports, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), true))));
        registerAliases(dispatcher, back, "back", "return");

        registerToggleCommand(dispatcher, platform, "tptoggle", NativeSettings.Toggle.TPA, onOff, "tptoggle");
        registerToggleCommand(dispatcher, platform, "tpauto", NativeSettings.Toggle.TP_AUTO, onOff, "tpauto");
    }

    private static <S, P> int backFor(NativePlatform<S, P> platform, TeleportRequests teleports, S source,
                                      String name, boolean silent) {
        P target = resolvePlayer(platform, source, name);
        return target == null ? 0 : back(platform, teleports, source, target, silent);
    }

    private static <S, P> int back(NativePlatform<S, P> platform, TeleportRequests teleports, S source,
                                   P mover, boolean silent) {
        P sender = platform.playerOrNull(source);
        boolean self = sender != null && platform.id(sender).equals(platform.id(mover));
        Homes.Position previous = teleports.backOf(platform.id(mover));
        if (previous == null) {
            if (self) say(platform, source, "teleport.no-back", "{prefix} &cNo previous location to return to.");
            else say(platform, source, "teleport.no-back-other", "{prefix} &f{player} &chas no previous location.",
                    "{player}", platform.name(mover));
            return 0;
        }
        if (!teleportWithBack(platform, teleports, source, mover, previous)) {
            say(platform, source, "teleport.failed", "{prefix} &cThe teleport could not be completed.");
            return 0;
        }
        if (!self) say(platform, source, "teleport.back-other", "{prefix} &aReturned &f{player} &ato their previous location.",
                "{player}", platform.name(mover));
        notifyTarget(platform, source, mover, self, silent, "teleport.back", "{prefix} &aReturned to your previous location.",
                "{prefix} &f{staff} &areturned you to your previous location.");
        return 1;
    }

    private static <S, P> boolean acceptRequest(NativePlatform<S, P> platform, TeleportRequests teleports, S source,
                                                P sender, P recipient, boolean here) {
        P mover = here ? recipient : sender;
        P anchor = here ? sender : recipient;
        Homes.Position landing = platform.requestLanding(mover, anchor);
        if (landing != null && moveRequest(platform, teleports, source, mover, landing)) return true;
        String key = landing == null ? "teleport.unsafe" : "teleport.failed";
        String message = landing == null ? "{prefix} &cNo safe destination was found. Nothing was teleported."
                : "{prefix} &cThe teleport could not be completed.";
        tell(platform, source, mover, key, message);
        tell(platform, source, anchor, key, message);
        return false;
    }

    static <S, P> boolean moveRequest(NativePlatform<S, P> platform, TeleportRequests teleports, S source,
                                      P mover, Homes.Position landing) {
        if (!teleportWithBack(platform, teleports, source, mover, landing)) return false;
        platform.resetRequestFall(mover);
        return true;
    }

    private static <S, P> int handleTpa(NativePlatform<S, P> platform, TeleportRequests teleports,
                                        NativeModeration.SessionState modState,
                                        S source, String query, boolean here) {
        P from = requirePlayer(platform, source);
        if (from == null) return 0;
        P target = resolvePlayer(platform, source, query);
        if (target == null) return 0;
        UUID fromId = platform.id(from);
        UUID targetId = platform.id(target);
        if (!NativeVanishLevels.canSeeVanished(platform, modState, source, target)) {
            say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
            return 0;
        }
        if (fromId.equals(targetId)) {
            say(platform, source, "teleport.self", "{prefix} &cYou can't request a teleport to yourself.");
            return 0;
        }
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        if (!platform.isGamemaster(source) && settings.isIgnoring(targetId, fromId)) {
            say(platform, source, "teleport.not-accepting", "{prefix} &f{player} &cis not accepting teleport requests.",
                    "{player}", platform.name(target));
            return 0;
        }
        if (!platform.isGamemaster(source) && !settings.get(targetId, NativeSettings.Toggle.TPA)) {
            say(platform, source, "teleport.not-accepting", "{prefix} &f{player} &cis not accepting teleport requests.",
                    "{player}", platform.name(target));
            return 0;
        }
        if (settings.get(targetId, NativeSettings.Toggle.TP_AUTO)) {
            if (!acceptRequest(platform, teleports, source, from, target, here)) return 0;
            if (here) {
                tell(platform, source, target, "teleport.auto-accepted",
                        "{prefix} &aAutomatically accepted teleport request from &f{player}&a.", "{player}", platform.name(from));
                say(platform, source, "teleport.accepted", "{prefix} &aTeleport request accepted.");
            } else {
                say(platform, source, "teleport.success", "{prefix} &aTeleported to &f{target}&a.",
                        "{target}", platform.name(target));
                tell(platform, source, target, "teleport.auto-accepted",
                        "{prefix} &aAutomatically accepted teleport request from &f{player}&a.", "{player}", platform.name(from));
            }
            return 1;
        }
        teleports.create(fromId, targetId, here);
        say(platform, source, "teleport.request-sent", "{prefix} &aTeleport request sent to &f{player}&a.",
                "{player}", platform.name(target));
        if (here) {
            tell(platform, source, target, "teleport.here-received",
                    "{prefix} &f{player} &awants you to teleport to them. &f/tpaccept &aor &f/tpdeny", "{player}", platform.name(from));
        } else {
            tell(platform, source, target, "teleport.request-received",
                    "{prefix} &f{player} &awants to teleport to you. &f/tpaccept &aor &f/tpdeny", "{player}", platform.name(from));
        }
        return 1;
    }

    // ==================== Private Messaging & Ignores ====================

    private static <S, P> void registerSocial(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                              DirectMessages messages, NativeModeration.SessionState modState,
                                              SuggestionProvider<S> onlinePlayers,
                                              SuggestionProvider<S> onOff) {
        LiteralArgumentBuilder<S> msg = LiteralArgumentBuilder.<S>literal("allium:msg")
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                                .executes(ctx -> sendPrivateMessage(platform, messages, modState, ctx.getSource(),
                                        resolvePlayer(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player")),
                                        StringArgumentType.getString(ctx, "message")))));
        registerAliases(dispatcher, msg, "msg", "pm", "m", "tell", "w");

        LiteralArgumentBuilder<S> reply = LiteralArgumentBuilder.<S>literal("allium:reply")
                .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P sender = requirePlayer(platform, source);
                            if (sender == null) return 0;
                            NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
                            boolean toLastRecipient = settings.get(platform.id(sender), NativeSettings.Toggle.REPLY_LAST_RECIPIENT);
                            UUID targetId = messages.replyTarget(platform.id(sender), toLastRecipient);
                            if (targetId == null) {
                                say(platform, source, "messaging.no-reply-target", "{prefix} &cYou have nobody to reply to.");
                                return 0;
                            }
                            P target = findById(platform, source, targetId);
                            if (target == null) {
                                say(platform, source, "messaging.reply-offline", "{prefix} &cThat player is no longer online.");
                                return 0;
                            }
                            return sendPrivateMessage(platform, messages, modState, source, target,
                                    StringArgumentType.getString(ctx, "message"));
                        }));
        registerAliases(dispatcher, reply, "reply", "r");

        LiteralArgumentBuilder<S> rtoggle = LiteralArgumentBuilder.<S>literal("allium:rtoggle")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
                    boolean next = !settings.get(platform.id(player), NativeSettings.Toggle.REPLY_LAST_RECIPIENT);
                    if (!settings.set(platform.id(player), NativeSettings.Toggle.REPLY_LAST_RECIPIENT, next)) {
                        say(platform, source, "error.setting-save-failed", "{prefix} &cYour setting could not be saved.");
                        return 0;
                    }
                    if (next) {
                        say(platform, source, "utility.reply-last-recipient",
                                "{prefix} &aReply now targets the last player you messaged.");
                    } else {
                        say(platform, source, "utility.reply-last-sender",
                                "{prefix} &aReply now targets the last player who messaged you.");
                    }
                    return 1;
                });
        registerAliases(dispatcher, rtoggle, "rtoggle", "replytoggle");

        registerToggleCommand(dispatcher, platform, "msgtoggle", NativeSettings.Toggle.MSG, onOff, "msgtoggle");

        LiteralArgumentBuilder<S> ignore = LiteralArgumentBuilder.<S>literal("allium:ignore")
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P player = requirePlayer(platform, source);
                            if (player == null) return 0;
                            P target = resolvePlayer(platform, source, StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            if (platform.id(player).equals(platform.id(target))) {
                                say(platform, source, "messaging.ignore.self", "{prefix} &cYou can't ignore yourself.");
                                return 0;
                            }
                            NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
                            if (!settings.ignore(platform.id(player), platform.id(target), platform.name(target))) {
                                say(platform, source, "messaging.ignore.already", "{prefix} &cYou are already ignoring &f{player}&c.",
                                        "{player}", platform.name(target));
                                return 0;
                            }
                            say(platform, source, "messaging.ignore.added", "{prefix} &aYou are now ignoring &f{player}&a.",
                                    "{player}", platform.name(target));
                            return 1;
                        }));
        registerAliases(dispatcher, ignore, "ignore");

        LiteralArgumentBuilder<S> unignore = LiteralArgumentBuilder.<S>literal("allium:unignore")
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P player = requirePlayer(platform, source);
                            if (player == null) return 0;
                            String query = StringArgumentType.getString(ctx, "player");
                            NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
                            UUID targetId = null;
                            String displayName = query;
                            P online = findPlayerSilently(platform, source, query);
                            if (online != null) {
                                targetId = platform.id(online);
                                displayName = platform.name(online);
                            } else {
                                for (Map.Entry<UUID, String> entry : settings.ignoredPlayers(platform.id(player)).entrySet()) {
                                    if (query.equalsIgnoreCase(entry.getValue()) || query.equalsIgnoreCase(entry.getKey().toString())) {
                                        targetId = entry.getKey();
                                        displayName = entry.getValue();
                                        break;
                                    }
                                }
                            }
                            if (targetId == null || !settings.unignore(platform.id(player), targetId)) {
                                say(platform, source, "messaging.ignore.not-ignored", "{prefix} &cYou are not ignoring &f{player}&c.",
                                        "{player}", query);
                                return 0;
                            }
                            say(platform, source, "messaging.ignore.removed", "{prefix} &aYou are no longer ignoring &f{player}&a.",
                                    "{player}", displayName);
                            return 1;
                        }));
        registerAliases(dispatcher, unignore, "unignore");

        LiteralArgumentBuilder<S> ignoreList = LiteralArgumentBuilder.<S>literal("allium:ignorelist")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    Map<UUID, String> ignored = new NativeSettings(platform.dataDirectory(source))
                            .ignoredPlayers(platform.id(player));
                    if (ignored.isEmpty()) {
                        say(platform, source, "messaging.ignore.list-empty", "{prefix} &7You are not ignoring anyone.");
                    } else {
                        List<String> names = new ArrayList<String>(ignored.values());
                        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
                        say(platform, source, "messaging.ignore.list", "{prefix} &7You are ignoring: &f{players}",
                                "{players}", String.join(", ", names));
                    }
                    return 1;
                });
        registerAliases(dispatcher, ignoreList, "ignorelist", "ignored");
    }

    private static <S, P> int sendPrivateMessage(NativePlatform<S, P> platform, DirectMessages messages,
                                                 NativeModeration.SessionState modState,
                                                 S source, P target, String body) {
        if (target == null) return 0;
        P sender = platform.playerOrNull(source);
        if (sender != null) {
            UUID senderId = platform.id(sender);
            UUID targetId = platform.id(target);
            if (senderId.equals(targetId)) {
                say(platform, source, "messaging.self", "{prefix} &cYou can't message yourself.");
                return 0;
            }
            if (!platform.isGamemaster(source)) {
                if (!NativeVanishLevels.canSeeVanished(platform, modState, source, target)) {
                    say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.",
                            "{player}", platform.name(target));
                    return 0;
                }
                long now = System.currentTimeMillis();
                NativeModeration.MuteRecord mute = new NativeModeration(platform.dataDirectory(source))
                        .activeMute(senderId, now);
                if (mute != null) {
                    String rem = mute.isPermanent() ? "permanent"
                            : NativePlayerInfo.formatDuration(mute.remainingMillis(now));
                    say(platform, source, "moderation.mute-blocked",
                            "{prefix} &cYou are muted (&f{remaining}&c remaining). Reason: &f{reason}",
                            "{remaining}", rem, "{reason}", mute.reason);
                    return 0;
                }
            }
            NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
            if (!platform.isGamemaster(source)) {
                if (settings.isIgnoring(targetId, senderId) || !settings.get(targetId, NativeSettings.Toggle.MSG)) {
                    say(platform, source, "messaging.cannot-receive", "{prefix} &c{player} can't receive messages right now.",
                            "{player}", platform.name(target));
                    return 0;
                }
            }
            messages.recordExchange(senderId, targetId);
        }
        String senderName = sender == null
                ? NativeMessages.text(platform, source, "messaging.console-name", "Console") : platform.name(sender);
        say(platform, source, "messaging.sent", "&7[&fme &7\u2192 &f{recipient}&7] &f{message}",
                "{recipient}", platform.name(target), "{message}", body);
        tell(platform, source, target, "messaging.received", "&7[&f{sender} &7\u2192 &fme&7] &f{message}",
                "{sender}", senderName, "{message}", body);
        NativePreferenceCommands.showToSpies(platform, source, sender, target, body);
        return 1;
    }

    // ==================== Utilities & Admin Commands ====================

    private static <S, P> void registerUtilities(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                 NativeModeration.SessionState modState,
                                                 SuggestionProvider<S> onlinePlayers) {
        // /ping [player] and /pong. Brigadier may ask for suggestions without checking the argument's requirement.
        Predicate<S> pingOthers = platform.operatorPermission("allium.ping.others");
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:ping")
                .requires(NativeCommandTree.permission(platform, "allium.ping", true))
                .executes(ctx -> ping(platform, modState, ctx.getSource(), null))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(pingOthers)
                        .suggests((ctx, builder) -> pingOthers.test(ctx.getSource())
                                ? onlinePlayers.getSuggestions(ctx, builder) : builder.buildFuture())
                        .executes(ctx -> ping(platform, modState, ctx.getSource(), StringArgumentType.getString(ctx, "player")))),
                "ping", "pong");

        // /heal [player]
        registerPlayerAction(dispatcher, platform, onlinePlayers, "heal", true, (source, target, self, silent) -> {
            platform.heal(target);
            if (!self) say(platform, source, "player.heal-other", "{prefix} &aHealed &f{player}&a.", "{player}", platform.name(target));
            notifyTarget(platform, source, target, self, silent, "player.heal", "{prefix} &aYou have been healed.",
                    "{prefix} &aYou have been healed by &f{staff}&a.");
        }, "heal");

        // /feed [player]
        registerPlayerAction(dispatcher, platform, onlinePlayers, "feed", true, (source, target, self, silent) -> {
            platform.feed(target);
            if (!self) say(platform, source, "player.feed-other", "{prefix} &aFed &f{player}&a.", "{player}", platform.name(target));
            notifyTarget(platform, source, target, self, silent, "player.feed", "{prefix} &aYou have been fed.",
                    "{prefix} &aYou have been fed by &f{staff}&a.");
        }, "feed", "eat");

        // /fly [player]
        registerPlayerAction(dispatcher, platform, onlinePlayers, "fly", true, (source, target, self, silent) -> {
            boolean enabled = platform.toggleFly(target);
            if (!enabled) NativeFallProtection.flightRemoved(platform, source, target);
            String state = enabled ? "\u00a7aenabled" : "\u00a7cdisabled";
            if (!self) {
                say(platform, source, "player.fly-toggle", "{prefix} &fFly mode {state} &ffor &d{player}&f.",
                        "{state}", state, "{player}", platform.name(target));
            }
            notifyTarget(platform, source, target, self, silent, "player.fly-toggle", "{prefix} &fFly mode {state} &ffor &d{player}&f.",
                    "{prefix} &fFly mode {state} &fby &d{staff}&f.", "{state}", state, "{player}", platform.name(target));
        }, "fly");

        // /toggleslowfall [on|off|status]: whether losing flight in mid-air gives slow falling
        LiteralArgumentBuilder<S> slowFall = LiteralArgumentBuilder.<S>literal("allium:toggleslowfall")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> toggleSlowFall(platform, ctx.getSource(), ""))
                .then(RequiredArgumentBuilder.<S, String>argument("state", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            for (String option : new String[]{"on", "off", "status"}) {
                                if (option.startsWith(builder.getRemaining().toLowerCase(Locale.ROOT))) builder.suggest(option);
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> toggleSlowFall(platform, ctx.getSource(), StringArgumentType.getString(ctx, "state"))));
        registerAliases(dispatcher, slowFall, "toggleslowfall", "tsf", "slowfalltoggle", "toggleslowfalling");

        // /clearinventory [player|*] [item] [maxCount] [-s] (/ci, /clean, /clearinvent)
        NativeClearInventory.register(dispatcher, platform, onlinePlayers);
        NativeEnchanting.register(dispatcher, platform);
        NativeFireworks.register(dispatcher, platform);
        NativeUnlimited.register(dispatcher, platform);

        // /clearinventoryconfirmtoggle (/clearconfirm), /clearconfirmon, /clearconfirmoff (/clearinventoryconfirmoff)
        NativeCommandTree.Permission<S> clearConfirmPermission =
                NativeCommandTree.permission(platform, "allium.clearinventoryconfirmtoggle", true);
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:clearinventoryconfirmtoggle")
                .requires(clearConfirmPermission)
                .executes(ctx -> setClearConfirmation(platform, ctx.getSource(), null)),
                "clearinventoryconfirmtoggle", "clearconfirm");
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:clearconfirmon")
                .requires(clearConfirmPermission)
                .executes(ctx -> setClearConfirmation(platform, ctx.getSource(), true)), "clearconfirmon");
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:clearconfirmoff")
                .requires(clearConfirmPermission)
                .executes(ctx -> setClearConfirmation(platform, ctx.getSource(), false)),
                "clearconfirmoff", "clearinventoryconfirmoff");

        // /condense [item] (/compact, /blocks, /toblocks)
        LiteralArgumentBuilder<S> condense = LiteralArgumentBuilder.<S>literal("allium:condense")
                .requires(platform.operatorPermission("allium.condense"))
                .executes(ctx -> condense(platform, ctx.getSource(), null))
                .then(RequiredArgumentBuilder.<S, String>argument("item", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
                            for (String id : platform.itemIds()) {
                                String path = id.startsWith("minecraft:") ? id.substring(10) : id;
                                if (path.startsWith(typed) || id.startsWith(typed)) builder.suggest(path);
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> condense(platform, ctx.getSource(), StringArgumentType.getString(ctx, "item"))));
        registerAliases(dispatcher, condense, "condense", "compact", "blocks", "toblocks");

        new NativeGamemodeCommands<>(platform, modState, onlinePlayers).register(dispatcher);

        // /depth
        LiteralArgumentBuilder<S> depth = LiteralArgumentBuilder.<S>literal("allium:depth")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    int diff = (int) Math.floor(platform.positionOf(player).y) - platform.seaLevel(player);
                    if (diff == 0) {
                        say(platform, source, "utility.depth.level", "{prefix} &7You are at sea level.");
                    } else if (diff > 0) {
                        say(platform, source, "utility.depth.above", "{prefix} &7You are &f{blocks} &7block(s) above sea level.",
                                "{blocks}", Integer.toString(diff));
                    } else {
                        say(platform, source, "utility.depth.below", "{prefix} &7You are &f{blocks} &7block(s) below sea level.",
                                "{blocks}", Integer.toString(-diff));
                    }
                    return 1;
                });
        registerAliases(dispatcher, depth, "depth", "height");

        // /list (/who, /online)
        LiteralArgumentBuilder<S> list = LiteralArgumentBuilder.<S>literal("allium:list")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    List<String> names = new ArrayList<String>();
                    for (P online : platform.onlinePlayers(source)) {
                        boolean vanished = modState.isVanished(platform.id(online));
                        if (vanished && !NativeVanishLevels.canSeeVanished(platform, modState, source, online)) continue;
                        names.add(vanished ? platform.name(online) + " [V]" : platform.name(online));
                    }
                    Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
                    String max = Integer.toString(platform.maxPlayers(source));
                    if (names.isEmpty()) {
                        say(platform, source, "info.list.empty", "{prefix} &7There are &f0&7/&f{max} &7players online.",
                                "{max}", max);
                    } else {
                        say(platform, source, "info.list.header", "{prefix} &fOnline players &7({online}/{max}):",
                                "{online}", Integer.toString(names.size()), "{max}", max);
                        platform.reply(source, "\u00a7f" + String.join("\u00a77, \u00a7f", names));
                    }
                    return 1;
                });
        registerAliases(dispatcher, list, "list", "who", "online");

        // /broadcast <message>
        LiteralArgumentBuilder<S> broadcast = LiteralArgumentBuilder.<S>literal("allium:broadcast")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            platform.broadcast(ctx.getSource(), NativeMessages.text(platform, ctx.getSource(),
                                    "chat.broadcast", "&4[Broadcast] &c{message}",
                                    "{message}", StringArgumentType.getString(ctx, "message")));
                            return 1;
                        }));
        registerAliases(dispatcher, broadcast, "broadcast", "bc", "bcast");

        // Time & weather shortcuts
        registerTimeShortcut(dispatcher, platform, "day", 1000L, "day");
        registerTimeShortcut(dispatcher, platform, "night", 13000L, "night");
        // Include the native-only aliases before any of the three shortcut roots are published.
        NativeCommandTree.of(dispatcher).policy.register("weather", "clearweather", "thunder");
        registerWeatherShortcut(dispatcher, platform, "sun", "clear", "sun", "sky", "clearweather");
        registerWeatherShortcut(dispatcher, platform, "rain", "rain", "rain");
        registerWeatherShortcut(dispatcher, platform, "storm", "thunder", "storm", "thunder");
        extendVanillaWorldCommands(dispatcher, platform);
    }

    private static <S, P> void extendVanillaWorldCommands(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        NativeCommandPolicy policy = NativeCommandTree.of(dispatcher).policy;
        NativeCommandPolicy.Family clockFamily = policy.register("time");
        CommandNode<S> time = dispatcher.getRoot().getChild("time");
        if (time != null && clockFamily.enabled()) {
            CommandNode<S> query = time.getChild("query");
            CommandNode<S> queryTime = query == null ? null : query.getChild("daytime");
            if (queryTime == null && query != null) queryTime = query.getChild("time");
            CommandNode<S> clock = queryTime;
            if (time.getCommand() == null && clock != null && clock.getCommand() != null) {
                dispatcher.register(LiteralArgumentBuilder.<S>literal("time").executes(context -> {
                    clockFamily.requireEnabled();
                    if (!query.canUse(context.getSource()) || !clock.canUse(context.getSource())) {
                        throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create();
                    }
                    return clock.getCommand().run(context);
                }));
            }
            CommandNode<S> set = time.getChild("set");
            if (set != null) {
                addVanillaTimePreset(platform, clockFamily, time, set, "day", 1000);
                addVanillaTimePreset(platform, clockFamily, time, set, "noon", 6000);
                addVanillaTimePreset(platform, clockFamily, time, set, "night", 13000);
                addVanillaTimePreset(platform, clockFamily, time, set, "midnight", 18000);
            }
        }
        NativeCommandPolicy.Family weatherFamily = policy.register("weather");
        CommandNode<S> weather = dispatcher.getRoot().getChild("weather");
        if (weather != null && weatherFamily.enabled()) {
            localizeCommandFeedback(platform, weather, weatherFamily);
            addVanillaAlias(weatherFamily, weather, weather, "sun", "clear");
            addVanillaAlias(weatherFamily, weather, weather, "sky", "clear");
            addVanillaAlias(weatherFamily, weather, weather, "storm", "rain");
        }
    }

    /** Decorates existing handlers so Minecraft still owns argument parsing and execution. */
    static <S, P> void localizeCommandFeedback(NativePlatform<S, P> platform, CommandNode<S> parent,
                                                NativeCommandPolicy.Family family) {
        for (CommandNode<S> child : parent.getChildren()) {
            com.mojang.brigadier.Command<S> command = child.getCommand();
            if (command != null) {
                parent.addChild(child.createBuilder()
                        .executes(family.override(command, context -> platform.runWithCommandFeedback(command, context))).build());
            }
            localizeCommandFeedback(platform, child, family);
        }
    }

    private static <S> void addVanillaTimePreset(NativePlatform<S, ?> platform, NativeCommandPolicy.Family family,
                                                CommandNode<S> time,
                                                CommandNode<S> set, String name, int ticks) {
        if (time.getChild(name) != null) return;
        if (set.getChild(name) != null) {
            addVanillaAlias(family, time, set, name, name);
        } else if (set.getChild("time") != null) {
            // Newer Minecraft versions use world clocks and accept ticks in place of the old literals.
            time.addChild(LiteralArgumentBuilder.<S>literal(name).requires(family.requirement(set.getRequirement()))
                    .executes(family.guard(context -> platform.runCommand(context.getSource(), "time set " + ticks))).build());
        }
    }

    /** Reuse the vanilla syntax tree, including the weather duration argument and its client serializer. */
    private static <S> void addVanillaAlias(NativeCommandPolicy.Family family, CommandNode<S> parent, CommandNode<S> originalParent,
                                           String alias, String originalName) {
        CommandNode<S> original = originalParent.getChild(originalName);
        if (original == null || original.getCommand() == null || parent.getChild(alias) != null) return;
        LiteralArgumentBuilder<S> alternative = LiteralArgumentBuilder.<S>literal(alias)
                .requires(family.requirement(source -> originalParent.canUse(source) && original.canUse(source)))
                .executes(family.guard(original.getCommand()));
        for (CommandNode<S> child : original.getChildren()) alternative.then(guardedCopy(child, family));
        parent.addChild(alternative.build());
    }

    // The alias needs its own guard even on duration arguments. Vanilla's /weather rain must still work.
    private static <S> CommandNode<S> guardedCopy(CommandNode<S> node, NativeCommandPolicy.Family family) {
        com.mojang.brigadier.builder.ArgumentBuilder<S, ?> copy = node.createBuilder();
        if (node.getCommand() != null) copy.executes(family.guard(node.getCommand()));
        if (node.getRedirect() == null) {
            for (CommandNode<S> child : node.getChildren()) copy.then(guardedCopy(child, family));
        }
        return copy.build();
    }

    private static <S, P> int ping(NativePlatform<S, P> platform, NativeModeration.SessionState modState,
                                    S source, String query) {
        P sender = platform.playerOrNull(source);
        if (query == null && sender == null) {
            say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", "/ping <player>");
            return 0;
        }
        P target = query == null ? sender : findPlayerSilently(platform, source, query);
        if (target == null || !NativeVanishLevels.canSeeVanished(platform, modState, source, target)) {
            say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
            return 0;
        }
        String latency = Integer.toString(Math.max(0, platform.ping(target)));
        if (sender != null && platform.id(sender).equals(platform.id(target))) {
            say(platform, source, "utility.ping-self", "{prefix} &aYour ping: &f{ping}ms&a.", "{ping}", latency);
        } else {
            say(platform, source, "utility.ping-other", "{prefix} &f{player}&a's ping: &f{ping}ms&a.",
                    "{player}", platform.name(target), "{ping}", latency);
        }
        return 1;
    }

    private interface PlayerAction<S, P> {
        /** {@code silent}: the command ended with {@code -s} ({@link SilentActions}). */
        void run(S source, P target, boolean self, boolean silent);
    }

    private static <S, P> void registerPlayerAction(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                    SuggestionProvider<S> onlinePlayers, String name,
                                                    boolean requireGamemaster, PlayerAction<S, P> action,
                                                    String... labels) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.literal("allium:" + name);
        if (requireGamemaster) root.requires(platform.gamemasterRequirement());
        root.executes(ctx -> {
            S source = ctx.getSource();
            P player = requirePlayer(platform, source);
            if (player == null) return 0;
            action.run(source, player, true, false);
            return 1;
        }).then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                .requires(platform.gamemasterRequirement())
                .suggests(onlinePlayers)
                .executes(ctx -> runOnPlayer(platform, action, ctx.getSource(), StringArgumentType.getString(ctx, "player"), false))
                // /feed <player> -s: the player is not told (allium.silent).
                .then(LiteralArgumentBuilder.<S>literal(SilentActions.FLAG)
                        .requires(platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, SilentActions.PERMISSION)))
                        .executes(ctx -> runOnPlayer(platform, action, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), true))));
        registerAliases(dispatcher, root, labels);
    }

    private static <S, P> int runOnPlayer(NativePlatform<S, P> platform, PlayerAction<S, P> action, S source,
                                          String name, boolean silent) {
        P target = resolvePlayer(platform, source, name);
        if (target == null) return 0;
        P self = platform.playerOrNull(source);
        boolean isSelf = self != null && platform.id(self).equals(platform.id(target));
        action.run(source, target, isSelf, silent);
        return 1;
    }

    private static <S, P> void registerTimeShortcut(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                    String name, long ticks, String... labels) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:" + name)
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> {
                    S source = ctx.getSource();
                    if (!platform.setTime(source, ticks)) {
                        say(platform, source, "utility.time-failed", "{prefix} &cCould not change the time.");
                        return 0;
                    }
                    say(platform, source, "utility.time-set", "{prefix} &aTime set to &f{time} &ain &f{world}&a.",
                            "{time}", name, "{world}", worldLabel(platform, source));
                    return 1;
                });
        registerAliases(dispatcher, root, labels);
    }

    private static <S, P> void registerWeatherShortcut(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                       String name, String weatherMode, String... labels) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:" + name)
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> {
                    S source = ctx.getSource();
                    if (!platform.setWeather(source, weatherMode)) {
                        say(platform, source, "utility.weather-failed", "{prefix} &cCould not change the weather.");
                        return 0;
                    }
                    say(platform, source, "utility.weather-set", "{prefix} &aWeather set to &f{weather} &ain &f{world}&a.",
                            "{weather}", name, "{world}", worldLabel(platform, source));
                    return 1;
                });
        registerAliases(dispatcher, root, labels);
    }

    private static <S, P> void registerToggleCommand(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                     String name, NativeSettings.Toggle toggle,
                                                     SuggestionProvider<S> onOff, String... labels) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:" + name)
                .executes(ctx -> changeToggle(platform, ctx.getSource(), toggle, null))
                .then(RequiredArgumentBuilder.<S, String>argument("state", StringArgumentType.word())
                        .suggests(onOff)
                        .executes(ctx -> changeToggle(platform, ctx.getSource(), toggle,
                                StringArgumentType.getString(ctx, "state"))));
        registerAliases(dispatcher, root, labels);
    }

    private static <S, P> int condense(NativePlatform<S, P> platform, S source, String item) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        String only = null;
        if (item != null) {
            String typed = item.trim().toLowerCase(Locale.ROOT);
            only = typed.contains(":") ? typed : "minecraft:" + typed;
            if (typed.contains(" ") || !platform.itemIds().contains(only)) {
                say(platform, source, "error.invalid-args", "{prefix} &cUsage: {usage}", "{usage}", "/condense [item]");
                return 0;
            }
        }
        Integer crafted = platform.condense(player, only);
        if (crafted == null) {
            say(platform, source, "error.unsupported-version", "{prefix} &cThis feature is not supported on this server version.");
            return 0;
        }
        if (crafted == 0) {
            say(platform, source, "utility.condense-none", "{prefix} &7No items could be condensed.");
            return 0;
        }
        say(platform, source, "utility.condense-done", "{prefix} &aCondensed your items into &f{count} &ablocks.",
                "{count}", Integer.toString(crafted));
        return 1;
    }

    private static <S, P> int setClearConfirmation(NativePlatform<S, P> platform, S source, Boolean state) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        UUID id = platform.id(player);
        boolean on = state != null ? state : !settings.get(id, NativeSettings.Toggle.CLEAR_CONFIRM);
        if (!settings.set(id, NativeSettings.Toggle.CLEAR_CONFIRM, on)) {
            say(platform, source, "error.setting-save-failed", "{prefix} &cYour setting could not be saved.");
            return 0;
        }
        NativeClearConfirmation.forget(id);
        if (on) say(platform, source, "utility.clear-confirm-on", "{prefix} &aInventory clear confirmation enabled.");
        else say(platform, source, "utility.clear-confirm-off", "{prefix} &eInventory clear confirmation disabled.");
        return 1;
    }

    private static <S, P> int toggleSlowFall(NativePlatform<S, P> platform, S source, String raw) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        UUID id = platform.id(player);
        boolean on = settings.get(id, NativeSettings.Toggle.SLOW_FALL);
        String input = raw.toLowerCase(Locale.ROOT);
        if (input.isEmpty()) {
            on = !on;
        } else if (input.equals("on") || input.equals("enable") || input.equals("true")) {
            on = true;
        } else if (input.equals("off") || input.equals("disable") || input.equals("false")) {
            on = false;
        } else if (!input.equals("status") && !input.equals("state")) {
            say(platform, source, "error.invalid-args", "{prefix} &cUsage: {usage}", "{usage}", "/toggleslowfall [on|off|status]");
            return 0;
        }
        boolean change = !input.equals("status") && !input.equals("state");
        if (change && !settings.set(id, NativeSettings.Toggle.SLOW_FALL, on)) {
            say(platform, source, "error.setting-save-failed", "{prefix} &cYour setting could not be saved.");
            return 0;
        }
        if (change && !on) NativeFallProtection.stop(id);
        say(platform, source, "player.slowfall-toggle", "{prefix} &aSlow fall protection {state}&a.",
                "{state}", on ? "\u00a7aenabled" : "\u00a7cdisabled");
        return 1;
    }

    private static <S, P> int changeToggle(NativePlatform<S, P> platform, S source,
                                           NativeSettings.Toggle toggle, String rawState) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        UUID id = platform.id(player);
        boolean next;
        if (rawState == null) {
            next = !settings.get(id, toggle);
        } else if ("on".equalsIgnoreCase(rawState)) {
            next = true;
        } else if ("off".equalsIgnoreCase(rawState)) {
            next = false;
        } else {
            say(platform, source, "error.on-off", "{prefix} &cUse &fon &cor &foff&c.");
            return 0;
        }
        if (!settings.set(id, toggle, next)) {
            say(platform, source, "error.setting-save-failed", "{prefix} &cYour setting could not be saved.");
            return 0;
        }
        String name = platform.name(player);
        switch (toggle) {
            case MSG:
                if (next) say(platform, source, "messaging.toggle.on", "{prefix} &aYou now accept private messages.");
                else say(platform, source, "messaging.toggle.off", "{prefix} &cYou no longer accept private messages.");
                break;
            case TPA:
                if (next) say(platform, source, "teleport.toggle-on", "{prefix} &a{player} now accepts teleport requests.", "{player}", name);
                else say(platform, source, "teleport.toggle-off",
                        "{prefix} &c{player} no longer accepts teleport requests. Incoming requests cancelled.", "{player}", name);
                break;
            case TP_AUTO:
                if (next) say(platform, source, "teleport.auto-on", "{prefix} &aAuto-accept teleport requests enabled for &f{player}&a.",
                        "{player}", name);
                else say(platform, source, "teleport.auto-off", "{prefix} &7Auto-accept teleport requests disabled for &f{player}&7.",
                        "{player}", name);
                break;
            default:
                say(platform, source, next ? "utility.setting-on" : "utility.setting-off",
                        next ? "{prefix} &a{setting} enabled." : "{prefix} &7{setting} disabled.", "{setting}", toggle.title);
        }
        return 1;
    }

    // ==================== Shared Helpers ====================

    /** The sender's world for messages, or "every world" for the console. */
    private static <S, P> String worldLabel(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        if (player == null) return "every world";
        String id = platform.positionOf(player).world;
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }

    static <S, P> boolean teleportWithBack(NativePlatform<S, P> platform, TeleportRequests teleports,
                                                   S source, P player, Homes.Position dest) {
        Homes.Position previous = platform.positionOf(player);
        if (!platform.teleport(source, player, dest)) {
            return false;
        }
        teleports.recordBack(platform.id(player), previous);
        return true;
    }

    /** Online players' names for tab completion; vanished players only for viewers at their level. */
    public static <S, P> SuggestionProvider<S> onlinePlayers(NativePlatform<S, P> platform, NativeModeration.SessionState modState) {
        return (ctx, builder) -> {
            String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
            List<String> names = new ArrayList<String>();
            for (P online : platform.onlinePlayers(ctx.getSource())) {
                if (!NativeVanishLevels.canSeeVanished(platform, modState, ctx.getSource(), online)) continue;
                String n = platform.name(online);
                if (n != null && n.toLowerCase(Locale.ROOT).startsWith(remaining)) {
                    names.add(n);
                }
            }
            Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
            for (String n : names) builder.suggest(n);
            return builder.buildFuture();
        };
    }

    static <S, P> P requirePlayer(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        if (player == null) {
            say(platform, source, "error.player-only", "{prefix} &cThis command can only be used by players.");
        }
        return player;
    }

    static <S, P> P resolvePlayer(NativePlatform<S, P> platform, S source, String query) {
        P found = findPlayerSilently(platform, source, query);
        if (found == null) {
            say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
        }
        return found;
    }

    static <S, P> P findPlayerSilently(NativePlatform<S, P> platform, S source, String query) {
        if (query == null || query.isEmpty()) return null;
        Collection<P> online = platform.onlinePlayers(source);
        for (P p : online) {
            if (query.equalsIgnoreCase(platform.name(p))) {
                return p;
            }
        }
        List<P> ranked = PlayerNameSearch.rankedMatches(online, query,
                p -> true, platform::id, platform::name, platform::name);
        return ranked.isEmpty() ? null : ranked.get(0);
    }

    static <S, P> P findById(NativePlatform<S, P> platform, S source, UUID id) {
        if (id == null) return null;
        for (P p : platform.onlinePlayers(source)) {
            if (id.equals(platform.id(p))) return p;
        }
        return null;
    }

    private static <S> void registerAliases(CommandDispatcher<S> dispatcher, LiteralArgumentBuilder<S> root,
                                            String... labels) {
        NativeCommandTree.register(dispatcher, root, labels);
    }
}
