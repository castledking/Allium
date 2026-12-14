package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeEconomyBackend;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.PlayerNameSearch;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * Shared Brigadier player-info, mail, AFK, nickname, playtime, and near commands for native
 * Fabric (1.14–26.3) and NeoForge (1.20.2–26.3):
 * {@code /mail}, {@code /seen}, {@code /whois}, {@code /playtime}, {@code /afk},
 * {@code /nick}, {@code /realname}, and {@code /near}.
 */
public final class NativeInfoCommands {
    private static final int DEFAULT_NEAR_RADIUS = 200;
    private static final int MAX_NEAR_RADIUS = 1000;

    private static final class ResolvedPlayer<P> {
        final UUID id;
        final String name;
        final P online;

        ResolvedPlayer(UUID id, String name, P online) {
            this.id = id;
            this.name = name;
            this.online = online;
        }
    }

    private static final class NearEntry {
        final String name;
        final int distance;

        NearEntry(String name, int distance) {
            this.name = name;
            this.distance = distance;
        }
    }

    private NativeInfoCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       NativePlayerInfo.SessionState sessions,
                                       SuggestionProvider<S> onlinePlayers) {
        register(dispatcher, platform, sessions, new NativeModeration.SessionState(), onlinePlayers);
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       NativePlayerInfo.SessionState sessions,
                                       NativeModeration.SessionState modState,
                                       SuggestionProvider<S> onlinePlayers) {
        SuggestionProvider<S> knownPlayers = (ctx, builder) -> {
            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
            Set<String> names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            boolean canSeeVanished = platform.isGamemaster(ctx.getSource());
            for (P online : platform.onlinePlayers(ctx.getSource())) {
                if (!canSeeVanished && modState.isVanished(platform.id(online))) continue;
                String n = platform.name(online);
                if (n != null) names.add(n);
            }
            names.addAll(new NativePlayerInfo(platform.dataDirectory(ctx.getSource())).knownNames());
            for (String n : names) {
                if (n.toLowerCase(Locale.ROOT).startsWith(rem)) builder.suggest(n);
            }
            return builder.buildFuture();
        };

        registerMail(dispatcher, platform, sessions, knownPlayers);
        registerSeen(dispatcher, platform, sessions, knownPlayers);
        registerWhois(dispatcher, platform, sessions, knownPlayers);
        registerPlaytime(dispatcher, platform, sessions, knownPlayers);
        registerAfk(dispatcher, platform, sessions, modState);
        registerNickAndRealname(dispatcher, platform, sessions, onlinePlayers);
        registerNear(dispatcher, platform, sessions, modState);
    }

    // ==================== /mail ====================

    private static <S, P> void registerMail(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                            NativePlayerInfo.SessionState sessions,
                                            SuggestionProvider<S> knownPlayers) {
        LiteralArgumentBuilder<S> mail = LiteralArgumentBuilder.<S>literal("allium:mail")
                .executes(ctx -> readMailbox(platform, sessions, ctx.getSource()))
                .then(LiteralArgumentBuilder.<S>literal("read")
                        .executes(ctx -> readMailbox(platform, sessions, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("clear")
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P player = requirePlayer(platform, source);
                            if (player == null) return 0;
                            touch(platform, sessions, source, player);
                            int cleared = new NativePlayerInfo(platform.dataDirectory(source))
                                    .clearMail(platform.id(player));
                            if (cleared == 0) say(platform, source, "mail.empty", "{prefix} &7You have no mail.");
                            else say(platform, source, "mail.cleared", "{prefix} &aDeleted &f{count} &aread mail.", "{count}", Integer.toString(cleared));
                            return 1;
                        }))
                .then(LiteralArgumentBuilder.<S>literal("send")
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .suggests(knownPlayers)
                                .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                                        .executes(ctx -> sendMailToPlayer(platform, sessions, ctx.getSource(),
                                                StringArgumentType.getString(ctx, "player"),
                                                StringArgumentType.getString(ctx, "message"))))))
                .then(LiteralArgumentBuilder.<S>literal("sendall")
                        .requires(platform.gamemasterRequirement())
                        .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                                .executes(ctx -> sendMailToAll(platform, sessions, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "message")))));
        registerAliases(dispatcher, mail, "mail");
    }

    private static <S, P> int readMailbox(NativePlatform<S, P> platform, NativePlayerInfo.SessionState sessions, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        touch(platform, sessions, source, player);
        List<String> list = new NativePlayerInfo(platform.dataDirectory(source)).readMail(platform.id(player));
        if (list.isEmpty()) {
            say(platform, source, "mail.empty", "{prefix} &7You have no mail.");
            return 1;
        }
        say(platform, source, "mail.header", "{prefix} &fYour mail &7({count}):", "{count}", Integer.toString(list.size()));
        for (int i = 0; i < list.size(); i++) {
            say(platform, source, "mail.native-entry", "&7[&f{id}&7] &f{message}", "{id}", Integer.toString(i + 1), "{message}", list.get(i));
        }
        say(platform, source, "mail.native-clear-hint", "&7Use &f/mail clear &7to empty your mailbox.");
        return 1;
    }

    private static <S, P> int sendMailToPlayer(NativePlatform<S, P> platform, NativePlayerInfo.SessionState sessions,
                                               S source, String targetQuery, String message) {
        P sender = platform.playerOrNull(source);
        if (sender != null) touch(platform, sessions, source, sender);
        ResolvedPlayer<P> target = resolveKnown(platform, source, targetQuery);
        if (target == null) return 0;
        if (sender != null && !platform.isGamemaster(source)) {
            long now = sessions.now();
            NativeModeration.MuteRecord mute = new NativeModeration(platform.dataDirectory(source))
                    .activeMute(platform.id(sender), now);
            if (mute != null) {
                String rem = mute.isPermanent() ? "permanent"
                        : NativePlayerInfo.formatDuration(mute.remainingMillis(now));
                say(platform, source, "moderation.mute-blocked", "{prefix} &cYou are muted (&f{remaining}&c remaining). Reason: &f{reason}",
                        "{remaining}", rem, "{reason}", mute.reason);
                return 0;
            }
            NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
            if (settings.isIgnoring(target.id, platform.id(sender))) {
                say(platform, source, "mail.cannot-receive", "{prefix} &c{player} can't receive mail right now.", "{player}", target.name);
                return 0;
            }
        }
        String fromName = sender == null ? "Console" : platform.name(sender);
        NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
        if (!info.sendMail(target.id, fromName, message)) {
            say(platform, source, "mail.full", "{prefix} &f{player}&c's mailbox is full.", "{player}", target.name);
            return 0;
        }
        say(platform, source, "mail.sent", "{prefix} &aMail sent to &f{player}&a.", "{player}", target.name);
        if (target.online != null) {
            tell(platform, source, target.online, "mail.new", "{prefix} &eNew mail from &f{sender}&e. &f/mail read", "{sender}", fromName);
        }
        return 1;
    }

    private static <S, P> int sendMailToAll(NativePlatform<S, P> platform, NativePlayerInfo.SessionState sessions,
                                            S source, String message) {
        P sender = platform.playerOrNull(source);
        String fromName = sender == null ? "Console" : platform.name(sender);
        NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
        Set<UUID> recipients = new java.util.LinkedHashSet<UUID>(info.knownIds());
        for (P online : platform.onlinePlayers(source)) {
            touch(platform, sessions, source, online);
            recipients.add(platform.id(online));
        }
        int delivered = 0;
        for (UUID id : recipients) {
            if (info.sendMail(id, fromName, message)) delivered++;
        }
        for (P online : platform.onlinePlayers(source)) {
            tell(platform, source, online, "mail.new", "{prefix} &eNew mail from &f{sender}&e. &f/mail read", "{sender}", fromName);
        }
        say(platform, source, "mail.sent-all", "{prefix} &aMail sent to &f{count} &aplayer(s).", "{count}", Integer.toString(delivered));
        return 1;
    }

    // ==================== /seen ====================

    private static <S, P> void registerSeen(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                            NativePlayerInfo.SessionState sessions,
                                            SuggestionProvider<S> knownPlayers) {
        LiteralArgumentBuilder<S> seen = LiteralArgumentBuilder.<S>literal("allium:seen")
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            ResolvedPlayer<P> target = resolveKnown(platform, source,
                                    StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
                            if (target.online != null) {
                                touch(platform, sessions, source, target.online);
                                Homes.Position pos = platform.positionOf(target.online);
                                say(platform, source, "info.seen.native-online", "{prefix} &f{player} &ais online{afk} &7in &f{world} &7(&f{x}, {y}, {z}&7).",
                                        "{player}", target.name, "{afk}", sessions.isAfk(target.id) ? " (AFK)" : "", "{world}", pos.world,
                                        "{x}", Integer.toString((int) Math.floor(pos.x)), "{y}", Integer.toString((int) Math.floor(pos.y)),
                                        "{z}", Integer.toString((int) Math.floor(pos.z)));
                                long total = info.savedPlaytimeMillis(target.id) + sessions.currentSessionMillis(target.id);
                                say(platform, source, "info.seen.native-playtime", "&7Playtime: &f{playtime}", "{playtime}", NativePlayerInfo.formatDuration(total));
                            } else {
                                long lastSeen = info.lastSeenMillis(target.id);
                                String ago = lastSeen > 0L
                                        ? NativePlayerInfo.formatDuration(Math.max(0L, sessions.now() - lastSeen)) + " ago"
                                        : "unknown";
                                say(platform, source, "info.seen.native-offline", "{prefix} &f{player} &7is offline (last seen &f{ago}&7).",
                                        "{player}", target.name, "{ago}", ago);
                                Homes.Position loc = info.lastLocation(target.id);
                                if (loc != null) {
                                    say(platform, source, "info.seen.native-location", "&7Last location: &f{world} &7(&f{x}, {y}, {z}&7)",
                                            "{world}", loc.world, "{x}", Integer.toString((int) Math.floor(loc.x)), "{y}", Integer.toString((int) Math.floor(loc.y)),
                                            "{z}", Integer.toString((int) Math.floor(loc.z)));
                                }
                                long total = info.savedPlaytimeMillis(target.id);
                                if (total > 0L) {
                                    say(platform, source, "info.seen.native-playtime", "&7Playtime: &f{playtime}", "{playtime}", NativePlayerInfo.formatDuration(total));
                                }
                            }
                            return 1;
                        }));
        registerAliases(dispatcher, seen, "seen");
    }

    // ==================== /whois ====================

    private static <S, P> void registerWhois(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                             NativePlayerInfo.SessionState sessions,
                                             SuggestionProvider<S> knownPlayers) {
        LiteralArgumentBuilder<S> whois = LiteralArgumentBuilder.<S>literal("allium:whois")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            ResolvedPlayer<P> target = resolveKnown(platform, source,
                                    StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
                            NativeEconomyBackend eco = platform.economyBackend(source);
                            String nick = info.nicknameOf(target.id);
                            say(platform, source, "info.whois.header", "{prefix} &fWhois &e{player} &7({status}{tags}):",
                                    "{player}", target.name, "{status}", target.online != null ? "online" : "offline",
                                    "{tags}", target.online != null && sessions.isAfk(target.id) ? ", AFK" : "");
                            say(platform, source, "info.whois.uuid", "&7UUID: &f{uuid}", "{uuid}", target.id.toString());
                            if (nick != null) {
                                say(platform, source, "info.whois.nickname", "&7Nickname: &f{nickname}", "{nickname}", NativePlayerInfo.translateColorCodes(nick));
                            }
                            say(platform, source, "info.whois.balance", "&7Balance: &a{balance} &8({provider})",
                                    "{balance}", eco.formatMoney(eco.balance(target.id)), "{provider}", eco.providerName());
                            if (target.online != null) {
                                touch(platform, sessions, source, target.online);
                                Homes.Position pos = platform.positionOf(target.online);
                                say(platform, source, "info.whois.ping", "&7Ping: &f{ping}ms", "{ping}", Integer.toString(platform.ping(target.online)));
                                say(platform, source, "info.whois.location", "&7Location: &f{world} &7(&f{x}&7, &f{y}&7, &f{z}&7)",
                                        "{world}", pos.world, "{x}", Integer.toString((int) Math.floor(pos.x)), "{y}", Integer.toString((int) Math.floor(pos.y)),
                                        "{z}", Integer.toString((int) Math.floor(pos.z)));
                            } else {
                                long lastSeen = info.lastSeenMillis(target.id);
                                String ago = lastSeen > 0L
                                        ? NativePlayerInfo.formatDuration(Math.max(0L, sessions.now() - lastSeen)) + " ago"
                                        : "unknown";
                                say(platform, source, "info.whois.last-seen", "&7Last seen: &f{ago}", "{ago}", ago);
                                Homes.Position loc = info.lastLocation(target.id);
                                if (loc != null) {
                                    say(platform, source, "info.whois.location", "&7Location: &f{world} &7(&f{x}&7, &f{y}&7, &f{z}&7)",
                                            "{world}", loc.world, "{x}", Integer.toString((int) Math.floor(loc.x)), "{y}", Integer.toString((int) Math.floor(loc.y)),
                                            "{z}", Integer.toString((int) Math.floor(loc.z)));
                                }
                            }
                            long playtime = info.savedPlaytimeMillis(target.id)
                                    + (target.online != null ? sessions.currentSessionMillis(target.id) : 0L);
                            say(platform, source, "info.whois.playtime", "&7Playtime: &f{playtime} &7| Mail: &f{mail}",
                                    "{playtime}", NativePlayerInfo.formatDuration(playtime), "{mail}", Integer.toString(info.readMail(target.id).size()));
                            return 1;
                        }));
        registerAliases(dispatcher, whois, "whois");
    }

    // ==================== /playtime ====================

    private static <S, P> void registerPlaytime(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                NativePlayerInfo.SessionState sessions,
                                                SuggestionProvider<S> knownPlayers) {
        LiteralArgumentBuilder<S> playtime = LiteralArgumentBuilder.<S>literal("allium:playtime")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    touch(platform, sessions, source, player);
                    NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
                    long total = info.savedPlaytimeMillis(platform.id(player))
                            + sessions.currentSessionMillis(platform.id(player));
                    say(platform, source, "info.playtime.native-self", "{prefix} &aYou have played for &f{playtime}&a.",
                            "{playtime}", NativePlayerInfo.formatDuration(total));
                    return 1;
                })
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            ResolvedPlayer<P> target = resolveKnown(platform, source,
                                    StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
                            if (target.online != null) touch(platform, sessions, source, target.online);
                            long total = info.savedPlaytimeMillis(target.id)
                                    + (target.online != null ? sessions.currentSessionMillis(target.id) : 0L);
                            say(platform, source, "info.playtime.native-other", "{prefix} &f{player} &ahas played for &f{playtime}&a.",
                                    "{player}", target.name, "{playtime}", NativePlayerInfo.formatDuration(total));
                            return 1;
                        }));
        registerAliases(dispatcher, playtime, "playtime", "pt");
    }

    // ==================== /afk ====================

    private static <S, P> void registerAfk(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                           NativePlayerInfo.SessionState sessions, NativeModeration.SessionState moderation) {
        LiteralArgumentBuilder<S> afk = LiteralArgumentBuilder.<S>literal("allium:afk")
                .requires(NativeCommandTree.permission(platform, "allium.afk", true))
                .executes(ctx -> toggleAfk(platform, sessions, moderation, ctx.getSource(), null))
                .then(RequiredArgumentBuilder.<S, String>argument("reason", StringArgumentType.greedyString())
                        .executes(ctx -> toggleAfk(platform, sessions, moderation, ctx.getSource(),
                                StringArgumentType.getString(ctx, "reason"))));
        registerAliases(dispatcher, afk, "afk", "away");
    }

    private static <S, P> int toggleAfk(NativePlatform<S, P> platform, NativePlayerInfo.SessionState sessions,
                                        NativeModeration.SessionState moderation, S source, String reason) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        if (reason != null && !NativeHelpCommands.permitted(platform, source, "allium.afk.message")) {
            say(platform, source, "info.afk.message-denied", "{prefix} &cYou don't have permission to set an AFK message.");
            return 0;
        }
        touch(platform, sessions, source, player);
        UUID id = platform.id(player);
        boolean nowAfk = sessions.toggleAfk(id, reason);
        sessions.afkPresence(id).seedAction(platform.lastActionStamp(player));
        sessions.seedAfkPosition(id, platform.positionOf(player));
        NativeAfk.announce(platform, source, player, nowAfk, reason == null ? "" : reason.trim(), moderation);
        return 1;
    }

    // ==================== /nick & /realname ====================

    private static <S, P> void registerNickAndRealname(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                       NativePlayerInfo.SessionState sessions,
                                                       SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> nick = LiteralArgumentBuilder.<S>literal("allium:nick")
                .then(RequiredArgumentBuilder.<S, String>argument("nickname-or-player", StringArgumentType.string())
                        .suggests((ctx, builder) -> NativeHelpCommands.permitted(platform, ctx.getSource(), "allium.nick.others")
                                ? onlinePlayers.getSuggestions(ctx, builder) : builder.buildFuture())
                        .executes(ctx -> applyNick(platform, sessions, ctx.getSource(),
                                StringArgumentType.getString(ctx, "nickname-or-player"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("nickname", StringArgumentType.greedyString())
                                .requires(platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, "allium.nick.others")))
                                .executes(ctx -> applyNick(platform, sessions, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "nickname"),
                                        StringArgumentType.getString(ctx, "nickname-or-player")))));
        registerAliases(dispatcher, nick, "nick", "nickname");

        LiteralArgumentBuilder<S> realname = LiteralArgumentBuilder.<S>literal("allium:realname")
                .then(RequiredArgumentBuilder.<S, String>argument("query", StringArgumentType.word())
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            String query = NativePlayerInfo.stripColorCodes(StringArgumentType.getString(ctx, "query"))
                                    .toLowerCase(Locale.ROOT);
                            NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
                            List<String> matches = new ArrayList<String>();
                            for (P online : platform.onlinePlayers(source)) {
                                UUID id = platform.id(online);
                                String real = platform.name(online);
                                String n = info.nicknameOf(id);
                                String plainNick = n == null ? "" : NativePlayerInfo.stripColorCodes(n).toLowerCase(Locale.ROOT);
                                if ((!plainNick.isEmpty() && plainNick.contains(query))
                                        || real.toLowerCase(Locale.ROOT).contains(query)) {
                                    matches.add((n != null ? NativePlayerInfo.translateColorCodes(n) + " -> " : "") + real);
                                }
                            }
                            if (matches.isEmpty()) {
                                say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
                                return 0;
                            }
                            say(platform, source, "info.realname", "{prefix} &7Matches: &f{matches}", "{matches}", String.join("\u00a77, \u00a7f", matches));
                            return 1;
                        }));
        registerAliases(dispatcher, realname, "realname");
    }

    private static <S, P> int applyNick(NativePlatform<S, P> platform, NativePlayerInfo.SessionState sessions,
                                        S source, String rawNick, String targetName) {
        P target;
        if (targetName != null) {
            target = resolveOnline(platform, source, targetName);
            if (target == null) return 0;
        } else {
            target = requirePlayer(platform, source);
            if (target == null) return 0;
        }
        touch(platform, sessions, source, target);
        NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
        boolean reset = "off".equalsIgnoreCase(rawNick) || "reset".equalsIgnoreCase(rawNick);
        if (!reset) {
            String plain = NativePlayerInfo.stripColorCodes(rawNick).trim();
            if (plain.isEmpty() || plain.length() > 32) {
                say(platform, source, "chat.nick-invalid", "{prefix} &cInvalid nickname or formatting permission.");
                return 0;
            }
        }
        UUID targetId = platform.id(target);
        String username = platform.name(target);
        String nickname = reset ? null : rawNick;
        if (!info.setNickname(targetId, username, nickname)) {
            say(platform, source, "chat.nick-save-failed", "{prefix} &cNickname could not be saved.");
            return 0;
        }
        sessions.nicknameChanged(targetId, nickname);
        if (reset) {
            say(platform, source, "chat.nick-reset", "{prefix} &aReset the nickname of &f{player}&a.", "{player}", username);
        } else {
            say(platform, source, "chat.nick-set", "{prefix} &aSet the nickname of &f{player} &ato &f{nickname}&a.",
                    "{player}", username, "{nickname}", NativePlayerInfo.translateColorCodes(nickname));
        }
        return 1;
    }

    // ==================== /near ====================

    private static <S, P> void registerNear(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                            NativePlayerInfo.SessionState sessions,
                                            NativeModeration.SessionState modState) {
        LiteralArgumentBuilder<S> near = LiteralArgumentBuilder.<S>literal("allium:near")
                .executes(ctx -> findNear(platform, sessions, modState, ctx.getSource(), DEFAULT_NEAR_RADIUS))
                .then(RequiredArgumentBuilder.<S, Integer>argument("radius", IntegerArgumentType.integer(1, MAX_NEAR_RADIUS))
                        .executes(ctx -> findNear(platform, sessions, modState, ctx.getSource(),
                                IntegerArgumentType.getInteger(ctx, "radius"))));
        registerAliases(dispatcher, near, "near", "nearby");
    }

    private static <S, P> int findNear(NativePlatform<S, P> platform, NativePlayerInfo.SessionState sessions,
                                       NativeModeration.SessionState modState,
                                       S source, int radius) {
        P viewer = requirePlayer(platform, source);
        if (viewer == null) return 0;
        touch(platform, sessions, source, viewer);
        UUID viewerId = platform.id(viewer);
        boolean canSeeVanished = platform.isGamemaster(source);
        Homes.Position origin = platform.positionOf(viewer);
        double maxDistSq = (double) radius * (double) radius;
        List<NearEntry> found = new ArrayList<NearEntry>();
        for (P other : platform.onlinePlayers(source)) {
            UUID otherId = platform.id(other);
            if (viewerId.equals(otherId)) continue;
            if (!canSeeVanished && modState.isVanished(otherId)) continue;
            Homes.Position pos = platform.positionOf(other);
            if (!origin.world.equals(pos.world)) continue;
            double dx = pos.x - origin.x;
            double dy = pos.y - origin.y;
            double dz = pos.z - origin.z;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq <= maxDistSq) {
                found.add(new NearEntry(platform.name(other), (int) Math.round(Math.sqrt(distSq))));
            }
        }
        Collections.sort(found, new Comparator<NearEntry>() {
            @Override
            public int compare(NearEntry a, NearEntry b) {
                int c = Integer.compare(a.distance, b.distance);
                return c != 0 ? c : a.name.compareToIgnoreCase(b.name);
            }
        });
        if (found.isEmpty()) {
            say(platform, source, "info.near.empty", "{prefix} &7No players within &f{radius}m&7.", "{radius}", Integer.toString(radius));
            return 1;
        }
        StringBuilder sb = new StringBuilder("Nearby players (").append(radius).append("m): ");
        for (int i = 0; i < found.size(); i++) {
            if (i > 0) sb.append(", ");
            NearEntry e = found.get(i);
            sb.append(e.name).append(" (").append(e.distance).append("m)");
        }
        say(platform, source, "info.near.list", "{prefix} &fNearby players &7(within &f{radius}m&7, {count}): &f{players}",
                "{radius}", Integer.toString(radius), "{count}", Integer.toString(found.size()), "{players}", sb.toString());
        return 1;
    }

    // ==================== Shared Helpers ====================

    private static <S, P> void touch(NativePlatform<S, P> platform, NativePlayerInfo.SessionState sessions,
                                     S source, P player) {
        UUID id = platform.id(player);
        sessions.touchSession(id);
        new NativePlayerInfo(platform.dataDirectory(source))
                .recordPresence(id, platform.name(player), platform.positionOf(player), sessions.now());
    }

    private static <S, P> P requirePlayer(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        if (player == null) {
            say(platform, source, "error.player-only", "{prefix} &cThis command can only be used by players.");
        }
        return player;
    }

    private static <S, P> P resolveOnline(NativePlatform<S, P> platform, S source, String query) {
        P found = findOnline(platform, source, query);
        if (found == null) {
            say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
        }
        return found;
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

    private static <S, P> ResolvedPlayer<P> resolveKnown(NativePlatform<S, P> platform, S source, String query) {
        P online = findOnline(platform, source, query);
        if (online != null) {
            return new ResolvedPlayer<P>(platform.id(online), platform.name(online), online);
        }
        NativePlayerInfo info = new NativePlayerInfo(platform.dataDirectory(source));
        UUID known = info.findKnownId(query);
        if (known != null) {
            return new ResolvedPlayer<P>(known, info.nameOf(known), null);
        }
        say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
        return null;
    }

    private static <S> void registerAliases(CommandDispatcher<S> dispatcher, LiteralArgumentBuilder<S> root,
                                            String... labels) {
        NativeCommandTree.register(dispatcher, root, labels);
    }
}
