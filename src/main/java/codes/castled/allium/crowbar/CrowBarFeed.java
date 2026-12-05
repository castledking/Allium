package codes.castled.allium.crowbar;

import codes.castled.allium.PluginStart;
import codes.castled.allium.naming.PlayerNameVisibility;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import com.google.gson.JsonObject;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.event.player.PlayerUnregisterChannelEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.Messenger;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Publishes complete, same-world staff snapshots in CrowBar's existing wire format. */
public final class CrowBarFeed implements Listener, AutoCloseable {
    static final String CHANNEL = "crowbar:player_data";
    static final String PERMISSION = "allium.crowbar";
    private static final long INTERVAL_MILLIS = 250;
    private static final byte[] START = "{\"players\":[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] END = "]}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] EMPTY = "{\"players\":[]}".getBytes(StandardCharsets.UTF_8);

    private record Marker(Player player, UUID world, boolean vanished, byte[] json) {}

    private final PluginStart plugin;
    private final Plugin host;
    private final Map<UUID, Player> listeners = new ConcurrentHashMap<>();
    private final Set<UUID> sent = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile Map<String, Integer> colors;
    private volatile boolean closed;
    private TaskHandle timer = TaskHandle.NONE;

    public CrowBarFeed(PluginStart plugin, Map<String, Integer> colors) {
        this.plugin = plugin;
        this.host = PluginStart.bukkitPlugin(plugin);
        this.colors = colors;
    }

    public static Map<String, Integer> readColors(ConfigurationSection config) {
        var section = config.getConfigurationSection("player-colors");
        if (section == null) return Map.of();
        Map<String, Integer> colors = new HashMap<>();
        for (String player : section.getKeys(false)) {
            String color = section.getString(player, "");
            if (color.matches("#?[0-9a-fA-F]{6}")) {
                colors.put(player.toLowerCase(Locale.ROOT), Integer.parseInt(color.replace("#", ""), 16));
            }
        }
        return Map.copyOf(colors);
    }

    public void updateColors(Map<String, Integer> colors) {
        this.colors = colors;
    }

    public void start() {
        var server = plugin.getServer();
        server.getMessenger().registerOutgoingPluginChannel(host, CHANNEL);
        server.getPluginManager().registerEvents(this, host);
        for (Player player : server.getOnlinePlayers()) {
            if (BukkitServerThread.isFolia()) {
                BukkitServerThread.runFor(plugin, plugin.getScheduler(), player, () -> subscribeIfListening(player), () -> {}, 0);
            } else {
                subscribeIfListening(player);
            }
        }
        timer = plugin.getScheduler().repeatOnServer(this::tick, INTERVAL_MILLIS, INTERVAL_MILLIS);
    }

    private void subscribeIfListening(Player player) {
        if (!closed && isListening(player)) listeners.put(player.getUniqueId(), player);
    }

    @EventHandler
    public void registered(PlayerRegisterChannelEvent event) {
        if (!closed && CHANNEL.equals(event.getChannel())) {
            Player player = event.getPlayer();
            listeners.put(player.getUniqueId(), player);
        }
    }

    @EventHandler
    public void unregistered(PlayerUnregisterChannelEvent event) {
        if (CHANNEL.equals(event.getChannel())) forget(event.getPlayer());
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        forget(event.getPlayer());
    }

    private void forget(Player player) {
        if (listeners.remove(player.getUniqueId(), player)) sent.remove(player.getUniqueId());
    }

    private boolean tick() {
        if (closed) return false;
        if (listeners.isEmpty() || !refreshing.compareAndSet(false, true)) return true;
        var online = List.copyOf(plugin.getServer().getOnlinePlayers());
        Map<String, Integer> palette = colors;
        collect(List.copyOf(listeners.values()), this::authorizedViewer).thenCompose(viewers -> {
            if (closed || viewers.isEmpty()) return CompletableFuture.completedFuture(List.<Player>of());
            return collect(online, player -> capture(player, palette)).thenCompose(markers -> {
                var worlds = markers.stream().collect(Collectors.groupingBy(Marker::world));
                return collect(viewers, viewer -> {
                    publish(viewer, worlds);
                    return (Player) null;
                });
            });
        }).whenComplete((unused, failure) -> {
            refreshing.set(false);
            if (failure != null && !closed) plugin.getLogger().warning("CrowBar snapshot failed: " + failure.getMessage());
        });
        return true;
    }

    /** Use entity owners on Folia, and let retired players complete the batch without a sample. */
    private <T> CompletableFuture<List<T>> collect(Collection<? extends Player> players, Function<Player, T> sample) {
        var tasks = new ArrayList<CompletableFuture<T>>(players.size());
        for (Player player : players) {
            var result = new CompletableFuture<T>();
            tasks.add(result);
            Runnable capture = () -> {
                try {
                    result.complete(closed ? null : sample.apply(player));
                } catch (RuntimeException failure) {
                    result.completeExceptionally(failure);
                }
            };
            if (BukkitServerThread.isFolia()) {
                TaskHandle task = BukkitServerThread.runFor(plugin, plugin.getScheduler(), player, capture, () -> result.complete(null), 0);
                if (task == TaskHandle.NONE) result.complete(null);
            } else {
                capture.run();
            }
        }
        return CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new))
                .thenApply(unused -> tasks.stream().map(CompletableFuture::join).filter(Objects::nonNull).toList());
    }

    private Player authorizedViewer(Player player) {
        if (!isListening(player) || listeners.get(player.getUniqueId()) != player) return null;
        if (player.hasPermission(PERMISSION)) return player;
        if (sent.remove(player.getUniqueId())) send(player, EMPTY);
        return null;
    }

    private static boolean isListening(Player player) {
        return player.isOnline() && player.getListeningPluginChannels().contains(CHANNEL);
    }

    private static Marker capture(Player player, Map<String, Integer> colors) {
        if (!player.isOnline() || player.hasMetadata("NPC")) return null;
        var location = player.getLocation();
        if (location.getWorld() == null) return null;
        boolean vanished = PlayerNameVisibility.isVanished(player);
        var helmet = player.getInventory().getHelmet();
        boolean disguised = helmet != null && (helmet.getType() == Material.CARVED_PUMPKIN || helmet.getType() == Material.PLAYER_HEAD);
        var json = new JsonObject();
        UUID id = player.getUniqueId();
        json.addProperty("uuid", id.toString());
        json.addProperty("name", player.getName());
        json.addProperty("x", location.getX());
        json.addProperty("y", location.getY());
        json.addProperty("z", location.getZ());
        json.addProperty("wearingPumpkin", disguised);
        json.addProperty("sneaking", player.isSneaking());
        json.addProperty("vanished", vanished);
        Integer override = colors.get(player.getName().toLowerCase(Locale.ROOT));
        json.addProperty("teamColor", override == null ? generatedColor(id) : override);
        return new Marker(player, location.getWorld().getUID(), vanished, json.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void publish(Player viewer, Map<UUID, List<Marker>> worlds) {
        if (closed || authorizedViewer(viewer) == null) return;
        UUID world = viewer.getWorld().getUID();
        boolean seeVanish = viewer.hasPermission("allium.vanish.see");
        var payload = new ByteArrayOutputStream();
        payload.writeBytes(START);
        for (Marker marker : worlds.getOrDefault(world, List.of())) {
            Player target = marker.player();
            if (target == viewer || !target.isOnline() || !world.equals(target.getWorld().getUID())
                    || !viewer.canSee(target) || !seeVanish && (marker.vanished() || PlayerNameVisibility.isVanished(target))) continue;
            boolean first = payload.size() == START.length;
            if (payload.size() + marker.json().length + END.length + (first ? 0 : 1) > Messenger.MAX_MESSAGE_SIZE) break;
            if (!first) payload.write(',');
            payload.writeBytes(marker.json());
        }
        payload.writeBytes(END);
        sent.add(viewer.getUniqueId());
        send(viewer, payload.toByteArray());
    }

    private void send(Player viewer, byte[] payload) {
        try {
            viewer.sendPluginMessage(host, CHANNEL, payload);
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            // A connection or the outgoing channel can close between admission and send.
        }
    }

    private static int generatedColor(UUID id) {
        long hash = Integer.toUnsignedLong(id.hashCode());
        float hue = (float) ((hash * 137.508) % 360 / 360);
        float saturation = 0.75f + ((hash >> 8) & 0xFF) / 255f * 0.20f;
        float brightness = 0.85f + ((hash >> 16) & 0xFF) / 255f * 0.15f;
        return Color.HSBtoRGB(hue, saturation, brightness) & 0xFFFFFF;
    }

    @Override public void close() {
        closed = true;
        timer.cancel();
        HandlerList.unregisterAll(this);
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(host, CHANNEL);
        listeners.clear();
        sent.clear();
    }
}
