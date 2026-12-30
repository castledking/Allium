package codes.castled.allium.xray;

import codes.castled.allium.PluginStart;
import codes.castled.allium.discord.DiscordFeeds;
import codes.castled.allium.discord.StaffFeeds;
import codes.castled.allium.discord.StaffPost;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.xray.OreHistory.Mining;
import codes.castled.allium.xray.OreHistory.Window;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.persistence.PersistentDataType;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Owns async storage and staff alert delivery for the core Xray module. */
public final class XrayService implements AutoCloseable {
    static final String ALERTS = "allium.xray.alerts";
    private static final NamespacedKey MUTED = new NamespacedKey("allium", "xray_alerts_muted");

    @FunctionalInterface
    interface Query<T> {
        T read(OreHistory history) throws SQLException;
    }

    private final PluginStart plugin;
    private final OreHistory history;
    private final StaffFeeds feeds;
    private final ThreadPoolExecutor io;
    private final OreTracker tracker;
    private final OreGlow glow;
    private final AtomicLong lastWarning = new AtomicLong();
    private TaskHandle glowTick = TaskHandle.NONE;
    private volatile XraySettings settings;
    private volatile boolean closed;

    public XrayService(PluginStart plugin, OreHistory history, StaffFeeds feeds, XraySettings settings) {
        this.plugin = plugin;
        this.history = history;
        this.feeds = feeds;
        this.settings = settings;
        // A single worker keeps local discovery writes and rolling-window checks ordered.
        io = plugin.getScheduler().boundedPool("Allium-Xray", 1, 2048);
        tracker = new OreTracker(plugin, this::settings, this::record);
        glow = new OreGlow(plugin, this::settings, this::onGlowKey);
    }

    public void start() {
        var manager = plugin.getServer().getPluginManager();
        var host = PluginStart.bukkitPlugin(plugin);
        manager.registerEvents(tracker, host);
        manager.registerEvents(glow, host);
        glowTick = plugin.getScheduler().repeatOnServer(() -> {
            glow.tick();
            return !closed;
        }, 1_000L, 1_000L);
    }

    public void reload(XraySettings next) {
        settings = next;
        feeds.reload();
    }

    XraySettings settings() {
        return settings;
    }

    boolean alerts(Player player, Boolean requested) {
        var data = player.getPersistentDataContainer();
        boolean enabled = requested != null ? requested : !alertsEnabled(player);
        if (enabled) data.remove(MUTED);
        else data.set(MUTED, PersistentDataType.BYTE, (byte) 1);
        return enabled;
    }

    /** Toggles the spectator ore glow; the caller checks the game mode for its own message. */
    boolean glow(Player player, Boolean requested) {
        return glow.toggle(player, requested);
    }

    /** Swap Hands key toggle (rebindable to X): confirm on the player's own thread. */
    private void onGlowKey(Player player) {
        boolean on = glow.toggle(player, null);
        BukkitServerThread.onOwner(plugin, plugin.getScheduler(), player,
                () -> plugin.getMessageManager().send(player, on ? Messages.XRAY_GLOW_ON : Messages.XRAY_GLOW_OFF));
    }

    private static boolean alertsEnabled(Player player) {
        return !player.getPersistentDataContainer().has(MUTED, PersistentDataType.BYTE);
    }

    <T> void query(CommandSender sender, String permission, Query<T> query, Consumer<T> success) {
        if (!submit(() -> {
            try {
                T result = query.read(history);
                reply(sender, permission, () -> success.accept(result));
            } catch (SQLException | RuntimeException failure) {
                warn("Could not read mining history: " + failure.getMessage());
                reply(sender, permission, () -> plugin.getMessageManager().send(sender, Messages.XRAY_STORAGE_FAILED));
            }
        })) reply(sender, permission, () -> plugin.getMessageManager().send(sender, Messages.XRAY_STORAGE_FAILED));
    }

    void reply(CommandSender sender, String permission, Runnable reply) {
        if (closed) return;
        BukkitServerThread.runFor(plugin, plugin.getScheduler(), sender, () -> {
            if (!closed && sender.hasPermission(permission) && (!(sender instanceof Player player) || player.isOnline())) reply.run();
        }, () -> {}, 0);
    }

    private boolean record(OreTracker.Detection detection) {
        boolean queued = submit(() -> {
            Mining mining = detection.mining();
            var rule = detection.rule();
            boolean alerts = detection.settings().alerts();
            int windowSeconds = alerts && rule.threshold() > 0 ? rule.seconds() : 0;
            try {
                Window window = history.record(mining, windowSeconds);
                boolean rapid = crossesThreshold(mining, window, rule.threshold());
                if (alerts && mining.found() > 0 && (rapid || rule.discoveryAlerts()) && !closed) {
                    plugin.getScheduler().runOnServer(() -> announce(detection, window, rapid));
                }
            } catch (SQLException failure) {
                warn("Could not save ore mining data: " + failure.getMessage());
            }
        });
        if (!queued && !closed) warn("The ore storage queue is full. A mining record was dropped.");
        return queued;
    }

    static boolean crossesThreshold(Mining mining, Window window, int threshold) {
        return mining.found() > 0 && threshold > 0 && window.found() >= threshold
                && window.found() - mining.found() < threshold;
    }

    private void announce(OreTracker.Detection detection, Window window, boolean rapid) {
        if (closed || !settings.alerts()) return;
        Mining mining = detection.mining();
        String ore = detection.rule().name();
        long found = rapid ? window.found() : mining.found();
        long seconds = Math.max(1, (mining.time() - window.firstAt()) / 1_000L);
        Messages key = rapid ? Messages.XRAY_RAPID : mining.tnt() ? Messages.XRAY_TNT : Messages.XRAY_DISCOVERY;
        String[] replacements = {"{player}", mining.name(), "{count}", Long.toString(found), "{ore}", ore,
                "{world}", mining.site().world(), "{coordinates}", mining.site().coordinates(), "{seconds}", Long.toString(seconds)};
        for (Player player : List.copyOf(plugin.getServer().getOnlinePlayers())) {
            BukkitServerThread.onOwner(plugin, plugin.getScheduler(), player, () -> {
                if (!closed && player.isOnline() && player.hasPermission(ALERTS) && alertsEnabled(player)) {
                    plugin.getMessageManager().send(player, key, replacements);
                }
            });
        }
        if (settings.consoleAlerts()) plugin.getMessageManager().send(plugin.getServer().getConsoleSender(), key, replacements);
        if (rapid || settings.discordDiscoveries()) feeds.post(DiscordFeeds.Feed.XRAY, post(mining, ore, found, seconds, rapid));
    }

    private static StaffPost post(Mining mining, String ore, long found, long seconds, boolean rapid) {
        var fields = new ArrayList<>(List.of(new StaffPost.Field("Player", mining.name(), true),
                new StaffPost.Field("Ore", ore, true), new StaffPost.Field("Blocks found", Long.toString(found), true),
                new StaffPost.Field("Location", mining.site().world() + " (" + mining.site().coordinates() + ")", false),
                new StaffPost.Field("Method", mining.tnt() ? "TNT" : "Mining", true)));
        if (rapid) fields.add(new StaffPost.Field("Elapsed", seconds + "s", true));
        return new StaffPost(rapid ? "Rapid ore discoveries" : "Ore discovery", rapid ? 0xE67E22 : 0x27AE60,
                fields, null, Instant.ofEpochMilli(mining.time()));
    }

    private boolean submit(Runnable action) {
        if (closed) return false;
        try {
            io.execute(action);
            return true;
        } catch (RejectedExecutionException busy) {
            return false;
        }
    }

    private void warn(String message) {
        long now = System.currentTimeMillis();
        long previous = lastWarning.get();
        if (now - previous >= 60_000 && lastWarning.compareAndSet(previous, now)) plugin.logger().warning("Xray: " + message);
    }

    @Override
    public void close() {
        closed = true;
        glowTick.cancel();
        HandlerList.unregisterAll(tracker);
        HandlerList.unregisterAll(glow);
        glow.close();
        io.shutdown();
        try {
            if (!io.awaitTermination(3, TimeUnit.SECONDS)) {
                int dropped = io.shutdownNow().size();
                plugin.logger().warning("Xray storage did not finish before shutdown. Pending operations dropped: " + dropped);
            }
        } catch (InterruptedException interrupted) {
            io.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
