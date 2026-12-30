package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtp;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.TeleportRequests;
import codes.castled.allium.portable.Warps;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.CommandNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static codes.castled.allium.brigadier.NativeCommands.findPlayerSilently;
import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeCommands.resolvePlayer;
import static codes.castled.allium.brigadier.NativeCommands.teleportWithBack;
import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * Staff teleports and world travel for native Fabric and NeoForge, for operators (permission level 2)
 * as their Bukkit permissions default to op: {@code /tpo}, {@code /tpohere} and {@code /tpall}, which
 * bypass {@code /tptoggle}; {@code /tpaall}, which sends everyone a teleport-here request;
 * {@code /world}, which lists the worlds or sends a player to a safe spot at a world's spawn;
 * {@code /tpoffline}, to where an offline player logged out; and {@code /warpinfo}.
 */
public final class NativeTravelCommands {
    /** How many columns around a world's spawn {@code /world} searches for a safe spot. */
    static final int WORLD_SPAWN_SEARCH_RADIUS = 16;
    private static final Pattern PLAYER_NAME = Pattern.compile("[a-zA-Z0-9_]{1,16}");

    private NativeTravelCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       TeleportRequests teleports, NativeModeration.SessionState modState,
                                       SuggestionProvider<S> onlinePlayers, SuggestionProvider<S> warpNames) {
        CommandNode<S> teleport = dispatcher.getRoot().getChild("teleport");
        NativeCommandPolicy.Family tp = NativeCommandTree.of(dispatcher).policy.register("tp", "teleport");
        if (teleport != null && tp.enabled()) {
            NativeCommands.localizeCommandFeedback(platform, teleport, tp);
            addFuzzyDestination(tp, platform, teleport);
            addFuzzyDestination(tp, platform, teleport.getChild("targets"));
        }

        LiteralArgumentBuilder<S> tpo = LiteralArgumentBuilder.<S>literal("allium:tpo")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> tpo(platform, teleports, ctx.getSource(), null,
                                StringArgumentType.getString(ctx, "player")))
                        .then(RequiredArgumentBuilder.<S, String>argument("target", StringArgumentType.word())
                                .suggests(onlinePlayers)
                                .executes(ctx -> tpo(platform, teleports, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player"),
                                        StringArgumentType.getString(ctx, "target")))));
        NativeCommandTree.register(dispatcher, tpo, "tpo");

        LiteralArgumentBuilder<S> tpoHere = LiteralArgumentBuilder.<S>literal("allium:tpohere")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P staff = requirePlayer(platform, source);
                            if (staff == null) return 0;
                            P mover = resolvePlayer(platform, source, StringArgumentType.getString(ctx, "player"));
                            if (mover == null) return 0;
                            return move(platform, teleports, source, mover, staff);
                        }));
        NativeCommandTree.register(dispatcher, tpoHere, "tpohere");

        LiteralArgumentBuilder<S> tpAll = LiteralArgumentBuilder.<S>literal("allium:tpall")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> tpAll(platform, teleports, ctx.getSource(), null))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> tpAll(platform, teleports, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"))));
        NativeCommandTree.register(dispatcher, tpAll, "tpall");

        LiteralArgumentBuilder<S> tpaAll = LiteralArgumentBuilder.<S>literal("allium:tpaall")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> tpaAll(platform, teleports, modState, ctx.getSource(), null))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> tpaAll(platform, teleports, modState, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"))));
        NativeCommandTree.register(dispatcher, tpaAll, "tpaall");

        SuggestionProvider<S> worldNames = (ctx, builder) -> {
            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (String id : worlds(platform, ctx.getSource())) {
                String label = NativeRtp.label(id);
                if (label.toLowerCase(Locale.ROOT).startsWith(typed)) builder.suggest(label);
            }
            return builder.buildFuture();
        };
        LiteralArgumentBuilder<S> world = LiteralArgumentBuilder.<S>literal("allium:world")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> listWorlds(platform, ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("world", StringArgumentType.word())
                        .suggests(worldNames)
                        .executes(ctx -> world(platform, teleports, ctx.getSource(),
                                StringArgumentType.getString(ctx, "world"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .suggests(onlinePlayers)
                                .executes(ctx -> world(platform, teleports, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "world"),
                                        StringArgumentType.getString(ctx, "player")))));
        NativeCommandTree.register(dispatcher, world, "world");

        SuggestionProvider<S> knownNames = (ctx, builder) -> {
            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (String name : new NativePlayerInfo(platform.dataDirectory(ctx.getSource())).knownNames()) {
                if (name.toLowerCase(Locale.ROOT).startsWith(typed)) builder.suggest(name);
            }
            return builder.buildFuture();
        };
        LiteralArgumentBuilder<S> tpOffline = LiteralArgumentBuilder.<S>literal("allium:tpoffline")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownNames)
                        .executes(ctx -> tpOffline(platform, teleports, ctx.getSource(), StringArgumentType.getString(ctx, "player"))));
        NativeCommandTree.register(dispatcher, tpOffline, "tpoffline", "otp", "offlinetp", "tpoff");

        LiteralArgumentBuilder<S> warpInfo = LiteralArgumentBuilder.<S>literal("allium:warpinfo")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                        .suggests(warpNames)
                        .executes(ctx -> warpInfo(platform, ctx.getSource(), StringArgumentType.getString(ctx, "name"))));
        NativeCommandTree.register(dispatcher, warpInfo, "warpinfo");
    }

    /** Keep vanilla's permissions and parsing on both /teleport and its /tp redirect. */
    private static <S, P> void addFuzzyDestination(NativeCommandPolicy.Family family, NativePlatform<S, P> platform,
                                                   CommandNode<S> parent) {
        if (parent == null) return;
        CommandNode<S> destination = parent.getChild("destination");
        if (destination == null || destination.getCommand() == null) return;
        Command<S> original = destination.getCommand();
        parent.addChild(destination.createBuilder().executes(context -> {
            try {
                return original.run(context);
            } catch (CommandSyntaxException failure) {
                if (!family.enabled()) throw failure;
                String corrected = correctTeleportNames(platform, context);
                if (corrected == null) throw failure;
                return platform.runCommand(context.getSource(), corrected);
            }
        }).build());
    }

    private static <S, P> String correctTeleportNames(NativePlatform<S, P> platform, CommandContext<S> context) {
        String input = context.getInput();
        StringBuilder arguments = new StringBuilder();
        boolean changed = false;
        for (ParsedCommandNode<S> node : context.getNodes()) {
            String label = node.getNode().getName();
            if (!"targets".equals(label) && !"destination".equals(label)) continue;
            StringRange range = node.getRange();
            String value = range.get(input);
            if (PLAYER_NAME.matcher(value).matches()) {
                P match = findPlayerSilently(platform, context.getSource(), value);
                if (match != null && !value.equalsIgnoreCase(platform.name(match))) {
                    value = platform.name(match);
                    changed = true;
                }
            }
            arguments.append(' ').append(value);
        }
        return changed ? "teleport" + arguments : null;
    }

    // -- /tpo, /tpohere, /tpall ---------------------------------------------------------------------

    /** {@code /tpo <player>} moves the sender to the player; {@code /tpo <player> <target>} moves one player to another. */
    static <S, P> int tpo(NativePlatform<S, P> platform, TeleportRequests teleports, S source,
                          String moverName, String targetName) {
        P mover;
        if (moverName == null) {
            mover = requirePlayer(platform, source);
            if (mover == null) return 0;
        } else {
            mover = resolvePlayer(platform, source, moverName);
            if (mover == null) return 0;
        }
        P target = resolvePlayer(platform, source, targetName);
        if (target == null) return 0;
        return move(platform, teleports, source, mover, target);
    }

    /** Moves {@code mover} to {@code anchor}, whatever {@code /tptoggle} says, and tells both. */
    private static <S, P> int move(NativePlatform<S, P> platform, TeleportRequests teleports, S source, P mover, P anchor) {
        if (platform.id(mover).equals(platform.id(anchor))) {
            say(platform, source, "teleport.same-player", "{prefix} &cA player can't be teleported to themselves.");
            return 0;
        }
        if (!teleportWithBack(platform, teleports, source, mover, platform.positionOf(anchor))) {
            say(platform, source, "teleport.failed", "{prefix} &cThe teleport could not be completed.");
            return 0;
        }
        tell(platform, source, mover, "teleport.success", "{prefix} &aTeleported to &f{target}&a.",
                "{target}", platform.name(anchor));
        P sender = platform.playerOrNull(source);
        if (sender == null || !platform.id(sender).equals(platform.id(mover))) {
            String key = sender != null && platform.id(sender).equals(platform.id(anchor)) ? "teleport.here-success" : "teleport.moved";
            String fallback = key.equals("teleport.here-success")
                    ? "{prefix} &aTeleported &f{player} &ato you."
                    : "{prefix} &aTeleported &f{player} &ato &f{target}&a.";
            say(platform, source, key, fallback, "{player}", platform.name(mover), "{target}", platform.name(anchor));
        }
        return 1;
    }

    /** {@code /tpall [player]}: every other online player to the sender or the named player, bypassing {@code /tptoggle}. */
    static <S, P> int tpAll(NativePlatform<S, P> platform, TeleportRequests teleports, S source, String anchorName) {
        P anchor = anchorName == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, anchorName);
        if (anchor == null) return 0;
        UUID anchorId = platform.id(anchor);
        int moved = 0;
        for (P mover : new ArrayList<P>(platform.onlinePlayers(source))) {
            if (platform.id(mover).equals(anchorId)) continue;
            if (!teleportWithBack(platform, teleports, source, mover, platform.positionOf(anchor))) continue;
            tell(platform, source, mover, "teleport.success", "{prefix} &aTeleported to &f{target}&a.",
                    "{target}", platform.name(anchor));
            moved++;
        }
        if (moved == 0) {
            say(platform, source, "teleport.all-none", "{prefix} &7No other online players to teleport.");
            return 0;
        }
        say(platform, source, "teleport.all", "{prefix} &aTeleported &f{count} &aplayer(s) to &f{player}&a.",
                "{count}", Integer.toString(moved), "{player}", platform.name(anchor));
        return moved;
    }

    // -- /tpoffline ---------------------------------------------------------------------------------

    /**
     * {@code /tpoffline <player>}: to where an offline player last logged out, from the location Allium
     * saves on every quit. A player who is online is joined where they stand instead.
     */
    static <S, P> int tpOffline(NativePlatform<S, P> platform, TeleportRequests teleports, S source, String name) {
        P mover = requirePlayer(platform, source);
        if (mover == null) return 0;
        for (P online : platform.onlinePlayers(source)) {
            if (name.equalsIgnoreCase(platform.name(online))) return move(platform, teleports, source, mover, online);
        }
        NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
        UUID id = info.findKnownId(name);
        Homes.Position logout = id == null ? null : info.lastLocation(id);
        if (logout == null) {
            say(platform, source, "teleport.offline-unavailable", "{prefix} &cNo saved offline location is available for that player.");
            return 0;
        }
        if (!teleportWithBack(platform, teleports, source, mover, logout)) {
            say(platform, source, "teleport.failed", "{prefix} &cThe teleport could not be completed.");
            return 0;
        }
        say(platform, source, "teleport.offline-success", "{prefix} &aTeleported to &f{target}&a's last saved logout location.",
                "{target}", info.nameOf(id));
        return 1;
    }

    // -- /tpaall ------------------------------------------------------------------------------------

    /**
     * {@code /tpaall [player]}: a teleport-here request from the sender (or the named player) to every
     * other online player who accepts requests. Auto-accepting players come straight away; vanished
     * players, players who turned requests off and players ignoring the anchor are skipped.
     */
    static <S, P> int tpaAll(NativePlatform<S, P> platform, TeleportRequests teleports, NativeModeration.SessionState modState,
                             S source, String anchorName) {
        P anchor = anchorName == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, anchorName);
        if (anchor == null) return 0;
        UUID anchorId = platform.id(anchor);
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        int sent = 0;
        for (P recipient : new ArrayList<P>(platform.onlinePlayers(source))) {
            UUID recipientId = platform.id(recipient);
            if (recipientId.equals(anchorId) || modState.isVanished(recipientId)) continue;
            if (!settings.get(recipientId, NativeSettings.Toggle.TPA) || settings.isIgnoring(recipientId, anchorId)) continue;
            if (settings.get(recipientId, NativeSettings.Toggle.TP_AUTO)) {
                Homes.Position landing = platform.requestLanding(recipient, anchor);
                if (landing == null || !NativeCommands.moveRequest(platform, teleports, source, recipient, landing)) continue;
                tell(platform, source, recipient, "teleport.auto-accepted",
                        "{prefix} &aAutomatically accepted teleport request from &f{player}&a.", "{player}", platform.name(anchor));
                sent++;
                continue;
            }
            teleports.create(anchorId, recipientId, true);
            tell(platform, source, recipient, "teleport.here-received",
                    "{prefix} &f{player} &awants you to teleport to them. &f/tpaccept &aor &f/tpdeny", "{player}", platform.name(anchor));
            sent++;
        }
        if (sent == 0) {
            say(platform, source, "teleport.tpaall-none", "{prefix} &7No eligible online players were found for teleport requests.");
            return 0;
        }
        say(platform, source, "teleport.tpaall-sent",
                "{prefix} &aSent teleport-here requests for &f{target} &ato &f{count} &aplayer(s).",
                "{count}", Integer.toString(sent), "{target}", platform.name(anchor));
        return sent;
    }

    // -- /world -------------------------------------------------------------------------------------

    /** The loaded worlds; a loader that cannot list them still knows the sender's world and the spawn world. */
    static <S, P> Collection<String> worlds(NativePlatform<S, P> platform, S source) {
        Collection<String> ids = platform.worldIds(source);
        if (!ids.isEmpty()) return ids;
        Set<String> known = new LinkedHashSet<String>();
        Homes.Position spawn = platform.defaultSpawn(source);
        if (spawn != null) known.add(spawn.world);
        P player = platform.playerOrNull(source);
        Homes.Position here = player == null ? null : platform.positionOf(player);
        if (here != null) known.add(here.world);
        return known;
    }

    private static <S, P> int listWorlds(NativePlatform<S, P> platform, S source) {
        List<String> labels = new ArrayList<String>();
        for (String id : worlds(platform, source)) labels.add(NativeRtp.label(id));
        say(platform, source, "teleport.world-list", "{prefix} &fAvailable worlds: &d{worlds}",
                "{worlds}", labels.isEmpty() ? "(none)" : String.join(", ", labels));
        return 1;
    }

    static <S, P> int world(NativePlatform<S, P> platform, TeleportRequests teleports, S source,
                            String worldName, String playerName) {
        P mover = playerName == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, playerName);
        if (mover == null) return 0;
        String worldId = NativeRtp.matchWorld(worldName, worlds(platform, source));
        if (worldId == null) {
            say(platform, source, "error.world-not-found", "{prefix} &cWorld &f{world} &cnot found.", "{world}", worldName);
            return 0;
        }
        Homes.Position destination = spawnSpot(platform, source, worldId, platform.positionOf(mover));
        if (destination == null) {
            say(platform, source, "teleport.unsafe", "{prefix} &cNo safe destination was found.");
            return 0;
        }
        if (!teleportWithBack(platform, teleports, source, mover, destination)) {
            say(platform, source, "teleport.failed", "{prefix} &cThe teleport could not be completed.");
            return 0;
        }
        String label = NativeRtp.label(worldId);
        tell(platform, source, mover, "teleport.world-success", "{prefix} &aTeleported to world &f{world}&a.", "{world}", label);
        P sender = platform.playerOrNull(source);
        if (sender == null || !platform.id(sender).equals(platform.id(mover))) {
            say(platform, source, "teleport.world-moved", "{prefix} &aSent &f{player} &ato world &f{world}&a.",
                    "{player}", platform.name(mover), "{world}", label);
        }
        return 1;
    }

    /**
     * A safe spot at {@code worldId}'s spawn: the vanilla spawn of the spawn world, otherwise the
     * nearest safe column around the world's spawn column. Null when none is found.
     */
    static <S, P> Homes.Position spawnSpot(NativePlatform<S, P> platform, S source, String worldId, Homes.Position from) {
        Homes.Position spawn = platform.defaultSpawn(source);
        if (spawn != null && spawn.world.equals(worldId)) return spawn;
        int[] column = platform.worldSpawnColumn(source, worldId);
        NativeRtp.World world = platform.world(source, worldId);
        if (column == null || world == null) return null;
        float yaw = from == null ? 0F : from.yaw;
        return NativeRtp.safeSpotNear(world, column[0], column[1], WORLD_SPAWN_SEARCH_RADIUS, yaw);
    }

    // -- /warpinfo ----------------------------------------------------------------------------------

    private static <S, P> int warpInfo(NativePlatform<S, P> platform, S source, String name) {
        Homes.Position warp = new Warps(platform.dataDirectory(source)).find(name);
        if (warp == null) {
            say(platform, source, "warp.not-found", "{prefix} &cWarp &f{name} &cnot found.", "{name}", name.toLowerCase(Locale.ROOT));
            return 0;
        }
        say(platform, source, "warp.info",
                "{prefix} &6Warp &e{name}&6: &f{world} &7(&f{x}, {y}, {z}&7), facing &f{yaw}&7/&f{pitch}&7, permission &f{permission}",
                "{name}", name.toLowerCase(Locale.ROOT), "{world}", NativeRtp.label(warp.world),
                "{x}", oneDecimal(warp.x), "{y}", oneDecimal(warp.y), "{z}", oneDecimal(warp.z),
                "{yaw}", oneDecimal(warp.yaw), "{pitch}", oneDecimal(warp.pitch),
                "{permission}", platform.config(source).message("info.none", "&7none").text);
        return 1;
    }

    private static String oneDecimal(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
