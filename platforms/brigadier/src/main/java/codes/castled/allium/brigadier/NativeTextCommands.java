package codes.castled.allium.brigadier;

import codes.castled.allium.condition.Condition;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.NativeTextPages.BroadcastState;
import codes.castled.allium.portable.NativeYaml;
import codes.castled.allium.portable.PlayerNameSearch;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * Shared Brigadier text page commands for native Fabric (1.14–26.3) and NeoForge (1.20.2–26.3):
 * {@code /info}, {@code /rules}, {@code /motd}, {@code /customtext}, {@code /inform}, and
 * {@code /broadcasts}.
 */
public final class NativeTextCommands {
    private NativeTextCommands() {}

    static boolean canReceiveBroadcasts(UUID player) {
        return NativePermissions.has(player, "allium.broadcasts.receive", true);
    }

    public static <S, P> void tick(NativePlatform<S, P> platform, S console, BroadcastState broadcastState,
                                   NativePlayerInfo.SessionState players, NativeModeration.SessionState moderation) {
        tick(platform, console, broadcastState, players, moderation, System.nanoTime());
    }

    static <S, P> void tick(NativePlatform<S, P> platform, S console, BroadcastState broadcastState,
                           NativePlayerInfo.SessionState players, NativeModeration.SessionState moderation, long nowNanos) {
        NativeYaml config = platform.config(console).raw();
        if (!broadcastState.due(platform.serverHandle(console), config, nowNanos)) return;

        BroadcastAudience<S, P> audience = new BroadcastAudience<>(platform, console, players, moderation);
        if (audience.visible < BroadcastState.minimumPlayers(config)) return;

        NativeTextPages pages = new NativeTextPages(platform.dataDirectory(console));
        NativeTextPages.Document doc = pages.read("broadcasts.txt", null);
        if (doc == null) return;
        String section = broadcastState.next(config, doc.nonEmptyPrimarySections());
        if (section != null) audience.send(doc.section(section), broadcastState.condition(config, section), config, true);
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       BroadcastState broadcastState, NativePlayerInfo.SessionState players,
                                       NativeModeration.SessionState moderation,
                                       SuggestionProvider<S> onlinePlayers) {
        registerPageCommand(dispatcher, platform, "info", "info.txt", "info");
        registerPageCommand(dispatcher, platform, "rules", "rules.txt", "rules");
        registerPageCommand(dispatcher, platform, "motd", "motd.txt", "motd");
        registerPageCommand(dispatcher, platform, "customtext", "custom.txt", "customtext", "ctext");

        SuggestionProvider<S> infoSections = (ctx, builder) -> {
            String targetName = null;
            try {
                targetName = StringArgumentType.getString(ctx, "player");
            } catch (IllegalArgumentException ignored) {
            }
            NativeTextPages pages = new NativeTextPages(platform.dataDirectory(ctx.getSource()));
            NativeTextPages.Document doc = pages.read("info.txt", targetName);
            suggestSections(doc, builder.getRemaining(), builder);
            return builder.buildFuture();
        };

        LiteralArgumentBuilder<S> inform = LiteralArgumentBuilder.<S>literal("allium:inform")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> executeInform(platform, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), null, 1))
                        .then(RequiredArgumentBuilder.<S, String>argument("sectionOrPage", StringArgumentType.word())
                                .suggests(infoSections)
                                .executes(ctx -> executeInform(platform, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player"),
                                        StringArgumentType.getString(ctx, "sectionOrPage"), 1))
                                .then(RequiredArgumentBuilder.<S, Integer>argument("page", IntegerArgumentType.integer(1))
                                        .executes(ctx -> executeInform(platform, ctx.getSource(),
                                                StringArgumentType.getString(ctx, "player"),
                                                StringArgumentType.getString(ctx, "sectionOrPage"),
                                                IntegerArgumentType.getInteger(ctx, "page"))))));
        registerAliases(dispatcher, inform, "inform");

        SuggestionProvider<S> broadcastSections = (ctx, builder) -> {
            NativeTextPages pages = new NativeTextPages(platform.dataDirectory(ctx.getSource()));
            NativeTextPages.Document doc = pages.read("broadcasts.txt", null);
            suggestSections(doc, builder.getRemaining(), builder);
            return builder.buildFuture();
        };

        LiteralArgumentBuilder<S> broadcasts = LiteralArgumentBuilder.<S>literal("allium:broadcasts")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> listBroadcasts(platform, ctx.getSource()))
                .then(LiteralArgumentBuilder.<S>literal("next")
                        .executes(ctx -> sendBroadcast(platform, ctx.getSource(), broadcastState, players, moderation, null)))
                .then(LiteralArgumentBuilder.<S>literal("send")
                        .then(RequiredArgumentBuilder.<S, String>argument("section", StringArgumentType.word())
                                .suggests(broadcastSections)
                                .executes(ctx -> sendBroadcast(platform, ctx.getSource(), broadcastState, players, moderation,
                                        StringArgumentType.getString(ctx, "section")))));
        registerAliases(dispatcher, broadcasts, "broadcasts");
    }

    private static <S, P> void registerPageCommand(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                   String command, String filename, String... labels) {
        SuggestionProvider<S> sections = (ctx, builder) -> {
            P player = platform.playerOrNull(ctx.getSource());
            String viewer = player == null ? null : platform.name(player);
            NativeTextPages pages = new NativeTextPages(platform.dataDirectory(ctx.getSource()));
            suggestSections(pages.read(filename, viewer), builder.getRemaining(), builder);
            return builder.buildFuture();
        };

        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:" + command)
                .executes(ctx -> showPage(platform, ctx.getSource(), platform.playerOrNull(ctx.getSource()),
                        command, filename, null, 1, false))
                .then(RequiredArgumentBuilder.<S, String>argument("sectionOrPage", StringArgumentType.word())
                        .suggests(sections)
                        .executes(ctx -> showPage(platform, ctx.getSource(), platform.playerOrNull(ctx.getSource()),
                                command, filename, StringArgumentType.getString(ctx, "sectionOrPage"), 1, false))
                        .then(RequiredArgumentBuilder.<S, Integer>argument("page", IntegerArgumentType.integer(1))
                                .executes(ctx -> showPage(platform, ctx.getSource(), platform.playerOrNull(ctx.getSource()),
                                        command, filename, StringArgumentType.getString(ctx, "sectionOrPage"),
                                        IntegerArgumentType.getInteger(ctx, "page"), true))));
        registerAliases(dispatcher, root, labels);
    }

    private static <S, P> int executeInform(NativePlatform<S, P> platform, S source,
                                            String playerQuery, String sectionOrPage, int explicitPage) {
        P target = findOnline(platform, source, playerQuery);
        if (target == null) {
            say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", playerQuery);
            return 0;
        }
        return showPage(platform, source, target, "info", "info.txt", sectionOrPage, explicitPage, explicitPage > 1);
    }

    private static <S, P> int showPage(NativePlatform<S, P> platform, S sender, P viewer,
                                       String command, String filename, String sectionOrPage,
                                       int requestedPage, boolean explicitPageArg) {
        String viewerName = viewer == null ? null : platform.name(viewer);
        NativeTextPages pages = new NativeTextPages(platform.dataDirectory(sender));
        NativeTextPages.Document doc = pages.read(filename, viewerName);
        if (doc == null) {
            say(platform, sender, "customtext.failed", "{prefix} &f{file} &ccould not be read. Check the console.", "{file}", filename);
            return 0;
        }
        String section = sectionOrPage;
        int page = requestedPage;
        if (!explicitPageArg && section != null && section.matches("[0-9]{1,6}") && doc.section(section) == null) {
            page = Math.max(1, Integer.parseInt(section));
            section = null;
        }
        List<String> lines = section == null ? doc.index() : doc.section(section);
        if (lines == null || (section != null && lines.isEmpty())) {
            say(platform, sender, "customtext.missing", "{prefix} &cThere is no custom text called &f{section}&c.", "{section}", section);
            return 0;
        }
        if (lines.isEmpty()) {
            List<String> names = doc.primarySectionNames();
            String msg = names.isEmpty() ? filename + " has nothing to show yet."
                    : "Sections: " + String.join(", ", names);
            deliver(platform, sender, viewer, msg);
            return 1;
        }
        NativeTextPages.Page shown = NativeTextPages.paginate(lines, page);
        String displayName = resolveDisplayName(platform, sender, viewer);
        int online = platform.onlinePlayers(sender).size();
        int max = platform.maxPlayers(sender);
        String serverName = platform.serverName(sender);
        S context = viewer == null ? sender : platform.sourceOf(viewer);
        for (String raw : shown.lines) {
            String rendered = NativeTextPages.renderLine(platform.expandPlaceholders(context, raw),
                    viewerName, displayName, online, max, serverName);
            deliver(platform, sender, viewer, rendered);
        }
        if (shown.pages > 1) {
            String nextHint = shown.page < shown.pages
                    ? " - use /" + command + " " + (section == null ? "" : doc.primaryName(section) + " ") + (shown.page + 1)
                    : "";
            deliver(platform, sender, viewer, "Page " + shown.page + "/" + shown.pages + nextHint);
        }
        return 1;
    }

    private static <S, P> int listBroadcasts(NativePlatform<S, P> platform, S source) {
        NativeYaml config = platform.config(source).raw();
        NativeTextPages pages = new NativeTextPages(platform.dataDirectory(source));
        NativeTextPages.Document doc = pages.read("broadcasts.txt", null);
        List<String> names = doc == null ? java.util.Collections.<String>emptyList() : doc.nonEmptyPrimarySections();
        boolean enabled = BroadcastState.enabled(config);
        String state = platform.config(source).format(enabled ? "broadcasts.on" : "broadcasts.off", enabled ? "&aon" : "&coff");
        say(platform, source, "broadcasts.status",
                "{prefix} &7Timed broadcasts are {state}&7: every &f{interval}s&7, &f{order}&7, with at least &f{minimum} &7online. Broadcasts: &f{broadcasts}",
                "{state}", state, "{interval}", Long.toString(BroadcastState.intervalSeconds(config)),
                "{order}", BroadcastState.order(config).name().toLowerCase(Locale.ROOT),
                "{minimum}", Integer.toString(BroadcastState.minimumPlayers(config)),
                "{broadcasts}", names.isEmpty() ? "(none)" : String.join(", ", names));
        return 1;
    }

    private static <S, P> int sendBroadcast(NativePlatform<S, P> platform, S source, BroadcastState state,
                                            NativePlayerInfo.SessionState players, NativeModeration.SessionState moderation,
                                            String requested) {
        NativeTextPages pages = new NativeTextPages(platform.dataDirectory(source));
        NativeTextPages.Document doc = pages.read("broadcasts.txt", null);
        if (doc == null) {
            say(platform, source, "customtext.failed", "{prefix} &f{file} &ccould not be read. Check the console.", "{file}", "broadcasts.txt");
            return 0;
        }
        NativeYaml config = platform.config(source).raw();
        String name = requested == null ? state.next(config, doc.nonEmptyPrimarySections()) : doc.primaryName(requested);
        if (name == null && requested != null) {
            say(platform, source, "broadcasts.unknown", "{prefix} &cThere is no broadcast called &f{name}&c.", "{name}", requested);
            return 0;
        }
        List<String> lines = name == null ? null : doc.section(name);
        if (lines == null || lines.isEmpty()) {
            say(platform, source, "customtext.empty", "{prefix} &f{file} &7has nothing to show yet.",
                    "{file}", name == null ? "broadcasts.txt" : name);
            return 0;
        }
        new BroadcastAudience<>(platform, source, players, moderation).send(lines, state.condition(config, name), config, false);
        say(platform, source, "broadcasts.sent", "{prefix} &aSent the broadcast &f{name}&a.", "{name}", name);
        return 1;
    }

    private static final class BroadcastAudience<S, P> {
        private final NativePlatform<S, P> platform;
        private final S source;
        private final NativePlayerInfo.SessionState players;
        private final NativeModeration.SessionState moderation;
        private final List<P> online;
        private final int visible;

        BroadcastAudience(NativePlatform<S, P> platform, S source, NativePlayerInfo.SessionState players,
                          NativeModeration.SessionState moderation) {
            this.platform = platform;
            this.source = source;
            this.players = players;
            this.moderation = moderation;
            this.online = new ArrayList<>(platform.onlinePlayers(source));
            int count = 0;
            for (P player : online) {
                if (!moderation.isVanished(platform.id(player))) count++;
            }
            this.visible = count;
        }

        void send(List<String> lines, Condition condition, NativeYaml config, boolean timed) {
            boolean optOut = timed && config.getBoolean("modules.preferences", true);
            NativeSettings.BroadcastPreferences preferences = optOut ? new NativeSettings(platform.dataDirectory(source))
                    .broadcasts(config.getBoolean("preferences.defaults.receive-broadcasts", true)).orElse(null) : null;
            int maximum = platform.maxPlayers(source);
            String server = platform.serverName(source);
            for (P player : online) {
                UUID id = platform.id(player);
                if (!canReceiveBroadcasts(id) || optOut && (preferences == null || !preferences.enabled(id).orElse(false))) continue;
                if (condition != Condition.ALWAYS && !condition.test(new NativeConditionContext<>(platform, player, id, players, moderation))) continue;
                String name = platform.name(player);
                String displayName = resolveDisplayName(platform, source, player);
                int playerCount = NativePermissions.has(id, "allium.vanish.see", platform.isGamemasterPlayer(player))
                        ? online.size() : visible;
                S context = platform.sourceOf(player);
                for (String line : lines) {
                    platform.send(player, NativeTextPages.renderLine(platform.expandPlaceholders(context, line),
                            name, displayName, playerCount, maximum, server));
                }
            }
            S console = platform.consoleSource(source);
            if (console != null) {
                for (String line : lines) {
                    platform.reply(console, NativeTextPages.renderLine(platform.expandPlaceholders(console, line),
                            "Console", "Console", online.size(), maximum, server));
                }
            }
        }
    }

    private static <S, P> String resolveDisplayName(NativePlatform<S, P> platform, S source, P viewer) {
        if (viewer == null) return "Console";
        String real = platform.name(viewer);
        String nick = new NativePlayerInfo(platform.dataDirectory(source)).nicknameOf(platform.id(viewer));
        return nick != null ? NativePlayerInfo.translateColorCodes(nick) : real;
    }

    private static <S, P> void deliver(NativePlatform<S, P> platform, S sender, P viewer, String line) {
        P senderPlayer = platform.playerOrNull(sender);
        if (viewer != null && (senderPlayer == null || !platform.id(senderPlayer).equals(platform.id(viewer)))) {
            platform.send(viewer, line);
        } else {
            platform.reply(sender, line);
        }
    }

    private static void suggestSections(NativeTextPages.Document doc, String remaining,
                                        com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        if (doc == null) return;
        String lower = remaining == null ? "" : remaining.toLowerCase(Locale.ROOT);
        for (String name : doc.sectionNames()) {
            if (name.toLowerCase(Locale.ROOT).startsWith(lower)) {
                builder.suggest(name);
            }
        }
    }

    private static <S, P> P findOnline(NativePlatform<S, P> platform, S source, String query) {
        if (query == null || query.isEmpty()) return null;
        Collection<P> online = platform.onlinePlayers(source);
        for (P p : online) {
            if (query.equalsIgnoreCase(platform.name(p))) return p;
        }
        List<P> ranked = PlayerNameSearch.rankedMatches(online, query,
                p -> true, platform::id, platform::name, platform::name);
        return ranked.isEmpty() ? null : ranked.get(0);
    }

    private static <S> void registerAliases(CommandDispatcher<S> dispatcher, LiteralArgumentBuilder<S> root,
                                            String... labels) {
        NativeCommandTree.register(dispatcher, root, labels);
    }
}
