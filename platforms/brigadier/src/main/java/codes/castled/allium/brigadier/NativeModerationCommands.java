package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeBan;
import codes.castled.allium.portable.NativeGroupLengths;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.PlayerNameSearch;
import codes.castled.allium.portable.Spawns;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * Shared Brigadier moderation commands for native Fabric (1.14–26.3) and NeoForge (1.20.2–26.3):
 * {@code /mute}, {@code /unmute}, {@code /setjail}, {@code /deljail}, {@code /jails},
 * {@code /jail}, {@code /unjail}, {@code /jailedplayers}, {@code /warn}, {@code /warnings},
 * {@code /notes}, {@code /unnote}, {@code /freeze}, {@code /kickall}, {@code /vanish},
 * {@code /report}, and {@code /helpop}.
 */
public final class NativeModerationCommands {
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

    private NativeModerationCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       NativeModeration.SessionState modState,
                                       NativeDiscordRelay discord,
                                       SuggestionProvider<S> onlinePlayers) {
        SuggestionProvider<S> knownPlayers = (ctx, builder) -> {
            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
            Set<String> names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for (P online : platform.onlinePlayers(ctx.getSource())) {
                String n = platform.name(online);
                if (n != null) names.add(n);
            }
            names.addAll(new NativePlayerInfo(platform.dataDirectory(ctx.getSource())).knownNames());
            for (String n : names) {
                if (n.toLowerCase(Locale.ROOT).startsWith(rem)) builder.suggest(n);
            }
            return builder.buildFuture();
        };

        SuggestionProvider<S> jailNames = (ctx, builder) -> {
            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (String j : new NativeModeration(platform.dataDirectory(ctx.getSource())).jailNames()) {
                if (j.toLowerCase(Locale.ROOT).startsWith(rem)) builder.suggest(j);
            }
            return builder.buildFuture();
        };

        registerMute(dispatcher, platform, discord, knownPlayers);
        registerJails(dispatcher, platform, discord, knownPlayers, jailNames);
        registerWarningsAndNotes(dispatcher, platform, discord, knownPlayers);
        registerFreezeKickVanish(dispatcher, platform, modState, discord, onlinePlayers);
        registerReportsAndHelpOp(dispatcher, platform, discord, onlinePlayers);
        registerBans(dispatcher, platform, discord, knownPlayers);
    }

    // ==================== /ban, /tempban, /unban, /banlist, /ipban, /tempbanip, /unbanip ====================

    /**
     * Bans on the server's own ban lists, so vanilla refuses the login and {@code /pardon} and
     * {@code /banlist} see them. Where vanilla owns a name ({@code /ban}, {@code /banlist},
     * {@code /pardon}) only Allium's {@code allium:} form is added; the vanilla command writes the same list.
     */
    private static <S, P> void registerBans(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                            NativeDiscordRelay discord, SuggestionProvider<S> knownPlayers) {
        LiteralArgumentBuilder<S> ban = LiteralArgumentBuilder.<S>literal("allium:ban")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> ban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "player"), "perm", null, false))
                        .then(RequiredArgumentBuilder.<S, String>argument("reason", StringArgumentType.greedyString())
                                .executes(ctx -> ban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "player"),
                                        "perm", StringArgumentType.getString(ctx, "reason"), false))));
        registerAliases(dispatcher, ban, "ban");

        LiteralArgumentBuilder<S> tempBan = LiteralArgumentBuilder.<S>literal("allium:tempban")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .then(RequiredArgumentBuilder.<S, String>argument("duration", StringArgumentType.word())
                                .executes(ctx -> ban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "player"),
                                        StringArgumentType.getString(ctx, "duration"), null, false))
                                .then(RequiredArgumentBuilder.<S, String>argument("reason", StringArgumentType.greedyString())
                                        .executes(ctx -> ban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "player"),
                                                StringArgumentType.getString(ctx, "duration"), StringArgumentType.getString(ctx, "reason"), false)))));
        registerAliases(dispatcher, tempBan, "tempban");

        LiteralArgumentBuilder<S> ipBan = LiteralArgumentBuilder.<S>literal("allium:ipban")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("target", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> ban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "target"), "perm", null, true))
                        .then(RequiredArgumentBuilder.<S, String>argument("reason", StringArgumentType.greedyString())
                                .executes(ctx -> ban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "target"),
                                        "perm", StringArgumentType.getString(ctx, "reason"), true))));
        registerAliases(dispatcher, ipBan, "ipban", "banip");

        LiteralArgumentBuilder<S> tempBanIp = LiteralArgumentBuilder.<S>literal("allium:tempbanip")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("target", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .then(RequiredArgumentBuilder.<S, String>argument("duration", StringArgumentType.word())
                                .executes(ctx -> ban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "target"),
                                        StringArgumentType.getString(ctx, "duration"), null, true))
                                .then(RequiredArgumentBuilder.<S, String>argument("reason", StringArgumentType.greedyString())
                                        .executes(ctx -> ban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "target"),
                                                StringArgumentType.getString(ctx, "duration"), StringArgumentType.getString(ctx, "reason"), true)))));
        registerAliases(dispatcher, tempBanIp, "tempbanip");

        SuggestionProvider<S> bannedNames = (ctx, builder) -> {
            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (NativeBan entry : platform.bans(ctx.getSource())) {
                if (!entry.ip && entry.target.toLowerCase(Locale.ROOT).startsWith(rem)) builder.suggest(entry.target);
            }
            return builder.buildFuture();
        };
        LiteralArgumentBuilder<S> unban = LiteralArgumentBuilder.<S>literal("allium:unban")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(bannedNames)
                        .executes(ctx -> unban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "player"), false)));
        registerAliases(dispatcher, unban, "unban", "pardon");

        SuggestionProvider<S> bannedAddresses = (ctx, builder) -> {
            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (NativeBan entry : platform.bans(ctx.getSource())) {
                if (entry.ip && entry.target.toLowerCase(Locale.ROOT).startsWith(rem)) builder.suggest(entry.target);
            }
            return builder.buildFuture();
        };
        LiteralArgumentBuilder<S> unbanIp = LiteralArgumentBuilder.<S>literal("allium:unbanip")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("target", StringArgumentType.word())
                        .suggests(bannedAddresses)
                        .executes(ctx -> unban(platform, discord, ctx.getSource(), StringArgumentType.getString(ctx, "target"), true)));
        registerAliases(dispatcher, unbanIp, "unbanip", "pardonip");

        LiteralArgumentBuilder<S> banList = LiteralArgumentBuilder.<S>literal("allium:banlist")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> banList(platform, ctx.getSource()));
        registerAliases(dispatcher, banList, "banlist");
    }

    private static <S, P> boolean bansUnavailable(NativePlatform<S, P> platform, S source) {
        if (platform.supportsBans()) return false;
        say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
        return true;
    }

    /** Bans a player, or an address ({@code ip}: a literal address or the address a player is connected from). */
    static <S, P> int ban(NativePlatform<S, P> platform, NativeDiscordRelay discord, S source, String query,
                          String rawDuration, String rawReason, boolean ip) {
        if (bansUnavailable(platform, source)) return 0;
        long duration = NativeModeration.parseDurationMillis(rawDuration);
        if (duration < 0L) {
            say(platform, source, "moderation.invalid-duration", "{prefix} &cUse a duration such as &f30m&c, &f2h&c, &f7d &cor &fperm&c.");
            return 0;
        }
        NativeGroupLengths.Decision length = groupLength(platform, source, NativeGroupLengths.Action.BAN, duration);
        duration = length.millis;
        String reason = rawReason == null || rawReason.trim().isEmpty() ? "Banned by staff." : rawReason.trim();
        String actor = actorName(platform, source);
        long now = System.currentTimeMillis();
        long expires = duration == 0L ? 0L : now + duration;
        String durationLabel = NativeModeration.formatDuration(duration);
        List<P> kicked = new ArrayList<P>();
        String shown;
        if (ip) {
            String address;
            if (NativeBan.isAddress(query)) {
                address = query.trim();
            } else {
                P online = findOnline(platform, source, query);
                address = online == null ? null : platform.addressOf(online);
                if (online == null) {
                    say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
                    return 0;
                }
                if (address == null) {
                    say(platform, source, "moderation.address-unknown", "{prefix} &c{player}'s address is unknown.", "{player}", platform.name(online));
                    return 0;
                }
            }
            P self = platform.playerOrNull(source);
            if (self != null && address.equals(platform.addressOf(self))) {
                say(platform, source, "moderation.ipban-self", "{prefix} &cYou are connected from &f{address}&c, so that ban would lock you out too.",
                        "{address}", address);
                return 0;
            }
            if (!platform.banIp(source, address, expires, reason, actor)) {
                say(platform, source, "moderation.save-failed", "{prefix} &cThat could not be saved.");
                return 0;
            }
            for (P online : platform.onlinePlayers(source)) {
                if (address.equals(platform.addressOf(online))) kicked.add(online);
            }
            shown = address;
        } else {
            ResolvedPlayer<P> target = resolveKnown(platform, source, query);
            if (target == null) return 0;
            P self = platform.playerOrNull(source);
            if (self != null && platform.id(self).equals(target.id)) {
                say(platform, source, "moderation.ban-self", "{prefix} &cYou can't ban yourself.");
                return 0;
            }
            if (!platform.ban(source, target.id, target.name, expires, reason, actor)) {
                say(platform, source, "moderation.save-failed", "{prefix} &cThat could not be saved.");
                return 0;
            }
            if (target.online != null) kicked.add(target.online);
            shown = target.name;
        }
        String screen = NativeMessages.text(platform, source, duration == 0L ? "moderation.ban-screen" : "moderation.tempban-screen",
                duration == 0L ? "&cYou are banned from this server.\n&7Reason: &f{reason}"
                        : "&cYou are banned from this server for &f{duration}&c.\n&7Reason: &f{reason}",
                "{reason}", reason, "{duration}", durationLabel);
        for (P player : kicked) platform.kick(player, screen);
        if (duration == 0L) {
            say(platform, source, "moderation.ban", "{prefix} &f{player} &chas been banned. Reason: &f{reason}",
                    "{player}", shown, "{reason}", reason);
        } else {
            say(platform, source, "moderation.tempban", "{prefix} &f{player} &cbanned for &f{duration}&c. Reason: &f{reason}",
                    "{player}", shown, "{duration}", durationLabel, "{reason}", reason);
        }
        if (discord != null) {
            discord.postModeration(platform.config(source), ip ? "ipban" : "ban", actor, shown, durationLabel, reason);
        }
        lengthLimited(platform, source, NativeGroupLengths.Action.BAN, length);
        return 1;
    }

    /**
     * The length a ban or mute from {@code source} gets under {@code moderation.group-lengths}. Fabric
     * and NeoForge need operator status to ban or mute, so here the unlimited permissions must be
     * granted explicitly; the console and staff in none of the groups are not limited.
     */
    static <S, P> NativeGroupLengths.Decision groupLength(NativePlatform<S, P> platform, S source,
                                                          NativeGroupLengths.Action action, long requested) {
        P player = platform.playerOrNull(source);
        NativeGroupLengths lengths = player == null ? NativeGroupLengths.NONE
                : NativeGroupLengths.read(platform.config(source).raw(), null);
        final UUID id = player == null ? null : platform.id(player);
        if (id == null || lengths.isEmpty() || NativePermissions.hasExplicit(id, action.unlimitedPermission(), false)) {
            return NativeGroupLengths.NONE.apply(group -> false, action, requested);
        }
        return lengths.apply(group -> Boolean.TRUE.equals(NativePermissions.check(id, "group." + group)), action, requested);
    }

    /** Tells the staff member when a group's length replaced the one they asked for. */
    static <S, P> void lengthLimited(NativePlatform<S, P> platform, S source, NativeGroupLengths.Action action,
                                     NativeGroupLengths.Decision length) {
        if (length == null || !length.limited()) return;
        String noun = action == NativeGroupLengths.Action.BAN ? "Bans" : "Mutes";
        say(platform, source, "moderation.group-length." + action.key(),
                "{prefix} &e" + noun + " you give as &f{group} &elast at most &f{time}&e, so this one lasts &f{time}&e.",
                "{group}", length.group, "{time}", NativePlayerInfo.formatDuration(length.millis));
    }

    static <S, P> int unban(NativePlatform<S, P> platform, NativeDiscordRelay discord, S source, String query, boolean ip) {
        if (bansUnavailable(platform, source)) return 0;
        String shown = query.trim();
        int removed;
        if (ip && !NativeBan.isAddress(shown)) {
            // A player's name: lift the bans on every address they were banned from, as Bukkit's /unbanip does.
            P online = findOnline(platform, source, shown);
            String address = online == null ? null : platform.addressOf(online);
            removed = address == null ? 0 : platform.pardonIp(source, address);
            if (address != null) shown = address;
        } else {
            removed = ip ? platform.pardonIp(source, shown) : platform.pardon(source, shown);
        }
        if (removed == 0) {
            say(platform, source, "moderation.unban-not-banned", "{prefix} &c{player} is not banned.", "{player}", shown);
            return 0;
        }
        say(platform, source, "moderation.unban", "{prefix} &f{player} &ahas been unbanned.", "{player}", shown);
        if (discord != null) {
            discord.postModeration(platform.config(source), ip ? "unbanip" : "unban", actorName(platform, source), shown, null, null);
        }
        return removed;
    }

    private static <S, P> int banList(NativePlatform<S, P> platform, S source) {
        if (bansUnavailable(platform, source)) return 0;
        long now = System.currentTimeMillis();
        List<NativeBan> bans = platform.bans(source);
        if (bans.isEmpty()) {
            say(platform, source, "moderation.banlist-empty", "{prefix} &7Nobody is banned.");
            return 1;
        }
        say(platform, source, "moderation.banlist-header", "{prefix} &fActive bans &7({count}):", "{count}", Integer.toString(bans.size()));
        for (NativeBan entry : bans) {
            String remaining = entry.isPermanent() ? "permanent" : NativePlayerInfo.formatDuration(entry.expiresAtMillis - now);
            NativeMessages.line(platform, source, NativeMessages.text(platform, source,
                    entry.ip ? "moderation.banlist-ip-entry" : "moderation.banlist-entry",
                    entry.ip ? "&7- &fIP {player} &7(&e{remaining}&7, by &f{actor}&7): &f{reason}"
                            : "&7- &f{player} &7(&e{remaining}&7, by &f{actor}&7): &f{reason}",
                    "{player}", entry.target, "{remaining}", remaining, "{actor}", entry.source, "{reason}", entry.reason));
        }
        return bans.size();
    }

    // ==================== /mute & /unmute ====================

    private static <S, P> void registerMute(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                            NativeDiscordRelay discord, SuggestionProvider<S> knownPlayers) {
        LiteralArgumentBuilder<S> mute = LiteralArgumentBuilder.<S>literal("allium:mute")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> executeMute(platform, discord, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("details", StringArgumentType.greedyString())
                                .executes(ctx -> executeMute(platform, discord, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player"),
                                        StringArgumentType.getString(ctx, "details")))));
        registerAliases(dispatcher, mute, "mute");

        LiteralArgumentBuilder<S> unmute = LiteralArgumentBuilder.<S>literal("allium:unmute")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            ResolvedPlayer<P> target = resolveKnown(platform, source,
                                    StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            NativeModeration mod = new NativeModeration(platform.dataDirectory(source));
                            if (!mod.unmute(target.id)) {
                                say(platform, source, "moderation.unmute-not-muted", "{prefix} &c{player} is not muted.", "{player}", target.name);
                                return 0;
                            }
                            String actor = actorName(platform, source);
                            say(platform, source, "moderation.unmute", "{prefix} &f{player} &ahas been unmuted.", "{player}", target.name);
                            if (target.online != null) {
                                tell(platform, source, target.online, "moderation.unmute-target-notice", "{prefix} &aYou have been unmuted.");
                            }
                            if (discord != null) {
                                discord.postModeration(platform.config(source), "unmute", actor, target.name, null, null);
                            }
                            return 1;
                        }));
        registerAliases(dispatcher, unmute, "unmute");
    }

    /**
     * {@code /togglejail <player> [jail] [time]}: unjails a jailed player (naming a different jail moves
     * them there instead); otherwise jails them in the named jail, or the only one there is.
     */
    private static <S, P> int toggleJail(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                         NativeDiscordRelay discord, S source, String query, String jail, String time)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ResolvedPlayer<P> target = resolveKnown(platform, source, query);
        if (target == null) return 0;
        NativeModeration mod = new NativeModeration(platform.dataDirectory(source));
        NativeModeration.JailRecord current = mod.activeJail(target.id, System.currentTimeMillis());
        if (current != null) {
            int released = dispatcher.execute("allium:unjail " + target.name, source);
            if (jail == null || jail.equalsIgnoreCase(current.jailName) || released == 0) return released;
            // Moving to another jail: released first, so the return spot stays where they were before jail.
        }
        if (jail == null) {
            List<String> jails = mod.jailNames();
            if (jails.isEmpty()) {
                say(platform, source, "moderation.discipline.jails-empty", "{prefix} &7No jails are defined.");
                return 0;
            }
            if (jails.size() > 1) {
                say(platform, source, "moderation.togglejail-choose", "{prefix} &cName a jail: &f{jails}", "{jails}", String.join(", ", jails));
                return 0;
            }
            jail = jails.get(0);
        }
        return executeJail(platform, discord, source, target.name, jail, time);
    }

    private static <S, P> int executeMute(NativePlatform<S, P> platform, NativeDiscordRelay discord,
                                          S source, String playerQuery, String rawDetails) {
        ResolvedPlayer<P> target = resolveKnown(platform, source, playerQuery);
        if (target == null) return 0;
        long durationMs = 0L;
        String reason = "Muted by staff.";
        if (rawDetails != null && !rawDetails.trim().isEmpty()) {
            String trimmed = rawDetails.trim();
            int sp = trimmed.indexOf(' ');
            String first = sp < 0 ? trimmed : trimmed.substring(0, sp);
            long parsed = NativeModeration.parseDurationMillis(first);
            if (parsed >= 0L) {
                durationMs = parsed;
                reason = sp < 0 ? "Muted by staff." : trimmed.substring(sp + 1).trim();
                if (reason.isEmpty()) reason = "Muted by staff.";
            } else {
                reason = trimmed;
            }
        }
        NativeGroupLengths.Decision length = groupLength(platform, source, NativeGroupLengths.Action.MUTE, durationMs);
        durationMs = length.millis;
        String actor = actorName(platform, source);
        NativeModeration mod = new NativeModeration(platform.dataDirectory(source));
        if (!mod.mute(target.id, target.name, actor, durationMs, reason, System.currentTimeMillis())) {
            say(platform, source, "moderation.save-failed", "{prefix} &cThat could not be saved.");
            return 0;
        }
        String durLabel = NativeModeration.formatDuration(durationMs);
        say(platform, source, "moderation.tempmute", "{prefix} &f{player} &cmuted for &f{duration}&c. Reason: &f{reason}",
                "{player}", target.name, "{duration}", durLabel, "{reason}", reason);
        if (target.online != null) {
            tell(platform, source, target.online, "moderation.mute-target-notice",
                    "{prefix} &cYou have been muted (&f{remaining}&c remaining). Reason: &f{reason}", "{remaining}", durLabel, "{reason}", reason);
        }
        if (discord != null) {
            discord.postModeration(platform.config(source), "mute", actor, target.name, durLabel, reason);
        }
        lengthLimited(platform, source, NativeGroupLengths.Action.MUTE, length);
        return 1;
    }

    // ==================== /setjail, /deljail, /jails, /jail, /unjail, /jailedplayers ====================

    private static <S, P> void registerJails(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                             NativeDiscordRelay discord, SuggestionProvider<S> knownPlayers,
                                             SuggestionProvider<S> jailNames) {
        LiteralArgumentBuilder<S> setJail = LiteralArgumentBuilder.<S>literal("allium:setjail")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P player = requirePlayer(platform, source);
                            if (player == null) return 0;
                            String name = StringArgumentType.getString(ctx, "name");
                            if (!new NativeModeration(platform.dataDirectory(source)).setJail(name, platform.positionOf(player))) {
                                say(platform, source, "travel.name-invalid", "{prefix} &cUse 1-32 letters, digits, underscores or hyphens for the name.");
                                return 0;
                            }
                            say(platform, source, "moderation.discipline.jail-set", "{prefix} &aJail &f{jail} &aset.", "{jail}", name);
                            return 1;
                        }));
        registerAliases(dispatcher, setJail, "setjail", "createjail");

        LiteralArgumentBuilder<S> delJail = LiteralArgumentBuilder.<S>literal("allium:deljail")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                        .suggests(jailNames)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            String name = StringArgumentType.getString(ctx, "name");
                            if (!new NativeModeration(platform.dataDirectory(source)).deleteJail(name)) {
                                say(platform, source, "moderation.discipline.jail-not-found", "{prefix} &cJail {jail} was not found.", "{jail}", name);
                                return 0;
                            }
                            say(platform, source, "moderation.discipline.jail-deleted", "{prefix} &aJail &f{jail} &adeleted.", "{jail}", name);
                            return 1;
                        }));
        registerAliases(dispatcher, delJail, "deljail", "remjail");

        LiteralArgumentBuilder<S> jails = LiteralArgumentBuilder.<S>literal("allium:jails")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> {
                    S source = ctx.getSource();
                    List<String> list = new NativeModeration(platform.dataDirectory(source)).jailNames();
                    if (list.isEmpty()) say(platform, source, "moderation.discipline.jails-empty", "{prefix} &7No jails are defined.");
                    else say(platform, source, "moderation.discipline.jails-list", "{prefix} &fJails &7({count}): &e{jails}",
                            "{count}", Integer.toString(list.size()), "{jails}", String.join(", ", list));
                    return 1;
                });
        registerAliases(dispatcher, jails, "jails");

        LiteralArgumentBuilder<S> jail = LiteralArgumentBuilder.<S>literal("allium:jail")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .then(RequiredArgumentBuilder.<S, String>argument("jail", StringArgumentType.word())
                                .suggests(jailNames)
                                .executes(ctx -> executeJail(platform, discord, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player"),
                                        StringArgumentType.getString(ctx, "jail"), null))
                                .then(RequiredArgumentBuilder.<S, String>argument("details", StringArgumentType.greedyString())
                                        .executes(ctx -> executeJail(platform, discord, ctx.getSource(),
                                                StringArgumentType.getString(ctx, "player"),
                                                StringArgumentType.getString(ctx, "jail"),
                                                StringArgumentType.getString(ctx, "details"))))));
        registerAliases(dispatcher, jail, "jail");

        LiteralArgumentBuilder<S> unjail = LiteralArgumentBuilder.<S>literal("allium:unjail")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            ResolvedPlayer<P> target = resolveKnown(platform, source,
                                    StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            NativeModeration mod = new NativeModeration(platform.dataDirectory(source));
                            NativeModeration.JailRecord rec = mod.unjail(target.id);
                            if (rec == null) {
                                say(platform, source, "moderation.not-jailed", "{prefix} &c{player} is not jailed.", "{player}", target.name);
                                return 0;
                            }
                            if (target.online != null) {
                                Homes.Position dest = rec.returnPosition != null
                                        ? rec.returnPosition
                                        : new Spawns(platform.dataDirectory(source))
                                                .resolve(() -> platform.defaultSpawn(source));
                                if (dest != null) {
                                    platform.teleport(source, target.online, dest);
                                }
                                tell(platform, source, target.online, "moderation.discipline.jail-released", "{prefix} &aYour jail sentence has ended and you have been released.");
                            }
                            String actor = actorName(platform, source);
                            say(platform, source, "moderation.unjailed", "{prefix} &aReleased &f{player} &afrom jail.", "{player}", target.name);
                            if (discord != null) {
                                discord.postModeration(platform.config(source), "unjail", actor, target.name, null, null);
                            }
                            return 1;
                        }));
        registerAliases(dispatcher, unjail, "unjail");

        LiteralArgumentBuilder<S> toggleJail = LiteralArgumentBuilder.<S>literal("allium:togglejail")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> toggleJail(dispatcher, platform, discord, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), null, null))
                        .then(RequiredArgumentBuilder.<S, String>argument("jail", StringArgumentType.word())
                                .suggests(jailNames)
                                .executes(ctx -> toggleJail(dispatcher, platform, discord, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player"), StringArgumentType.getString(ctx, "jail"), null))
                                .then(RequiredArgumentBuilder.<S, String>argument("time", StringArgumentType.word())
                                        .executes(ctx -> toggleJail(dispatcher, platform, discord, ctx.getSource(),
                                                StringArgumentType.getString(ctx, "player"), StringArgumentType.getString(ctx, "jail"),
                                                StringArgumentType.getString(ctx, "time"))))));
        registerAliases(dispatcher, toggleJail, "togglejail", "tjail");

        LiteralArgumentBuilder<S> jailedPlayers = LiteralArgumentBuilder.<S>literal("allium:jailedplayers")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> {
                    S source = ctx.getSource();
                    long now = System.currentTimeMillis();
                    List<NativeModeration.JailRecord> list = new NativeModeration(platform.dataDirectory(source))
                            .jailedPlayers(now);
                    if (list.isEmpty()) {
                        say(platform, source, "moderation.discipline.jailed-players-empty", "{prefix} &7No players are currently jailed.");
                        return 1;
                    }
                    say(platform, source, "moderation.discipline.jailed-players-header", "{prefix} &fJailed players &7({count}):", "{count}", Integer.toString(list.size()));
                    for (NativeModeration.JailRecord rec : list) {
                        String rem = rec.isPermanent()
                                ? "permanent"
                                : NativePlayerInfo.formatDuration(rec.remainingMillis(now));
                        say(platform, source, "moderation.discipline.jailed-players-entry", "&7- &f{player} &7in &e{jail} &7({remaining})",
                                "{player}", rec.playerName, "{jail}", rec.jailName, "{remaining}", rem);
                    }
                    return 1;
                });
        registerAliases(dispatcher, jailedPlayers, "jailedplayers");
    }

    private static <S, P> int executeJail(NativePlatform<S, P> platform, NativeDiscordRelay discord,
                                          S source, String playerQuery, String jailName, String rawDetails) {
        ResolvedPlayer<P> target = resolveKnown(platform, source, playerQuery);
        if (target == null) return 0;
        NativeModeration mod = new NativeModeration(platform.dataDirectory(source));
        Homes.Position jailPos = mod.jailPosition(jailName);
        if (jailPos == null) {
            say(platform, source, "moderation.discipline.jail-not-found", "{prefix} &cJail {jail} was not found.", "{jail}", jailName);
            return 0;
        }
        long durationMs = 0L;
        String reason = "Jailed by staff.";
        if (rawDetails != null && !rawDetails.trim().isEmpty()) {
            String trimmed = rawDetails.trim();
            int sp = trimmed.indexOf(' ');
            String first = sp < 0 ? trimmed : trimmed.substring(0, sp);
            long parsed = NativeModeration.parseDurationMillis(first);
            if (parsed >= 0L) {
                durationMs = parsed;
                reason = sp < 0 ? "Jailed by staff." : trimmed.substring(sp + 1).trim();
                if (reason.isEmpty()) reason = "Jailed by staff.";
            } else {
                reason = trimmed;
            }
        }
        Homes.Position returnPos = target.online != null ? platform.positionOf(target.online) : null;
        String actor = actorName(platform, source);
        if (!mod.jail(target.id, target.name, jailName, actor, durationMs, reason, returnPos, System.currentTimeMillis())) {
            say(platform, source, "moderation.save-failed", "{prefix} &cThat could not be saved.");
            return 0;
        }
        String durLabel = NativeModeration.formatDuration(durationMs);
        if (target.online != null) {
            platform.teleport(source, target.online, jailPos);
            tell(platform, source, target.online, "moderation.jailed-notice", "{prefix} &cYou have been jailed in &f{jail} &c({duration}): &f{reason}",
                    "{jail}", jailName, "{duration}", durLabel, "{reason}", reason);
        }
        say(platform, source, "moderation.jailed", "{prefix} &f{player} &cjailed in &f{jail} &c({duration}): &f{reason}",
                "{player}", target.name, "{jail}", jailName, "{duration}", durLabel, "{reason}", reason);
        if (discord != null) {
            discord.postModeration(platform.config(source), "jail", actor, target.name, durLabel,
                    "[" + jailName + "] " + reason);
        }
        return 1;
    }

    // ==================== /warn, /warnings, /notes, /unnote ====================

    private static <S, P> void registerWarningsAndNotes(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                        NativeDiscordRelay discord, SuggestionProvider<S> knownPlayers) {
        LiteralArgumentBuilder<S> warn = LiteralArgumentBuilder.<S>literal("allium:warn")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .then(RequiredArgumentBuilder.<S, String>argument("reason", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    S source = ctx.getSource();
                                    ResolvedPlayer<P> target = resolveKnown(platform, source,
                                            StringArgumentType.getString(ctx, "player"));
                                    if (target == null) return 0;
                                    String reason = StringArgumentType.getString(ctx, "reason").trim();
                                    String actor = actorName(platform, source);
                                    NativeModeration mod = new NativeModeration(platform.dataDirectory(source));
                                    NativeModeration.LogEntry added = mod.addWarning(target.id, actor, reason, System.currentTimeMillis());
                                    if (added == null) {
                                        say(platform, source, "moderation.save-failed", "{prefix} &cThat could not be saved.");
                                        return 0;
                                    }
                                    say(platform, source, "moderation.warn", "{prefix} &f{player} &chas been warned: &f{reason}", "{player}", target.name, "{reason}", reason);
                                    if (target.online != null) {
                                        tell(platform, source, target.online, "moderation.discipline.warning-notice", "{prefix} &eWarning: {message}", "{message}", reason);
                                    }
                                    if (discord != null) {
                                        discord.postModeration(platform.config(source), "warn", actor, target.name, null, reason);
                                    }
                                    return 1;
                                })));
        registerAliases(dispatcher, warn, "warn");

        LiteralArgumentBuilder<S> warnings = LiteralArgumentBuilder.<S>literal("allium:warnings")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P self = requirePlayer(platform, source);
                    if (self == null) return 0;
                    return showWarnings(platform, source, platform.id(self), platform.name(self));
                })
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(platform.gamemasterRequirement())
                        .suggests(knownPlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            ResolvedPlayer<P> target = resolveKnown(platform, source,
                                    StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            return showWarnings(platform, source, target.id, target.name);
                        }));
        registerAliases(dispatcher, warnings, "warnings", "warns");

        LiteralArgumentBuilder<S> notes = LiteralArgumentBuilder.<S>literal("allium:notes")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            ResolvedPlayer<P> target = resolveKnown(platform, source,
                                    StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            List<NativeModeration.LogEntry> list = new NativeModeration(platform.dataDirectory(source))
                                    .notes(target.id);
                            if (list.isEmpty()) {
                                say(platform, source, "moderation.notes-empty", "{prefix} &f{player} &7has no staff notes.", "{player}", target.name);
                                return 1;
                            }
                            say(platform, source, "moderation.notes-header", "{prefix} &fStaff notes for &e{player} &7({count}):", "{player}", target.name, "{count}", Integer.toString(list.size()));
                            for (NativeModeration.LogEntry e : list) {
                                say(platform, source, "moderation.notes-entry", "&7[#{id}] &8{date} &f{actor}&7: &f{message}",
                                        "{id}", Integer.toString(e.id), "{date}", formatDate(e.createdAtMillis),
                                        "{actor}", e.actor, "{message}", e.text);
                            }
                            return 1;
                        })
                        .then(RequiredArgumentBuilder.<S, String>argument("note", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    S source = ctx.getSource();
                                    ResolvedPlayer<P> target = resolveKnown(platform, source,
                                            StringArgumentType.getString(ctx, "player"));
                                    if (target == null) return 0;
                                    String text = StringArgumentType.getString(ctx, "note").trim();
                                    String actor = actorName(platform, source);
                                    NativeModeration.LogEntry added = new NativeModeration(platform.dataDirectory(source))
                                            .addNote(target.id, actor, text, System.currentTimeMillis());
                                    if (added == null) {
                                        say(platform, source, "moderation.save-failed", "{prefix} &cThat could not be saved.");
                                        return 0;
                                    }
                                    say(platform, source, "moderation.note-added", "{prefix} &aAdded note &f#{id} &afor &f{player}&a.", "{id}", Integer.toString(added.id), "{player}", target.name);
                                    if (discord != null) {
                                        discord.postNote(platform.config(source), actor, target.name, text);
                                    }
                                    return 1;
                                })));
        registerAliases(dispatcher, notes, "notes", "note");

        LiteralArgumentBuilder<S> unnote = LiteralArgumentBuilder.<S>literal("allium:unnote")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .then(RequiredArgumentBuilder.<S, Integer>argument("id", IntegerArgumentType.integer(1))
                                .executes(ctx -> {
                                    S source = ctx.getSource();
                                    ResolvedPlayer<P> target = resolveKnown(platform, source,
                                            StringArgumentType.getString(ctx, "player"));
                                    if (target == null) return 0;
                                    int id = IntegerArgumentType.getInteger(ctx, "id");
                                    if (!new NativeModeration(platform.dataDirectory(source)).removeNote(target.id, id)) {
                                        say(platform, source, "moderation.discipline.note-not-found", "{prefix} &cStaff note &f#{id} &cwas not found.", "{id}", Integer.toString(id));
                                        return 0;
                                    }
                                    say(platform, source, "moderation.discipline.note-removed", "{prefix} &aRemoved staff note &f#{id} &afor &f{player}&a. Audit history retained.",
                                            "{id}", Integer.toString(id), "{player}", target.name);
                                    return 1;
                                })));
        registerAliases(dispatcher, unnote, "unnote", "delnote");
    }

    private static <S, P> int showWarnings(NativePlatform<S, P> platform, S source, UUID targetId, String targetName) {
        List<NativeModeration.LogEntry> list = new NativeModeration(platform.dataDirectory(source)).warnings(targetId);
        if (list.isEmpty()) {
            say(platform, source, "moderation.warnings-empty", "{prefix} &f{player} &7has no warnings.", "{player}", targetName);
            return 1;
        }
        say(platform, source, "moderation.warnings-header", "{prefix} &fWarnings for &e{player} &7({count}):", "{player}", targetName, "{count}", Integer.toString(list.size()));
        for (NativeModeration.LogEntry e : list) {
            say(platform, source, "moderation.warnings-entry", "&7[#{id}] &8{date} &f{actor}&7: &f{message}",
                    "{id}", Integer.toString(e.id), "{date}", formatDate(e.createdAtMillis), "{actor}", e.actor, "{message}", e.text);
        }
        return 1;
    }

    // ==================== /freeze, /kickall, /vanish ====================

    private static <S, P> void registerFreezeKickVanish(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                        NativeModeration.SessionState modState,
                                                        NativeDiscordRelay discord,
                                                        SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> freeze = LiteralArgumentBuilder.<S>literal("allium:freeze")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> freeze(platform, modState, discord, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), false))
                        .then(NativeMessages.silentFlag(platform, ctx -> freeze(platform, modState, discord,
                                ctx.getSource(), StringArgumentType.getString(ctx, "player"), true))));
        registerAliases(dispatcher, freeze, "freeze", "unfreeze");

        LiteralArgumentBuilder<S> kickall = LiteralArgumentBuilder.<S>literal("allium:kickall")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> executeKickAll(platform, discord, ctx.getSource(), "Kicked by staff."))
                .then(RequiredArgumentBuilder.<S, String>argument("reason", StringArgumentType.greedyString())
                        .executes(ctx -> executeKickAll(platform, discord, ctx.getSource(),
                                StringArgumentType.getString(ctx, "reason"))));
        registerAliases(dispatcher, kickall, "kickall");

        LiteralArgumentBuilder<S> vanish = LiteralArgumentBuilder.<S>literal("allium:vanish")
                .requires(platform.operatorPermission("allium.vanish"))
                .executes(ctx -> vanish(platform, modState, ctx.getSource(), null, null))
                .then(LiteralArgumentBuilder.<S>literal("setlevel")
                        .then(RequiredArgumentBuilder.<S, Integer>argument("level", IntegerArgumentType.integer())
                                .executes(ctx -> vanishSetLevel(platform, modState, ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "level")))))
                .then(RequiredArgumentBuilder.<S, String>argument("arg1", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> vanish(platform, modState, ctx.getSource(),
                                StringArgumentType.getString(ctx, "arg1"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("arg2", StringArgumentType.word())
                                .suggests(onlinePlayers)
                                .executes(ctx -> vanish(platform, modState, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "arg1"),
                                        StringArgumentType.getString(ctx, "arg2")))));
        registerAliases(dispatcher, vanish, "vanish", "v");
    }

    /**
     * {@code /vanish [on|off|<level>] [player|level]}: as on Paper, with PremiumVanish-style
     * levels when layered permissions are on.
     */
    private static <S, P> int vanish(NativePlatform<S, P> platform, NativeModeration.SessionState modState,
                                     S source, String arg1, String arg2) {
        Boolean desired = null;
        String targetName = null;
        String levelArg = null;
        if (arg1 != null && arg2 == null) {
            desired = parseVanishState(arg1);
            if (desired == null) {
                if (isNumericArg(arg1)) levelArg = arg1;
                else targetName = arg1;
            }
        } else if (arg1 != null) {
            desired = parseVanishState(arg1);
            if (desired != null) {
                if (isNumericArg(arg2)) {
                    if (Boolean.FALSE.equals(desired)) return vanishUsage(platform, source);
                    levelArg = arg2;
                } else {
                    targetName = arg2;
                }
            } else if (isNumericArg(arg2)) {
                targetName = arg1;
                levelArg = arg2;
            } else {
                return vanishUsage(platform, source);
            }
        }
        P target;
        if (targetName != null) {
            if (!NativeHelpCommands.permitted(platform, source, "allium.vanish.others")) {
                say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to use {cmd}.",
                        "{cmd}", "vanish for others");
                return 0;
            }
            target = NativeCommands.resolvePlayer(platform, source, targetName);
            if (target == null) return 0;
            if (!NativeVanishLevels.canSeeVanished(platform, modState, source, target)) {
                say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", targetName);
                return 0;
            }
        } else {
            target = requirePlayer(platform, source);
            if (target == null) return 0;
        }
        Integer level = null;
        if (levelArg != null) {
            level = checkedVanishLevel(platform, source, target, levelArg);
            if (level == null) return 0;
        }
        return applyVanish(platform, modState, source, target, desired, level);
    }

    /** {@code /vanish setlevel <level>}: change your own level while vanished (PremiumVanish's {@code /pv setlevel}). */
    private static <S, P> int vanishSetLevel(NativePlatform<S, P> platform, NativeModeration.SessionState modState,
                                             S source, int level) {
        P self = requirePlayer(platform, source);
        if (self == null) return 0;
        if (!NativeVanishLevels.settings(platform, source).layered) {
            say(platform, source, "moderation.vanish-layered-disabled",
                    "{prefix} &cLayered vanish permissions are not enabled (`moderation.vanish.layered-permissions`).");
            return 0;
        }
        if (!modState.isVanished(platform.id(self))) {
            say(platform, source, "moderation.vanish-not-vanished", "{prefix} &cYou are not vanished right now!");
            return 0;
        }
        if (parseVanishLevel(platform, source, Integer.toString(level)) == null) return 0;
        if (!NativePermissions.has(platform.id(self), "allium.vanish.setlevel", platform.isGamemasterPlayer(self))) {
            say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to use {cmd}.",
                    "{cmd}", "vanish setlevel");
            return 0;
        }
        if (NativeVanishLevels.settings(platform, source).strictSetLevel
                && !NativeVanishLevels.maySetLevel(platform, source, level)) {
            say(platform, source, "moderation.vanish-level-denied",
                    "{prefix} &cYou are not allowed to set your level to {level}!", "{level}", Integer.toString(level));
            return 0;
        }
        return applyVanish(platform, modState, source, self, Boolean.TRUE, Integer.valueOf(level));
    }

    private static <S, P> int applyVanish(NativePlatform<S, P> platform, NativeModeration.SessionState modState,
                                          S source, P target, Boolean desired, Integer requestedLevel) {
        UUID targetId = platform.id(target);
        String targetName = platform.name(target);
        int previousLevel = modState.vanishLevel(targetId);
        boolean previous = previousLevel > 0;
        boolean next = desired != null ? desired.booleanValue() : requestedLevel != null || !previous;
        int max = NativeVanishLevels.settings(platform, source).maxLevel;
        int level = !next ? 0 : requestedLevel != null
                ? Math.max(1, Math.min(max, requestedLevel.intValue()))
                : previous ? previousLevel : Math.max(1, NativeVanishLevels.useLevel(platform, source, target));
        boolean levelChanged = previous && next && level != previousLevel;
        modState.setVanished(targetId, next, level);
        platform.onVanishChanged(target);
        P actor = platform.playerOrNull(source);
        boolean self = actor != null && platform.id(actor).equals(targetId);
        if (levelChanged) {
            tell(platform, source, target, "moderation.vanish-level-set",
                    "{prefix} &aYou set your vanish level to &f{level}&a!", "{level}", Integer.toString(level));
            if (!self) {
                say(platform, source, "moderation.vanish-level-set-other",
                        "{prefix} &aSet &f{player}&a's vanish level to &f{level}&a!",
                        "{player}", targetName, "{level}", Integer.toString(level));
            }
        } else if (self) {
            say(platform, source, next ? "moderation.vanish-on" : "moderation.vanish-off",
                    next ? "{prefix} &aVanish enabled. You are now hidden from players without &fallium.vanish.see&a."
                            : "{prefix} &7Vanish disabled. You are now visible.");
        } else {
            say(platform, source, next ? "moderation.vanish-other-on" : "moderation.vanish-other-off",
                    next ? "{prefix} &aEnabled vanish for &f{player}&a." : "{prefix} &7Disabled vanish for &f{player}&7.",
                    "{player}", targetName);
            tell(platform, source, target, next ? "moderation.vanish-on" : "moderation.vanish-off",
                    next ? "{prefix} &aVanish enabled. You are now hidden from players without &fallium.vanish.see&a."
                            : "{prefix} &7Vanish disabled. You are now visible.");
        }
        if (previous != next) {
            notifyStaff(platform, source, "[Staff] " + targetName + (next ? " vanished." : " reappeared."), targetId);
        }
        return 1;
    }

    private static <S, P> Integer checkedVanishLevel(NativePlatform<S, P> platform, S source, P target, String rawLevel) {
        if (!NativeVanishLevels.settings(platform, source).layered) {
            say(platform, source, "moderation.vanish-layered-disabled",
                    "{prefix} &cLayered vanish permissions are not enabled (`moderation.vanish.layered-permissions`).");
            return null;
        }
        Integer level = parseVanishLevel(platform, source, rawLevel);
        if (level == null) return null;
        if (level.intValue() > NativeVanishLevels.useLevel(platform, source, target)
                && !NativeVanishLevels.maySetLevel(platform, source, level.intValue())) {
            say(platform, source, "moderation.vanish-level-denied",
                    "{prefix} &cYou are not allowed to set your level to {level}!", "{level}", Integer.toString(level.intValue()));
            return null;
        }
        return level;
    }

    private static <S, P> Integer parseVanishLevel(NativePlatform<S, P> platform, S source, String raw) {
        int max = NativeVanishLevels.settings(platform, source).maxLevel;
        try {
            int level = Integer.parseInt(raw.trim());
            if (level >= 1 && level <= max) return Integer.valueOf(level);
        } catch (NumberFormatException notANumber) {
            // Falls through to the invalid-level message.
        }
        say(platform, source, "moderation.vanish-level-invalid",
                "{prefix} &c'{arg}' is not a valid vanish level (maximum {max}).",
                "{arg}", raw, "{max}", Integer.toString(max));
        return null;
    }

    private static <S, P> int vanishUsage(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: {usage}",
                "{usage}", "/vanish [on|off|<level>] [player|level]");
        return 0;
    }

    private static boolean isNumericArg(String raw) {
        return raw != null && raw.trim().matches("-?\\d+");
    }

    private static Boolean parseVanishState(String raw) {
        if (raw == null) return null;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if ("on".equals(value) || "enable".equals(value) || "true".equals(value)) return Boolean.TRUE;
        if ("off".equals(value) || "disable".equals(value) || "false".equals(value)) return Boolean.FALSE;
        return null;
    }

    private static <S, P> int freeze(NativePlatform<S, P> platform, NativeModeration.SessionState modState,
                                     NativeDiscordRelay discord, S source, String name, boolean silent) {
        P target = resolveOnline(platform, source, name);
        if (target == null) return 0;
        UUID targetId = platform.id(target);
        String targetName = platform.name(target);
        boolean frozen = modState.toggleFreeze(targetId);
        say(platform, source, frozen ? "moderation.frozen" : "moderation.unfrozen",
                frozen ? "{prefix} &bFroze &f{player}&b." : "{prefix} &aUnfroze &f{player}&a.", "{player}", targetName);
        P sender = platform.playerOrNull(source);
        boolean self = sender != null && targetId.equals(platform.id(sender));
        if (frozen) {
            NativeMessages.notifyTarget(platform, source, target, self, silent, "moderation.frozen-notice",
                    "{prefix} &bYou have been frozen by staff. Do not log out.",
                    "{prefix} &f{staff} &bfroze you. Do not log out.");
        } else {
            NativeMessages.notifyTarget(platform, source, target, self, silent, "moderation.unfrozen-notice",
                    "{prefix} &aYou have been unfrozen.", "{prefix} &f{staff} &aunfroze you.");
        }
        if (discord != null) {
            discord.postModeration(platform.config(source), frozen ? "freeze" : "unfreeze",
                    actorName(platform, source), targetName, null, null);
        }
        return 1;
    }

    private static <S, P> int executeKickAll(NativePlatform<S, P> platform, NativeDiscordRelay discord,
                                             S source, String reason) {
        P sender = platform.playerOrNull(source);
        UUID senderId = sender == null ? null : platform.id(sender);
        List<P> toKick = new ArrayList<P>();
        for (P online : platform.onlinePlayers(source)) {
            if (senderId != null && senderId.equals(platform.id(online))) continue;
            if (platform.isGamemasterPlayer(online)) continue;
            toKick.add(online);
        }
        String cleanReason = reason == null || reason.trim().isEmpty() ? "Kicked by staff." : reason.trim();
        for (P target : toKick) {
            platform.kick(target, cleanReason);
        }
        String actor = actorName(platform, source);
        if (toKick.isEmpty()) say(platform, source, "moderation.discipline.kickall-none", "{prefix} &7No players were kicked.");
        else say(platform, source, "moderation.discipline.kickall-success", "{prefix} &aKicked &f{count} &aplayer(s).", "{count}", Integer.toString(toKick.size()));
        if (discord != null && !toKick.isEmpty()) {
            discord.postModeration(platform.config(source), "kickall", actor,
                    toKick.size() + " player(s)", null, cleanReason);
        }
        return 1;
    }

    // ==================== /report & /helpop ====================

    private static <S, P> void registerReportsAndHelpOp(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                        NativeDiscordRelay discord, SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> report = LiteralArgumentBuilder.<S>literal("allium:report")
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .then(RequiredArgumentBuilder.<S, String>argument("reason", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    S source = ctx.getSource();
                                    String targetName = StringArgumentType.getString(ctx, "player");
                                    P onlineTarget = findOnline(platform, source, targetName);
                                    if (onlineTarget != null) targetName = platform.name(onlineTarget);
                                    String reason = StringArgumentType.getString(ctx, "reason").trim();
                                    String reporter = actorName(platform, source);
                                    NativeConfig cfg = platform.config(source);
                                    String alert = cfg.format("moderation.report-staff",
                                            "&8[&cReport&8] &f{reporter} &7reported &c{target}&8: &f{reason}",
                                            "{reporter}", reporter, "{target}", targetName, "{reason}", reason);
                                    notifyStaff(platform, source, alert, null);
                                    say(platform, source, "moderation.report-sent",
                                            "{prefix} &aYour report against &f{target} &ahas been sent to staff.",
                                            "{target}", targetName, "{player}", targetName);
                                    if (discord != null) {
                                        discord.postReport(cfg, reporter, targetName, reason);
                                    }
                                    return 1;
                                })));
        registerAliases(dispatcher, report, "report");

        LiteralArgumentBuilder<S> helpop = LiteralArgumentBuilder.<S>literal("allium:helpop")
                .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            String message = StringArgumentType.getString(ctx, "message").trim();
                            String requester = actorName(platform, source);
                            NativeConfig cfg = platform.config(source);
                            String alert = cfg.format("moderation.helpop-staff",
                                    "&8[&eHelpOp&8] &f{player}&8: &f{message}",
                                    "{player}", requester, "{message}", message);
                            notifyStaff(platform, source, alert, null);
                            say(platform, source, "moderation.helpop-sent",
                                    "{prefix} &aYour help request has been sent to staff.");
                            if (discord != null) {
                                discord.postReport(cfg, requester, null, message);
                            }
                            return 1;
                        }));
        registerAliases(dispatcher, helpop, "helpop", "achelp");
    }

    // ==================== Shared Helpers ====================

    private static <S, P> void notifyStaff(NativePlatform<S, P> platform, S source, String message, UUID excludeId) {
        for (P online : platform.onlinePlayers(source)) {
            if (excludeId != null && excludeId.equals(platform.id(online))) continue;
            if (platform.isGamemasterPlayer(online)) {
                platform.send(online, message);
            }
        }
    }

    private static <S, P> String actorName(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        return player == null ? "Console" : platform.name(player);
    }

    private static String formatDate(long epochMillis) {
        if (epochMillis <= 0L) return "unknown";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(epochMillis));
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
