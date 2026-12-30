package codes.castled.allium.brigadier;

import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.chatshare.ChatShares;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeChatChannels;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeEconomyBackend;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeTextPages;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * Shared Brigadier chat channel, staff chat, action, and live chat/lifecycle routing for native
 * Fabric (1.14–26.3) and NeoForge (1.20.2–26.3):
 * {@code /channel} ({@code /ch}), {@code /g}, {@code /l}, {@code /a} ({@code /ac}, {@code /amsg},
 * {@code /staffchat}), {@code /chatshow} and {@code /me} ({@code /action}).
 */
public final class NativeChatCommands {
    private NativeChatCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       NativePlayerInfo.SessionState playerSessions,
                                       NativeModeration.SessionState modState,
                                       NativeDiscordRelay discord) {
        SuggestionProvider<S> channelNames = (ctx, builder) -> {
            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
            if ("global".startsWith(rem)) builder.suggest("global");
            if ("local".startsWith(rem)) builder.suggest("local");
            if (platform.isGamemaster(ctx.getSource()) && "staff".startsWith(rem)) builder.suggest("staff");
            return builder.buildFuture();
        };

        // /channel [global|local|staff]
        LiteralArgumentBuilder<S> channel = LiteralArgumentBuilder.<S>literal("allium:channel")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    NativeConfig cfg = platform.config(source);
                    NativeChatChannels.Channel active = new NativeChatChannels(platform.dataDirectory(source))
                            .activeChannel(platform.id(player), cfg);
                    say(platform, source, "chat.channel-active", "{prefix} &7Active chat channel: &f{channel} &7(switch with &f/channel {channels}&7).",
                            "{channel}", active.title, "{channels}", platform.isGamemaster(source) ? "global|local|staff" : "global|local");
                    return 1;
                })
                .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                        .suggests(channelNames)
                        .executes(ctx -> switchChannel(platform, ctx.getSource(),
                                NativeChatChannels.Channel.fromName(StringArgumentType.getString(ctx, "name")))));
        registerAliases(dispatcher, channel, "channel", "ch");

        NativeCommandTree.Permission<S> canShow = NativeCommandTree.permission(platform, "allium.chatshow", true);
        LiteralArgumentBuilder<S> show = LiteralArgumentBuilder.<S>literal("allium:chatshow")
                .requires(canShow)
                .then(RequiredArgumentBuilder.<S, String>argument("type", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            S source = ctx.getSource();
                            P player = platform.playerOrNull(source);
                            if (player != null && canShow.test(source)) {
                                String prefix = builder.getRemaining().toLowerCase(Locale.ROOT);
                                NativeChatTokens.of(platform.config(source))
                                        .suggestions(platform.id(player), platform.isGamemasterPlayer(player)).stream()
                                        .filter(name -> name.startsWith(prefix)).sorted().limit(64).forEach(builder::suggest);
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P player = requirePlayer(platform, source);
                            if (player == null || !canShow.test(source)) return 0;
                            NativeConfig cfg = platform.config(source);
                            NativeChatChannels.Channel active = cfg.raw().getBoolean("chat.channels.enabled", true)
                                    ? new NativeChatChannels(platform.dataDirectory(source)).activeChannel(platform.id(player), cfg)
                                    : NativeChatChannels.Channel.GLOBAL;
                            if (active == NativeChatChannels.Channel.STAFF && !platform.isGamemasterPlayer(player)) {
                                say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
                                return 0;
                            }
                            return sendChannelCommand(platform, playerSessions, modState, discord, source, active,
                                    StringArgumentType.getString(ctx, "type"), true);
                        }));
        registerAliases(dispatcher, show, "chatshow", "viewchat", "showchat");

        // /g [message]
        LiteralArgumentBuilder<S> global = LiteralArgumentBuilder.<S>literal("allium:g")
                .executes(ctx -> switchChannel(platform, ctx.getSource(), NativeChatChannels.Channel.GLOBAL))
                .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                        .executes(ctx -> sendChannelCommand(platform, playerSessions, modState, discord, ctx.getSource(),
                                NativeChatChannels.Channel.GLOBAL, StringArgumentType.getString(ctx, "message"), false)));
        registerAliases(dispatcher, global, "g", "global", "shout");

        // /l [message]
        LiteralArgumentBuilder<S> local = LiteralArgumentBuilder.<S>literal("allium:l")
                .executes(ctx -> switchChannel(platform, ctx.getSource(), NativeChatChannels.Channel.LOCAL))
                .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                        .executes(ctx -> sendChannelCommand(platform, playerSessions, modState, discord, ctx.getSource(),
                                NativeChatChannels.Channel.LOCAL, StringArgumentType.getString(ctx, "message"), false)));
        registerAliases(dispatcher, local, "l", "local");

        // /a [message] (staff chat)
        LiteralArgumentBuilder<S> staff = LiteralArgumentBuilder.<S>literal("allium:a")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> toggleStaffChannel(platform, ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("message", StringArgumentType.greedyString())
                        .executes(ctx -> sendChannelCommand(platform, playerSessions, modState, discord, ctx.getSource(),
                                NativeChatChannels.Channel.STAFF, StringArgumentType.getString(ctx, "message"), false)));
        registerAliases(dispatcher, staff, "a", "ac", "amsg", "staffchat");

        // /me <action>
        LiteralArgumentBuilder<S> me = LiteralArgumentBuilder.<S>literal("allium:me")
                .then(RequiredArgumentBuilder.<S, String>argument("action", StringArgumentType.greedyString())
                        .executes(ctx -> sendAction(platform, playerSessions, ctx.getSource(),
                                StringArgumentType.getString(ctx, "action"))));
        registerAliases(dispatcher, me, "me", "action");
    }

    /** Linked account requests run on the server thread; the Discord handler owns their rate limits. */
    public static <S, P> ChatShare discordSnapshot(NativePlatform<S, P> platform, S source, String type,
                                                   NativeModeration.SessionState moderation) {
        P player = platform.playerOrNull(source);
        if (player == null || type == null || moderation == null) return null;
        UUID id = platform.id(player);
        NativeConfig cfg = platform.config(source);
        if (moderation.isVanished(id) || !cfg.isModuleEnabled("chat")
                || cfg.raw().getBoolean("chat.channels.list.default.exclude-from-discord", false)
                || NativeChatChannels.Channel.fromName(cfg.raw().getString("chat.channels.default-write-channel", "default"))
                        != NativeChatChannels.Channel.GLOBAL
                || !NativeChatTokens.of(cfg).canShare(id, platform.isGamemasterPlayer(player), type)
                || new NativeModeration(platform.dataDirectory(source)).activeMute(id, System.currentTimeMillis()) != null) return null;
        ChatShare share = platform.chatShare(player, type);
        return share != null && share.items.isEmpty() && ("item".equals(type) || "offhand".equals(type)) ? null : share;
    }

    /**
     * Handles a live chat message from Fabric ({@code ServerMessageEvents.ALLOW_CHAT_MESSAGE}) or
     * NeoForge ({@code ServerChatEvent}).
     *
     * @return {@code true} if Allium handled or blocked the message (caller should cancel vanilla broadcast).
     */
    public static <S, P> boolean handleChat(NativePlatform<S, P> platform, S source, P player,
                                            String rawMessage,
                                            NativePlayerInfo.SessionState playerSessions,
                                            NativeModeration.SessionState modState,
                                            NativeDiscordRelay discord) {
        if (player == null || rawMessage == null) return false;
        Path dir = platform.dataDirectory(source);
        UUID playerId = platform.id(player);
        String playerName = platform.name(player);
        long now = playerSessions != null ? playerSessions.now() : System.currentTimeMillis();

        if (playerSessions != null) {
            playerSessions.touchSession(playerId);
            NativeAfk.active(platform, source, player, playerSessions, modState);
        }

        // Mute check
        NativeModeration.MuteRecord mute = new NativeModeration(dir).activeMute(playerId, now);
        if (mute != null) {
            String rem = mute.isPermanent() ? "permanent"
                    : NativePlayerInfo.formatDuration(mute.remainingMillis(now));
            tell(platform, source, player, "moderation.mute-blocked",
                    "{prefix} &cYou are muted (&f{remaining}&c remaining). Reason: &f{reason}", "{remaining}", rem, "{reason}", mute.reason);
            return true;
        }

        NativeConfig cfg = platform.config(source);
        boolean isStaff = platform.isGamemasterPlayer(player);
        boolean channelsEnabled = cfg.raw().getBoolean("chat.channels.enabled", true);
        String displayName = displayNameOf(dir, playerId, playerName);

        NativeChatChannels.RoutedMessage routed;
        if (channelsEnabled) {
            NativeChatChannels.Channel active = new NativeChatChannels(dir).activeChannel(playerId, cfg);
            routed = NativeChatChannels.resolveOutgoing(active, isStaff, cfg, rawMessage);
        } else if (isStaff && rawMessage.startsWith("#") && !rawMessage.substring(1).trim().isEmpty()) {
            routed = new NativeChatChannels.RoutedMessage(NativeChatChannels.Channel.STAFF, rawMessage.substring(1).trim(), false);
        } else {
            routed = new NativeChatChannels.RoutedMessage(NativeChatChannels.Channel.GLOBAL, rawMessage, false);
        }
        NativeChatTokens.Body body = NativeChatTokens.of(cfg).expand(platform, source, player, playerSessions, routed.message, false);
        if (!channelsEnabled && routed.channel == NativeChatChannels.Channel.GLOBAL && !body.changed()) {
            relay(cfg, routed.channel, playerId, playerName, displayName, body, modState, discord);
            return false;
        }
        deliverRouted(platform, source, player, playerId, playerName, displayName, isStaff, cfg, routed, body, modState, discord);
        return true;
    }

    /** Lifecycle hook called when a player joins the server. */
    public static <S, P> void handleJoin(NativePlatform<S, P> platform, S source, P player,
                                         NativePlayerInfo.SessionState playerSessions,
                                         NativeModeration.SessionState modState,
                                         NativeDiscordRelay discord) {
        if (player == null) return;
        Path dir = platform.dataDirectory(source);
        UUID playerId = platform.id(player);
        String playerName = platform.name(player);
        long now = playerSessions != null ? playerSessions.now() : System.currentTimeMillis();

        NativePermissions.discoverBuiltInPermissions(playerId);
        if (playerSessions != null) {
            playerSessions.touchSession(playerId);
        }
        NativePlayerInfo info = new NativePlayerInfo(dir);
        info.recordPresence(playerId, playerName, platform.positionOf(player), now);

        NativeConfig cfg = platform.config(source);
        if (cfg.isModuleEnabled("economy")) {
            NativeEconomyBackend economy = platform.economyBackend(source);
            if (economy instanceof NativeEconomy) {
                ((NativeEconomy) economy).openAccount(playerId, playerName);
            }
        }
        // Re-enforce active jail on login
        NativeModeration mod = new NativeModeration(dir);
        NativeModeration.JailRecord jail = mod.activeJail(playerId, now);
        if (jail != null) {
            Homes.Position jailPos = mod.jailPosition(jail.jailName);
            if (jailPos != null) {
                platform.teleport(source, player, jailPos);
            }
            String rem = jail.isPermanent() ? "permanent"
                    : NativePlayerInfo.formatDuration(jail.remainingMillis(now));
            tell(platform, source, player, "moderation.jailed-notice", "{prefix} &cYou have been jailed in &f{jail} &c({duration}): &f{reason}",
                    "{jail}", jail.jailName, "{duration}", rem, "{reason}", jail.reason);
        }

        // Join MOTD
        if (cfg.raw().getBoolean("motd.show-on-join", true)) {
            NativeTextPages.Document doc = new NativeTextPages(dir).read("motd.txt", playerName);
            if (doc != null && !doc.index().isEmpty()) {
                String display = displayNameOf(dir, playerId, playerName);
                int online = platform.onlinePlayers(source).size();
                int max = platform.maxPlayers(source);
                String serverName = platform.serverName(source);
                for (String line : doc.index()) {
                    platform.send(player, NativeTextPages.renderLine(platform.expandPlaceholders(source, line),
                            playerName, display, online, max, serverName));
                }
            }
        }

        // Unread mail reminder
        int unread = info.readMail(playerId).size();
        if (unread > 0) {
            tell(platform, source, player, "mail.unread", "{prefix} &eYou have &f{count} &eunread mail. &f/mail read", "{count}", Integer.toString(unread));
        }

        // Discord join notice
        boolean vanished = modState != null && modState.isVanished(playerId);
        if (discord != null && !vanished && cfg.raw().getBoolean("join-and-quit-messages.join.enabled", true)) {
            discord.postLifecycle(cfg, playerName + " joined the game.");
        }
    }

    /** Lifecycle hook called when a player disconnects from the server. */
    public static <S, P> void handleQuit(NativePlatform<S, P> platform, S source, P player,
                                         NativePlayerInfo.SessionState playerSessions,
                                         NativeModeration.SessionState modState,
                                         NativeDiscordRelay discord) {
        if (player == null) return;
        Path dir = platform.dataDirectory(source);
        UUID playerId = platform.id(player);
        String playerName = platform.name(player);
        long now = playerSessions != null ? playerSessions.now() : System.currentTimeMillis();

        NativePlayerInfo info = new NativePlayerInfo(dir);
        info.recordPresence(playerId, playerName, platform.positionOf(player), now);
        if (playerSessions != null) {
            long elapsed = playerSessions.finishSession(playerId);
            if (elapsed > 0L) {
                info.addPlaytime(playerId, elapsed);
            }
        }

        NativeConfig cfg = platform.config(source);
        boolean vanished = modState != null && modState.isVanished(playerId);
        if (discord != null && !vanished && cfg.raw().getBoolean("join-and-quit-messages.quit.enabled", true)) {
            discord.postLifecycle(cfg, playerName + " left the game.");
        }
    }

    // ==================== Internal Helpers ====================

    private static <S, P> int switchChannel(NativePlatform<S, P> platform, S source, NativeChatChannels.Channel target) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        if (target == null) {
            say(platform, source, "chat.channel-unknown", "{prefix} &cUnknown channel.");
            return 0;
        }
        if (target == NativeChatChannels.Channel.STAFF && !platform.isGamemaster(source)) {
            say(platform, source, "chat.channel-join-denied", "{prefix} &cYou cannot join that channel.");
            return 0;
        }
        new NativeChatChannels(platform.dataDirectory(source)).setActiveChannel(platform.id(player), target);
        say(platform, source, "chat.channel-saved", "{prefix} &aChannel preference saved: &f{channel}&a.", "{channel}", target.title);
        return 1;
    }

    private static <S, P> int toggleStaffChannel(NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeConfig cfg = platform.config(source);
        NativeChatChannels channels = new NativeChatChannels(platform.dataDirectory(source));
        NativeChatChannels.Channel current = channels.activeChannel(platform.id(player), cfg);
        NativeChatChannels.Channel next = current == NativeChatChannels.Channel.STAFF
                ? NativeChatChannels.defaultChannel(cfg)
                : NativeChatChannels.Channel.STAFF;
        channels.setActiveChannel(platform.id(player), next);
        say(platform, source, "chat.channel-saved", "{prefix} &aChannel preference saved: &f{channel}&a.", "{channel}", next.title);
        return 1;
    }

    private static <S, P> int sendChannelCommand(NativePlatform<S, P> platform,
                                                 NativePlayerInfo.SessionState playerSessions,
                                                 NativeModeration.SessionState modState,
                                                 NativeDiscordRelay discord, S source,
                                                 NativeChatChannels.Channel channel, String message, boolean direct) {
        P sender = platform.playerOrNull(source);
        Path dir = platform.dataDirectory(source);
        NativeConfig cfg = platform.config(source);
        long now = playerSessions != null ? playerSessions.now() : System.currentTimeMillis();

        if (sender != null && (direct || channel != NativeChatChannels.Channel.STAFF)) {
            NativeModeration.MuteRecord mute = new NativeModeration(dir).activeMute(platform.id(sender), now);
            if (mute != null) {
                String rem = mute.isPermanent() ? "permanent"
                        : NativePlayerInfo.formatDuration(mute.remainingMillis(now));
                say(platform, source, "moderation.mute-blocked",
                        "{prefix} &cYou are muted (&f{remaining}&c remaining). Reason: &f{reason}", "{remaining}", rem, "{reason}", mute.reason);
                return 0;
            }
        }

        UUID senderId = sender == null ? null : platform.id(sender);
        String senderName = sender == null ? "Console" : platform.name(sender);
        String displayName = sender == null ? "Console" : displayNameOf(dir, senderId, senderName);
        boolean isStaff = sender == null || platform.isGamemasterPlayer(sender);
        NativeChatTokens.Body body = NativeChatTokens.of(cfg).expand(platform, source, sender, playerSessions, message, direct);
        if (body == null) return 0;
        NativeChatChannels.RoutedMessage routed = new NativeChatChannels.RoutedMessage(channel, message, false);
        deliverRouted(platform, source, sender, senderId, senderName, displayName, isStaff, cfg, routed, body, modState, discord);
        if (sender == null) {
            platform.reply(source, NativeChatChannels.formatChat(cfg, routed, senderName, displayName, true,
                    NativePermissions.ChatMeta.EMPTY, template -> platform.expandPlaceholders(source, template)));
        }
        return 1;
    }

    private static <S, P> int sendAction(NativePlatform<S, P> platform,
                                         NativePlayerInfo.SessionState playerSessions,
                                         S source, String action) {
        P sender = platform.playerOrNull(source);
        Path dir = platform.dataDirectory(source);
        long now = playerSessions != null ? playerSessions.now() : System.currentTimeMillis();
        if (sender != null) {
            NativeModeration.MuteRecord mute = new NativeModeration(dir).activeMute(platform.id(sender), now);
            if (mute != null) {
                String rem = mute.isPermanent() ? "permanent"
                        : NativePlayerInfo.formatDuration(mute.remainingMillis(now));
                say(platform, source, "moderation.mute-blocked",
                        "{prefix} &cYou are muted (&f{remaining}&c remaining). Reason: &f{reason}", "{remaining}", rem, "{reason}", mute.reason);
                return 0;
            }
        }
        UUID senderId = sender == null ? null : platform.id(sender);
        String senderName = sender == null ? "Console" : platform.name(sender);
        String displayName = sender == null ? "Console" : displayNameOf(dir, senderId, senderName);
        boolean isStaff = sender == null || platform.isGamemasterPlayer(sender);
        NativeConfig cfg = platform.config(source);
        NativeChatTokens.Body body = NativeChatTokens.of(cfg).expand(platform, source, sender, playerSessions, action, false);
        NativeText formatted = body.render(NativeChatChannels.formatAction(cfg, senderName, displayName, body.marked, isStaff,
                NativePermissions.chatMeta(senderId), template -> platform.expandPlaceholders(source, template)));
        NativeSettings settings = new NativeSettings(dir);
        for (P recipient : platform.onlinePlayers(source)) {
            if (senderId != null && !isStaff && settings.isIgnoring(platform.id(recipient), senderId)) {
                continue;
            }
            platform.send(recipient, formatted);
        }
        return 1;
    }

    private static <S, P> void deliverRouted(NativePlatform<S, P> platform, S source, P sender,
                                             UUID senderId, String senderName, String displayName,
                                             boolean isStaff, NativeConfig cfg,
                                             NativeChatChannels.RoutedMessage routed, NativeChatTokens.Body body,
                                             NativeModeration.SessionState modState, NativeDiscordRelay discord) {
        NativeChatChannels.RoutedMessage marked = new NativeChatChannels.RoutedMessage(routed.channel, body.marked, routed.question);
        NativeText formatted = body.render(NativeChatChannels.formatChat(cfg, marked, senderName, displayName, isStaff,
                NativePermissions.chatMeta(senderId), template -> platform.expandPlaceholders(source, template)));
        Path dir = platform.dataDirectory(source);

        if (routed.channel == NativeChatChannels.Channel.STAFF) {
            for (P online : platform.onlinePlayers(source)) {
                if (platform.isGamemasterPlayer(online) || (senderId != null && senderId.equals(platform.id(online)))) {
                    platform.send(online, formatted);
                }
            }
            relay(cfg, routed.channel, senderId, senderName, displayName, body, modState, discord);
            return;
        }

        NativeSettings settings = new NativeSettings(dir);
        if (routed.channel == NativeChatChannels.Channel.LOCAL && sender != null) {
            Homes.Position origin = platform.positionOf(sender);
            int radius = NativeChatChannels.localRadius(cfg);
            double maxSq = (double) radius * (double) radius;
            int heard = 0;
            for (P recipient : platform.onlinePlayers(source)) {
                UUID recId = platform.id(recipient);
                boolean isSelf = senderId != null && senderId.equals(recId);
                if (!isSelf) {
                    if (!isStaff && settings.isIgnoring(recId, senderId)) continue;
                    Homes.Position pos = platform.positionOf(recipient);
                    if (!origin.world.equals(pos.world)) continue;
                    double dx = pos.x - origin.x;
                    double dy = pos.y - origin.y;
                    double dz = pos.z - origin.z;
                    if (dx * dx + dy * dy + dz * dz > maxSq) continue;
                    heard++;
                }
                platform.send(recipient, formatted);
            }
            if (heard == 0) {
                tell(platform, source, sender, "chat.local-nobody", "{prefix} &7Nobody is near enough to hear you. Use &f/g &7or start with &f>&7.");
            }
            relay(cfg, routed.channel, senderId, senderName, displayName, body, modState, discord);
            return;
        }

        for (P recipient : platform.onlinePlayers(source)) {
            UUID recId = platform.id(recipient);
            if (senderId != null && !senderId.equals(recId) && !isStaff && settings.isIgnoring(recId, senderId)) {
                continue;
            }
            platform.send(recipient, formatted);
        }
        relay(cfg, routed.channel, senderId, senderName, displayName, body, modState, discord);
    }

    private static void relay(NativeConfig cfg, NativeChatChannels.Channel channel, UUID id, String name,
                              String displayName, NativeChatTokens.Body body, NativeModeration.SessionState moderation,
                              NativeDiscordRelay discord) {
        if (!cfg.isModuleEnabled("chat") || (id != null && moderation != null && moderation.isVanished(id))) return;
        boolean global = channel == NativeChatChannels.Channel.GLOBAL;
        boolean local = channel == NativeChatChannels.Channel.LOCAL;
        String route = global ? "list.default" : local ? "local-channel" : "list.staff-chat";
        if (cfg.raw().getBoolean("chat.channels." + route + ".exclude-from-discord", local)) return;
        if (discord == null && !(global && id != null && ChatShares.active())) return;
        String text = body.plain();
        if (global && id != null && ChatShares.publish("global", name, text, body.shares)) return;
        if (discord != null) discord.postChat(cfg, channel.id, id, name, displayName, text);
    }

    private static String displayNameOf(Path dataDir, UUID playerId, String realName) {
        if (playerId == null) return realName;
        String nick = new NativePlayerInfo(dataDir).nicknameOf(playerId);
        return nick != null ? NativePlayerInfo.translateColorCodes(nick) : realName;
    }

    private static <S, P> P requirePlayer(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        if (player == null) {
            say(platform, source, "error.player-only", "{prefix} &cThis command can only be used by players.");
        }
        return player;
    }

    private static <S> void registerAliases(CommandDispatcher<S> dispatcher, LiteralArgumentBuilder<S> root,
                                            String... labels) {
        NativeCommandTree.register(dispatcher, root, labels);
    }
}
