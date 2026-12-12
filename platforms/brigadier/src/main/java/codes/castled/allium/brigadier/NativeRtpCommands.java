package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeEconomyBackend;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativeRtp;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.PlayerNameSearch;
import codes.castled.allium.portable.TeleportRequests;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Random teleport on native Fabric and NeoForge: {@code /rtp [location] [player]} ({@code /tpr},
 * {@code /tprandom}), {@code /rtp list}, {@code /rtp info [location]}, {@code /rtp portal ...} and
 * {@code /settpr}, over {@code rtp.yml}. Operators (permission level 2) send other players, manage
 * portals and edit locations; everyone else may random teleport themselves and use portals.
 */
public final class NativeRtpCommands {
    private static final List<String> PORTAL_ACTIONS = Arrays.asList("pos1", "pos2", "create", "remove", "list");
    private static final List<String> SET_KEYS = Arrays.asList("center", "minrange", "maxrange", "shape", "miny",
            "maxy", "world", "remove");
    private static long lastTickFailure;

    private NativeRtpCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       NativeRtpRuntime rtp, TeleportRequests teleports,
                                       NativeModeration.SessionState modState, SuggestionProvider<S> onlinePlayers) {
        if (!platform.supportsRtp()) return;
        SuggestionProvider<S> destinations = (ctx, builder) ->
                suggest(builder, rtp.destinations(host(platform, ctx.getSource(), teleports, modState)));
        SuggestionProvider<S> portals = (ctx, builder) ->
                suggest(builder, rtp.portalNames(host(platform, ctx.getSource(), teleports, modState)));

        LiteralArgumentBuilder<S> portal = LiteralArgumentBuilder.<S>literal("portal")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> usage(platform, ctx.getSource(), "/rtp portal <pos1|pos2|create|remove|list>"))
                .then(LiteralArgumentBuilder.<S>literal("pos1")
                        .executes(ctx -> mark(platform, ctx.getSource(), rtp, teleports, modState, true)))
                .then(LiteralArgumentBuilder.<S>literal("pos2")
                        .executes(ctx -> mark(platform, ctx.getSource(), rtp, teleports, modState, false)))
                .then(LiteralArgumentBuilder.<S>literal("create")
                        .executes(ctx -> usage(platform, ctx.getSource(), "/rtp portal create <name> [location]"))
                        .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                                .executes(ctx -> createPortal(platform, ctx.getSource(), rtp, teleports, modState,
                                        StringArgumentType.getString(ctx, "name"), null))
                                .then(RequiredArgumentBuilder.<S, String>argument("location", StringArgumentType.word())
                                        .suggests(destinations)
                                        .executes(ctx -> createPortal(platform, ctx.getSource(), rtp, teleports, modState,
                                                StringArgumentType.getString(ctx, "name"),
                                                StringArgumentType.getString(ctx, "location"))))))
                .then(removePortal(platform, rtp, teleports, modState, portals, "remove"))
                .then(removePortal(platform, rtp, teleports, modState, portals, "delete"))
                .then(LiteralArgumentBuilder.<S>literal("list")
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            rtp.listPortals(host(platform, source, teleports, modState), reply(platform, source));
                            return 1;
                        }));

        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:rtp")
                .executes(ctx -> random(platform, ctx.getSource(), rtp, teleports, modState, null, null))
                .then(LiteralArgumentBuilder.<S>literal("list")
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            rtp.list(host(platform, source, teleports, modState), reply(platform, source));
                            return 1;
                        }))
                .then(LiteralArgumentBuilder.<S>literal("info")
                        .executes(ctx -> info(platform, ctx.getSource(), rtp, teleports, modState, null))
                        .then(RequiredArgumentBuilder.<S, String>argument("location", StringArgumentType.word())
                                .suggests(destinations)
                                .executes(ctx -> info(platform, ctx.getSource(), rtp, teleports, modState,
                                        StringArgumentType.getString(ctx, "location")))))
                .then(portal)
                .then(RequiredArgumentBuilder.<S, String>argument("location", StringArgumentType.word())
                        .suggests(destinations)
                        .executes(ctx -> random(platform, ctx.getSource(), rtp, teleports, modState,
                                StringArgumentType.getString(ctx, "location"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .requires(platform.gamemasterRequirement())
                                .suggests(onlinePlayers)
                                .executes(ctx -> random(platform, ctx.getSource(), rtp, teleports, modState,
                                        StringArgumentType.getString(ctx, "location"),
                                        StringArgumentType.getString(ctx, "player")))));
        registerAliases(dispatcher, root, "rtp", "tpr", "tprandom");

        SuggestionProvider<S> setKeys = (ctx, builder) -> suggest(builder, SET_KEYS);
        LiteralArgumentBuilder<S> setTpr = LiteralArgumentBuilder.<S>literal("allium:settpr")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> usage(platform, ctx.getSource(),
                        "/settpr <location> <center|minrange|maxrange|shape|miny|maxy|world|remove> [value]"))
                .then(RequiredArgumentBuilder.<S, String>argument("location", StringArgumentType.word())
                        .suggests(destinations)
                        .then(RequiredArgumentBuilder.<S, String>argument("setting", StringArgumentType.word())
                                .suggests(setKeys)
                                .executes(ctx -> set(platform, ctx.getSource(), rtp, teleports, modState,
                                        StringArgumentType.getString(ctx, "location"),
                                        StringArgumentType.getString(ctx, "setting"), null))
                                .then(RequiredArgumentBuilder.<S, String>argument("value", StringArgumentType.word())
                                        .executes(ctx -> set(platform, ctx.getSource(), rtp, teleports, modState,
                                                StringArgumentType.getString(ctx, "location"),
                                                StringArgumentType.getString(ctx, "setting"),
                                                StringArgumentType.getString(ctx, "value"))))));
        registerAliases(dispatcher, setTpr, "settpr", "settprandom");
    }

    /** One server tick of random teleports: portals and searches. Never throws into the server tick. */
    public static <S, P> void tick(NativePlatform<S, P> platform, S source, NativeRtpRuntime rtp,
                                   TeleportRequests teleports, NativeModeration.SessionState modState) {
        if (!platform.supportsRtp()) return;
        try {
            rtp.tick(host(platform, source, teleports, modState), platform.onlinePlayers(source));
        } catch (RuntimeException failure) {
            long now = System.currentTimeMillis();
            if (now - lastTickFailure > 60000L) {
                lastTickFailure = now;
                System.err.println("[Allium] Random teleport tick failed: " + failure);
                failure.printStackTrace();
            }
        }
    }

    /** {@code player} left the server. */
    public static <S, P> void quit(NativePlatform<S, P> platform, S source, NativeRtpRuntime rtp,
                                   TeleportRequests teleports, NativeModeration.SessionState modState, P player) {
        if (!platform.supportsRtp() || player == null) return;
        rtp.quit(host(platform, source, teleports, modState), platform.id(player));
    }

    // -- Commands --------------------------------------------------------------------------------

    private static <S, P> int random(NativePlatform<S, P> platform, S source, NativeRtpRuntime rtp,
                                     TeleportRequests teleports, NativeModeration.SessionState modState,
                                     String location, String targetName) {
        NativeRtpRuntime.Host<P> host = host(platform, source, teleports, modState);
        P self = platform.playerOrNull(source);
        P target;
        if (targetName == null) {
            if (self == null) {
                platform.reply(source, platform.config(source)
                        .format("error.player-only", "{prefix} &cThis command can only be used by players."));
                return 0;
            }
            target = self;
        } else {
            target = findOnline(platform, source, targetName);
            if (target == null) {
                NativeMessages.say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", targetName);
                return 0;
            }
        }
        boolean asSelf = self != null && platform.id(self).equals(platform.id(target));
        return rtp.request(host, target, location, reply(platform, source), asSelf) ? 1 : 0;
    }

    private static <S, P> int info(NativePlatform<S, P> platform, S source, NativeRtpRuntime rtp,
                                   TeleportRequests teleports, NativeModeration.SessionState modState, String location) {
        P self = platform.playerOrNull(source);
        String world = self != null ? platform.positionOf(self).world : "minecraft:overworld";
        rtp.info(host(platform, source, teleports, modState), reply(platform, source), location, world);
        return 1;
    }

    private static <S, P> int mark(NativePlatform<S, P> platform, S source, NativeRtpRuntime rtp,
                                   TeleportRequests teleports, NativeModeration.SessionState modState, boolean first) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeRtpRuntime.Mark corner = rtp.mark(host(platform, source, teleports, modState), player, first,
                platform.targetBlock(player, NativeRtpRuntime.REACH));
        try {
            platform.showMarker(player, corner.x, corner.y, corner.z);
        } catch (RuntimeException | LinkageError ignored) {
            // The marker is only a hint.
        }
        return 1;
    }

    private static <S, P> int createPortal(NativePlatform<S, P> platform, S source, NativeRtpRuntime rtp,
                                           TeleportRequests teleports, NativeModeration.SessionState modState,
                                           String name, String location) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        return rtp.createPortal(host(platform, source, teleports, modState), player, name, location) ? 1 : 0;
    }

    private static <S, P> LiteralArgumentBuilder<S> removePortal(NativePlatform<S, P> platform, NativeRtpRuntime rtp,
                                                                 TeleportRequests teleports,
                                                                 NativeModeration.SessionState modState,
                                                                 SuggestionProvider<S> portals, String label) {
        return LiteralArgumentBuilder.<S>literal(label)
                .executes(ctx -> usage(platform, ctx.getSource(), "/rtp portal remove <name>"))
                .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                        .suggests(portals)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            return rtp.removePortal(host(platform, source, teleports, modState), reply(platform, source),
                                    StringArgumentType.getString(ctx, "name")) ? 1 : 0;
                        }));
    }

    private static <S, P> int set(NativePlatform<S, P> platform, S source, NativeRtpRuntime rtp,
                                  TeleportRequests teleports, NativeModeration.SessionState modState,
                                  String location, String key, String value) {
        P self = platform.playerOrNull(source);
        Homes.Position here = self == null ? null : platform.positionOf(self);
        return rtp.set(host(platform, source, teleports, modState), reply(platform, source), here, location, key, value)
                ? 1 : 0;
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source, String usage) {
        NativeMessages.say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", usage);
        return 0;
    }

    // -- The loader as the random teleport sees it -----------------------------------------------

    static <S, P> NativeRtpRuntime.Host<P> host(NativePlatform<S, P> platform, S source, TeleportRequests teleports,
                                               NativeModeration.SessionState modState) {
        return new PlatformHost<S, P>(platform, source, teleports, modState);
    }

    private static final class PlatformHost<S, P> implements NativeRtpRuntime.Host<P> {
        private final NativePlatform<S, P> platform;
        private final S source;
        private final TeleportRequests teleports;
        private final NativeModeration.SessionState modState;

        PlatformHost(NativePlatform<S, P> platform, S source, TeleportRequests teleports,
                     NativeModeration.SessionState modState) {
            this.platform = platform;
            this.source = source;
            this.teleports = teleports;
            this.modState = modState;
        }

        @Override
        public UUID id(P player) {
            return platform.id(player);
        }

        @Override
        public String name(P player) {
            return platform.name(player);
        }

        @Override
        public Homes.Position position(P player) {
            return platform.positionOf(player);
        }

        @Override
        public Collection<String> worldIds() {
            return platform.worldIds(source);
        }

        @Override
        public NativeRtp.World world(String id) {
            return platform.world(source, id);
        }

        @Override
        public boolean teleport(P player, Homes.Position destination) {
            Homes.Position previous = platform.positionOf(player);
            if (!platform.teleport(source, player, destination)) return false;
            if (teleports != null) teleports.recordBack(platform.id(player), previous);
            return true;
        }

        @Override
        public boolean isStaff(P player) {
            return platform.isGamemasterPlayer(player);
        }

        @Override
        public boolean mayTravel(P player) {
            UUID id = platform.id(player);
            if (modState != null && modState.isFrozen(id)) return false;
            try {
                return new NativeModeration(platform.dataDirectory(source)).activeJail(id, System.currentTimeMillis()) == null;
            } catch (RuntimeException unreadable) {
                return true;
            }
        }

        @Override
        public void tell(P player, NativeConfig.Message message) {
            platform.tell(player, message);
        }

        @Override
        public NativeConfig config() {
            return platform.config(source);
        }

        @Override
        public NativeEconomyBackend economy() {
            try {
                return platform.economyBackend(source);
            } catch (RuntimeException | LinkageError unavailable) {
                return null;
            }
        }

        @Override
        public Path dataDirectory() {
            return platform.dataDirectory(source);
        }
    }

    private static <S, P> NativeRtpRuntime.Reply reply(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        return message -> {
            if (player != null) platform.tell(player, message);
            else if (message.text != null && !message.text.isEmpty()) platform.reply(source, message.text);
        };
    }

    // -- Helpers ---------------------------------------------------------------------------------

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggest(
            SuggestionsBuilder builder, List<String> values) {
        String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
        for (String value : values) {
            if (value.toLowerCase(Locale.ROOT).startsWith(remaining)) builder.suggest(value);
        }
        return builder.buildFuture();
    }

    private static <S, P> P requirePlayer(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        if (player == null) {
            platform.reply(source, platform.config(source)
                    .format("error.player-only", "{prefix} &cThis command can only be used by players."));
        }
        return player;
    }

    private static <S, P> P findOnline(NativePlatform<S, P> platform, S source, String query) {
        Collection<P> online = platform.onlinePlayers(source);
        for (P player : online) {
            if (query.equalsIgnoreCase(platform.name(player))) return player;
        }
        List<P> ranked = PlayerNameSearch.rankedMatches(online, query, p -> true, platform::id, platform::name,
                platform::name);
        return ranked.isEmpty() ? null : ranked.get(0);
    }

    private static <S> void registerAliases(CommandDispatcher<S> dispatcher, LiteralArgumentBuilder<S> root,
                                            String... labels) {
        NativeCommandTree.register(dispatcher, root, labels);
    }
}
