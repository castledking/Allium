package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtp;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.lang.management.ManagementFactory;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeMessages.line;
import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.text;

/**
 * Server and staff information on native Fabric and NeoForge: {@code /gc} (uptime, TPS, memory,
 * disk, players and worlds), {@code /mutes}, {@code /broadcastworld} and the player's
 * {@code /compass}.
 */
public final class NativeServerCommands {
    private static final String[] DIRECTIONS = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};

    private NativeServerCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       NativeModeration.SessionState modState) {
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:gc")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> gc(platform, modState, ctx.getSource())), "gc", "uptime", "lag", "tps", "mem", "memory");

        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:mutes")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> mutes(platform, ctx.getSource())), "mutes", "mutelist");

        SuggestionProvider<S> worldNames = (ctx, builder) -> {
            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (String id : NativeTravelCommands.worlds(platform, ctx.getSource())) {
                String label = NativeRtp.label(id);
                if (label.toLowerCase(Locale.ROOT).startsWith(typed)) builder.suggest(label);
            }
            return builder.buildFuture();
        };
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:broadcastworld")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("world", StringArgumentType.word())
                        .suggests(worldNames)
                        .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                                .executes(ctx -> broadcastWorld(platform, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "world"),
                                        StringArgumentType.getString(ctx, "message"))))),
                "broadcastworld", "bcw", "bcastw", "shoutworld");

        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:compass")
                .executes(ctx -> compass(platform, ctx.getSource())), "compass", "direction");
    }

    // -- /gc ----------------------------------------------------------------------------------------

    private static <S, P> int gc(NativePlatform<S, P> platform, NativeModeration.SessionState modState, S source) {
        Runtime runtime = Runtime.getRuntime();
        long mb = 1024L * 1024L;
        Double tps = platform.ticksPerSecond(source);
        say(platform, source, "utility.gc.runtime", "{prefix} &7Runtime uptime: &f{uptime}&7, TPS: &f{tps}",
                "{uptime}", NativePlayerInfo.formatDuration(ManagementFactory.getRuntimeMXBean().getUptime()),
                "{tps}", tps == null ? "N/A" : String.format(Locale.ROOT, "%.2f", tps));
        String disk = disk(platform.dataDirectory(source));
        say(platform, source, "utility.gc.memory",
                "{prefix} &7Memory: &f{used} MB &7used / &f{allocated} MB &7allocated / &f{max} MB &7max{disk}",
                "{used}", Long.toString((runtime.totalMemory() - runtime.freeMemory()) / mb),
                "{allocated}", Long.toString(runtime.totalMemory() / mb), "{max}", Long.toString(runtime.maxMemory() / mb),
                "{disk}", disk == null ? "" : text(platform, source, "utility.gc.disk", "&7, Disk free: &f{disk}", "{disk}", disk));
        boolean seesVanished = platform.isGamemaster(source);
        int online = 0;
        for (P player : platform.onlinePlayers(source)) {
            if (seesVanished || !modState.isVanished(platform.id(player))) online++;
        }
        Collection<String> worlds = NativeTravelCommands.worlds(platform, source);
        say(platform, source, "utility.gc.players", "{prefix} &7Players: &f{online}/{max}&7, Worlds (&f{worlds}&7):",
                "{online}", Integer.toString(online), "{max}", Integer.toString(platform.maxPlayers(source)),
                "{worlds}", Integer.toString(worlds.size()));
        for (String id : worlds) {
            int[] load = platform.worldLoad(source, id);
            line(platform, source, text(platform, source, "utility.gc.world",
                    "&7  - &f{world}&7: &f{chunks} &7chunks, &f{entities} &7entities{paused}",
                    "{world}", NativeRtp.label(id), "{chunks}", load == null ? "?" : Integer.toString(load[0]),
                    "{entities}", load == null ? "?" : Integer.toString(load[1]), "{paused}", ""));
        }
        return 1;
    }

    /** "free/total GB" of the disk holding Allium's data, or null when it cannot be read. */
    static String disk(Path folder) {
        try {
            Path root = Files.exists(folder) ? folder : folder.toAbsolutePath().getRoot();
            if (root == null) return null;
            FileStore store = Files.getFileStore(root);
            double gb = 1024D * 1024D * 1024D;
            return String.format(Locale.ROOT, "%.1f/%.1f GB", store.getUsableSpace() / gb, store.getTotalSpace() / gb);
        } catch (Exception unreadable) {
            return null;
        }
    }

    // -- /mutes -------------------------------------------------------------------------------------

    private static <S, P> int mutes(NativePlatform<S, P> platform, S source) {
        long now = System.currentTimeMillis();
        List<NativeModeration.MuteRecord> mutes = new NativeModeration(platform.dataDirectory(source)).activeMutes(now);
        if (mutes.isEmpty()) {
            say(platform, source, "moderation.mutes-empty", "{prefix} &7There are no active mutes.");
            return 1;
        }
        say(platform, source, "moderation.mutes-header", "{prefix} &fActive mutes &7({count}):",
                "{count}", Integer.toString(mutes.size()));
        for (NativeModeration.MuteRecord mute : mutes) {
            String remaining = mute.isPermanent() ? "permanent" : NativePlayerInfo.formatDuration(mute.remainingMillis(now));
            line(platform, source, text(platform, source, "moderation.mutes-entry",
                    "&7- &f{player} &7(&e{remaining}&7, by &f{actor}&7): &f{reason}",
                    "{player}", mute.playerName, "{remaining}", remaining, "{actor}", mute.actor, "{reason}", mute.reason));
        }
        return mutes.size();
    }

    // -- /broadcastworld ----------------------------------------------------------------------------

    private static <S, P> int broadcastWorld(NativePlatform<S, P> platform, S source, String worldName, String message) {
        String worldId = NativeRtp.matchWorld(worldName, NativeTravelCommands.worlds(platform, source));
        if (worldId == null) {
            say(platform, source, "error.world-not-found", "{prefix} &cWorld &f{world} &cnot found.", "{world}", worldName);
            return 0;
        }
        String line = text(platform, source, "chat.broadcast", "&4[Broadcast] &c{message}", "{message}", message);
        int reached = 0;
        for (P player : platform.onlinePlayers(source)) {
            Homes.Position at = platform.positionOf(player);
            if (at == null || !worldId.equals(at.world)) continue;
            platform.send(player, line);
            reached++;
        }
        if (platform.playerOrNull(source) == null) platform.reply(source, line.replaceAll("§.", ""));
        return reached;
    }

    // -- /compass -----------------------------------------------------------------------------------

    private static <S, P> int compass(NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        Homes.Position at = platform.positionOf(player);
        if (at == null) {
            say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
            return 0;
        }
        int bearing = bearing(at.yaw);
        String key = DIRECTIONS[direction(bearing)];
        String direction = text(platform, source, "utility.compass-direction." + key, "&f" + key);
        say(platform, source, "utility.compass-bearing", "{prefix} &aYou are facing {direction} &7({degrees} degrees)&a.",
                "{direction}", direction, "{degrees}", Integer.toString(bearing));
        return 1;
    }

    /** Degrees clockwise from north: Minecraft's yaw 180 faces north, -90 east, 0 south and 90 west. */
    static int bearing(float yaw) {
        int value = (Math.round(yaw) + 180) % 360;
        return value < 0 ? value + 360 : value;
    }

    /** One of the eight 45-degree sectors, north first, each centred on its direction. */
    static int direction(int bearing) {
        int sector = Math.round(bearing / 45F) % 8;
        return sector < 0 ? sector + 8 : sector;
    }
}
