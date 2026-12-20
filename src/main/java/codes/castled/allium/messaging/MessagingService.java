package codes.castled.allium.messaging;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.message.Messages;
import codes.castled.allium.moderation.MuteRecord;
import codes.castled.allium.module.PreferencesModule;
import codes.castled.allium.preference.EffectivePreferences;
import codes.castled.allium.preference.PreferenceKey;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.text.FormattedText;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Private messages, for {@code /msg} and {@code /reply}. The policy is evaluated here, at
 * delivery, not in the command executors: a reply re-checks everything.
 *
 * <ul>
 *   <li>Toggled-off and ignoring recipients get the sender one generic message ("can't receive
 *       messages right now"); a vanished recipient the sender may not see looks offline.</li>
 *   <li>A blocked send produces nothing for the recipient: no message, no sound.</li>
 *   <li>The body is the sender's untrusted text ({@link UntrustedText}); the surrounding format
 *       comes from the lang file.</li>
 *   <li>The recipient hears the received message's sound at their message sound volume.</li>
 * </ul>
 */
public final class MessagingService implements Listener {

    private final PluginStart plugin;
    private final IgnoreService ignores;
    private final NotificationService notifications;
    private final ReplyTargets replies = new ReplyTargets();
    private volatile MuteSource mutes = MuteSource.NONE;
    private volatile VanishSource vanish = VanishSource.METADATA;

    public MessagingService(PluginStart plugin, IgnoreService ignores) {
        this.plugin = plugin;
        this.ignores = ignores;
        this.notifications = new NotificationRouter(plugin);
    }

    public NotificationService notifications() {
        return notifications;
    }

    public boolean muted(UUID player) {
        return mutes.isMuted(player) || !mutes.isMuteStateReady(player);
    }

    public MuteSource muteSource() {
        return mutes;
    }

    public void sendMutedNotice(CommandSender sender) {
        if (sender instanceof Player player) {
            if (!mutes.isMuteStateReady(player.getUniqueId())) {
                UtilitySupport.send(plugin, sender, Messages.MUTE_UNAVAILABLE);
                return;
            }
            Optional<MuteRecord> active = mutes.activeMute(player.getUniqueId());
            if (active.isPresent()) {
                MuteRecord record = active.get();
                UtilitySupport.send(
                        plugin,
                        sender,
                        Messages.MUTE_BLOCKED,
                        "{remaining}", record.formattedRemaining(mutes.nowMillis()),
                        "{reason}", record.reason()
                );
                return;
            }
        }
        UtilitySupport.send(plugin, sender, Messages.MSG_MUTED);
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
    }

    public void disable() {
        HandlerList.unregisterAll(this);
    }

    /** Moderation plugs its mutes in here (no one is muted by default). */
    public void setMuteSource(MuteSource source) {
        mutes = source == null ? MuteSource.NONE : source;
    }

    /** Allium's own vanish plugs in here (the default reads the common {@code vanished} metadata). */
    public void setVanishSource(VanishSource source) {
        vanish = source == null ? VanishSource.METADATA : source;
    }

    public VanishSource vanish() {
        return vanish;
    }

    static UUID idOf(CommandSender sender) {
        return sender instanceof Player p ? p.getUniqueId() : ReplyTargets.CONSOLE;
    }

    /** Whether {@code viewer} may see {@code target} (vanish levels and hidePlayer). */
    public boolean visibleTo(CommandSender viewer, Player target) {
        if (!(viewer instanceof Player player)) {
            return true;
        }
        if (vanish.isVanished(target)) {
            return vanish.canSeeVanished(player, target);
        }
        if (viewer.hasPermission(MessagePolicy.SEE_VANISHED)) {
            return true;
        }
        return !vanish.hiddenFrom(player, target);
    }

    /**
     * The online player called {@code name} as {@code viewer} sees them: an exact name first, then a
     * unique name prefix among players visible to the viewer. A hidden player matches only by exact
     * name, so a vanished player still gets NOT_FOUND from the policy, like an offline one.
     */
    @Nullable
    public Player find(CommandSender viewer, String name) {
        Player exact = Bukkit.getPlayerExact(name);
        if (exact != null) {
            return exact;
        }
        String prefix = name.toLowerCase(Locale.ROOT);
        Player match = null;
        for (Player online : List.copyOf(Bukkit.getOnlinePlayers())) {
            if (online.getName().toLowerCase(Locale.ROOT).startsWith(prefix) && visibleTo(viewer, online)) {
                if (match != null) {
                    return null;
                }
                match = online;
            }
        }
        return match;
    }

    /**
     * Sends {@code body} from {@code sender} to {@code recipient} ({@code null} when no such player
     * is online), naming them {@code typedName} in any refusal.
     */
    public MessagePolicy.Outcome send(CommandSender sender, @Nullable CommandSender recipient, String typedName, String body) {
        typedName = safeName(typedName);
        boolean senderBlocked = sender instanceof Player p && (mutes.isMuted(p.getUniqueId()) || !mutes.isMuteStateReady(p.getUniqueId()));
        MessagePolicy.Sender from = new MessagePolicy.Sender(sender instanceof Player p ? p.getUniqueId() : null, sender::hasPermission,
                senderBlocked);
        MessagePolicy.Recipient to = recipientOf(sender, recipient);
        MessagePolicy.Outcome outcome = MessagePolicy.decide(from, to);
        String shownName = recipient instanceof Player target ? target.getName() : recipient instanceof ConsoleCommandSender ? consoleName() : typedName;
        switch (outcome) {
            case DELIVER -> deliver(sender, recipient, body);
            case SENDER_MUTED -> sendMutedNotice(sender);
            case NOT_FOUND -> UtilitySupport.send(plugin, sender, Messages.PLAYER_NOT_FOUND, "{player}", typedName);
            case SELF -> UtilitySupport.send(plugin, sender, Messages.MSG_SELF);
            case CANNOT_RECEIVE -> UtilitySupport.send(plugin, sender, Messages.MSG_CANNOT_RECEIVE, "{player}", shownName);
            case UNAVAILABLE -> UtilitySupport.send(plugin, sender, Messages.PREFERENCES_UNAVAILABLE, "{player}", shownName);
        }
        return outcome;
    }

    /** {@code /reply}: to the last partner, re-checking the whole policy now. */
    /** Who {@code /reply} would answer for this player, if anyone. */
    public Optional<UUID> replyTarget(UUID participant) {
        return replies.target(participant);
    }

    private static final org.bukkit.NamespacedKey REPLY_MODE = new org.bukkit.NamespacedKey("allium", "reply_mode");

    public Optional<UUID> replyTarget(Player player) {
        var data = player.getPersistentDataContainer();
        Byte mode = data == null ? null : data.get(REPLY_MODE, org.bukkit.persistence.PersistentDataType.BYTE);
        return mode == null ? replyTarget(player.getUniqueId()) : replies.target(player.getUniqueId(), mode == 1);
    }

    public void toggleReplyMode(Player player) {
        UtilitySupport.onOwner(plugin, player, () -> {
            var data = player.getPersistentDataContainer();
            Byte mode = data.get(REPLY_MODE, org.bukkit.persistence.PersistentDataType.BYTE);
            boolean lastRecipient = mode == null || mode != 1;
            data.set(REPLY_MODE, org.bukkit.persistence.PersistentDataType.BYTE, (byte) (lastRecipient ? 1 : 0));
            plugin.getMessageManager().send(player, lastRecipient ? Messages.REPLY_LAST_RECIPIENT : Messages.REPLY_LAST_SENDER);
        });
    }

    public void reply(CommandSender sender, String body) {
        Optional<UUID> target = sender instanceof Player player ? replyTarget(player) : replies.target(idOf(sender));
        if (target.isEmpty()) {
            UtilitySupport.send(plugin, sender, Messages.MSG_NO_REPLY_TARGET);
            return;
        }
        CommandSender recipient = target.get().equals(ReplyTargets.CONSOLE) ? Bukkit.getConsoleSender() : Bukkit.getPlayer(target.get());
        if (recipient == null) {
            replies.forget(target.get());
            UtilitySupport.send(plugin, sender, Messages.MSG_NO_REPLY_TARGET);
            return;
        }
        if (recipient instanceof Player p && !visibleTo(sender, p)) {
            replies.clear(idOf(sender));
            UtilitySupport.send(plugin, sender, Messages.MSG_NO_REPLY_TARGET);
            return;
        }
        send(sender, recipient, recipient instanceof Player p ? p.getName() : consoleName(), body);
    }

    private MessagePolicy.Recipient recipientOf(CommandSender sender, @Nullable CommandSender recipient) {
        if (recipient == null) {
            return new MessagePolicy.Recipient(null, false, false, MessagePolicy.Acceptance.ACCEPTS, MessagePolicy.Ignore.NO);
        }
        if (!(recipient instanceof Player target)) {
            return new MessagePolicy.Recipient(ReplyTargets.CONSOLE, true, false, MessagePolicy.Acceptance.ACCEPTS, MessagePolicy.Ignore.NO);
        }
        boolean hidden = sender instanceof Player viewer && vanish.hiddenFrom(viewer, target);
        MessagePolicy.Ignore ignore = sender instanceof Player p
                ? (p.hasPermission("allium.chat.ignoreexempt") ? MessagePolicy.Ignore.NO : ignores.ignores(target.getUniqueId(), p.getUniqueId()))
                : MessagePolicy.Ignore.NO;
        return new MessagePolicy.Recipient(target.getUniqueId(), target.isOnline(), hidden, acceptance(target.getUniqueId()), ignore);
    }

    private MessagePolicy.Acceptance acceptance(UUID player) {
        PreferencesModule preferences = preferences();
        if (preferences == null) {
            return MessagePolicy.Acceptance.ACCEPTS; // no preferences module: nobody can toggle messages off
        }
        return switch (preferences.acceptance(player, PreferenceKey.ACCEPT_MESSAGES)) {
            case ACCEPTS -> MessagePolicy.Acceptance.ACCEPTS;
            case REFUSES -> MessagePolicy.Acceptance.REFUSES;
            case UNAVAILABLE -> MessagePolicy.Acceptance.UNAVAILABLE;
        };
    }

    @Nullable
    PreferencesModule preferences() {
        return plugin.getModuleManager().getModule("preferences") instanceof PreferencesModule module && module.isEnabled() ? module : null;
    }

    /** A typed name is untrusted too: keep only what a Minecraft name can contain before it goes into a template. */
    public static String safeName(String typed) {
        String kept = typed.replaceAll("[^A-Za-z0-9_]", "");
        return kept.isEmpty() ? "?" : kept.substring(0, Math.min(kept.length(), 16));
    }

    private String consoleName() {
        return plugin.getMessageManager().resolve(Messages.MSG_CONSOLE_NAME);
    }

    private String nameOf(CommandSender who) {
        return who instanceof Player p ? p.getName() : consoleName();
    }

    private void deliver(CommandSender sender, CommandSender recipient, String body) {
        FormattedText text = UntrustedText.parse(body, UntrustedText.Allow.of(sender::hasPermission));
        notifications.send(sender, new NotificationService.Notification(Messages.MSG_SENT,
                Map.of("{recipient}", nameOf(recipient)), text, NotificationService.Sound.SENT));
        notifications.send(recipient, new NotificationService.Notification(Messages.MSG_RECEIVED,
                Map.of("{sender}", nameOf(sender)), text, NotificationService.Sound.MESSAGE));
        replies.delivered(idOf(sender), idOf(recipient));
        notifySocialSpyDelivered(sender, recipient, text);
    }

    /**
     * Observes a successful delivery only. Never call for attempts or refusals: doing so could
     * expose ignore/toggle relationships. Each observer must see both participants right now.
     */
    public void notifySocialSpyDelivered(CommandSender sender, CommandSender recipient, FormattedText body) {
        if (exempt(sender) || exempt(recipient)) {
            return;
        }
        NotificationService.Notification notification = new NotificationService.Notification(Messages.SOCIALSPY_MESSAGE,
                Map.of("{sender}", nameOf(sender), "{recipient}", nameOf(recipient)), body, NotificationService.Sound.MESSAGE);
        PreferencesModule preferences = preferences();
        codes.castled.allium.moderation.StaffSpyService staffSpy = plugin.getModuleManager() != null
                && plugin.getModuleManager().getModule("moderation") instanceof codes.castled.allium.module.ModerationModule mod
                && mod.isEnabled() ? mod.spy() : null;
        if (preferences != null || staffSpy != null) {
            for (Player spy : List.copyOf(plugin.getServer().getOnlinePlayers())) {
                if (idOf(spy).equals(idOf(sender)) || idOf(spy).equals(idOf(recipient))
                        || !spy.hasPermission("allium.socialspy")) {
                    continue;
                }
                boolean globalOn = preferences != null
                        && preferences.effective(spy.getUniqueId()).map(EffectivePreferences::socialSpy).orElse(false);
                boolean targetOn = staffSpy != null
                        && ((sender instanceof Player sp && staffSpy.isSpyingMessagesTarget(spy.getUniqueId(), sp.getUniqueId()))
                        || (recipient instanceof Player rp && staffSpy.isSpyingMessagesTarget(spy.getUniqueId(), rp.getUniqueId())));
                if (!globalOn && !targetOn) {
                    continue;
                }
                if (BukkitServerThread.isFolia()) {
                    UtilitySupport.onOwner(plugin, spy, () -> {
                        if (spy.isOnline() && participantVisible(spy, sender) && participantVisible(spy, recipient)) {
                            notifications.send(spy, notification);
                        }
                    });
                } else {
                    if (!participantVisible(spy, sender) || !participantVisible(spy, recipient)) {
                        continue;
                    }
                    notifications.send(spy, notification);
                }
            }
        }
        // This explicit opt-in writes private content to server logs; console conversations are
        // already delivered there and must not be duplicated. Console can see hidden players.
        if (!(sender instanceof ConsoleCommandSender) && !(recipient instanceof ConsoleCommandSender)
                && plugin.getConfig().getBoolean("messaging.socialspy.log-to-console", false)) {
            notifications.send(plugin.getServer().getConsoleSender(), notification);
        }
    }

    private boolean participantVisible(Player spy, CommandSender participant) {
        return !(participant instanceof Player player) || visibleTo(spy, player);
    }

    private static boolean exempt(CommandSender participant) {
        // Console reports permission=true for arbitrary nodes, so exemption belongs to players.
        return participant instanceof Player player && player.hasPermission("allium.socialspy.exempt");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        replies.forget(event.getPlayer().getUniqueId());
    }
}
