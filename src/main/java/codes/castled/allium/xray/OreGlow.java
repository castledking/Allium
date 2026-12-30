package codes.castled.allium.xray;

import codes.castled.allium.PluginStart;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.xray.OreMarks.Pos;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Spectator-only ore outlines for staff with {@code /xray glow}: real {@link BlockDisplay}
 * entities (the GriefPrevention3D {@code GlowingVisualization} pattern) hidden from everyone
 * except their owner. A periodic scan around each opted-in player diffs against the displays
 * already shown, so moving only spawns and removes the difference. Session state only: quitting
 * or leaving spectator removes the outlines.
 */
final class OreGlow implements Listener, AutoCloseable {
    static final String TAG = "allium_xray_glow";
    static final String PERMISSION = "allium.xray.glow";
    private static final int RESCAN_BLOCKS = 16;
    private static final long RESCAN_MILLIS = 5_000L;
    private static final float SCALE = 1.005f;

    private record Shown(BlockDisplay display, Material material) {}

    private static final class Track {
        final Map<Pos, Shown> shown = new ConcurrentHashMap<>();
        volatile World world;
        volatile int x;
        volatile int y;
        volatile int z;
        volatile long lastScan;
    }

    private final PluginStart plugin;
    private final Supplier<XraySettings> settings;
    private final Consumer<Player> keyToggle;
    private final Map<UUID, Track> tracks = new ConcurrentHashMap<>();
    private volatile boolean closed;

    OreGlow(PluginStart plugin, Supplier<XraySettings> settings) {
        this(plugin, settings, player -> {});
    }

    OreGlow(PluginStart plugin, Supplier<XraySettings> settings, Consumer<Player> keyToggle) {
        this.plugin = plugin;
        this.settings = settings;
        this.keyToggle = keyToggle;
    }

    /** Flips or sets one player's state and returns the new state. Entity work runs on the player's thread. */
    boolean toggle(Player player, Boolean requested) {
        boolean enabled = requested != null ? requested : !tracks.containsKey(player.getUniqueId());
        if (closed) return false;
        if (!enabled) {
            disable(player);
            return false;
        }
        tracks.computeIfAbsent(player.getUniqueId(), id -> new Track());
        onPlayer(player, () -> refresh(player));
        return true;
    }

    boolean enabled(Player player) {
        return tracks.containsKey(player.getUniqueId());
    }

    /** One second tick: rescan players who moved or whose last scan aged out. */
    void tick() {
        if (closed) return;
        for (UUID id : tracks.keySet()) {
            Player player = plugin.getServer().getPlayer(id);
            if (player == null) {
                tracks.remove(id);
                continue;
            }
            if (player.getGameMode() != GameMode.SPECTATOR) {
                disable(player);
                continue;
            }
            onPlayer(player, () -> refresh(player));
        }
    }

    /**
     * Instant toggle: a vanilla dialog cannot act on open (the server hears nothing until a
     * button is clicked), but Swap Hands is a rebindable keybind the client always sends.
     * Staff bind it to X in Controls and a spectator press toggles immediately, no dialog.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void swapHands(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        if (player.getGameMode() != GameMode.SPECTATOR || !player.hasPermission(PERMISSION)) return;
        keyToggle.accept(player);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void broken(BlockBreakEvent event) {
        if (tracks.isEmpty()) return;
        Pos pos = Pos.of(event.getBlock());
        for (Track track : tracks.values()) {
            if (track.world == event.getBlock().getWorld()) remove(track, pos);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void gameMode(PlayerGameModeChangeEvent event) {
        Player player = event.getPlayer();
        if (!tracks.containsKey(player.getUniqueId())) return;
        // The new mode applies after the event; look again on the player's next tick.
        BukkitServerThread.runFor(plugin, plugin.getScheduler(), player, () -> {
            if (player.isOnline() && player.getGameMode() != GameMode.SPECTATOR) disable(player);
        }, () -> {}, 0L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) {
        Track track = tracks.remove(event.getPlayer().getUniqueId());
        if (track != null) clear(track);
    }

    @Override
    public void close() {
        closed = true;
        for (Track track : tracks.values()) clear(track);
        tracks.clear();
    }

    private void disable(Player player) {
        Track track = tracks.remove(player.getUniqueId());
        if (track == null) return;
        onPlayer(player, () -> clear(track));
    }

    private void refresh(Player player) {
        Track track = tracks.get(player.getUniqueId());
        if (track == null || closed || !player.isOnline()) return;
        if (player.getGameMode() != GameMode.SPECTATOR) {
            tracks.remove(player.getUniqueId());
            clear(track);
            return;
        }
        XraySettings current = settings.get();
        World world = player.getWorld();
        Location at = player.getLocation();
        int cx = at.getBlockX();
        int cy = at.getBlockY();
        int cz = at.getBlockZ();
        if (!current.tracks(world.getName())) {
            clear(track);
            track.world = world;
            track.x = cx;
            track.y = cy;
            track.z = cz;
            track.lastScan = System.currentTimeMillis();
            return;
        }
        long now = System.currentTimeMillis();
        boolean moved = track.world != world
                || Math.max(Math.max(Math.abs(cx - track.x), Math.abs(cy - track.y)), Math.abs(cz - track.z)) > RESCAN_BLOCKS;
        if (!moved && now - track.lastScan < RESCAN_MILLIS) return;

        if (track.world != null && track.world != world) clear(track);
        Map<Pos, Material> found = scan(world, cx, cy, cz, current);
        for (Map.Entry<Pos, Shown> entry : track.shown.entrySet()) {
            if (found.get(entry.getKey()) != entry.getValue().material()) remove(track, entry.getKey(), entry.getValue());
        }
        for (Map.Entry<Pos, Material> entry : found.entrySet()) {
            if (!track.shown.containsKey(entry.getKey())) spawn(player, track, world, entry.getKey(), entry.getValue());
        }
        track.world = world;
        track.x = cx;
        track.y = cy;
        track.z = cz;
        track.lastScan = now;
    }

    private Map<Pos, Material> scan(World world, int cx, int cy, int cz, XraySettings current) {
        Set<Material> materials = new HashSet<>();
        for (var entry : current.byMaterial().entrySet()) {
            if (entry.getValue().enabled()) materials.add(entry.getKey());
        }
        Map<Pos, Material> found = new LinkedHashMap<>();
        if (materials.isEmpty()) return found;
        int radius = current.glowRadius();
        int minY = Math.max(world.getMinHeight(), cy - radius);
        int maxY = Math.min(world.getMaxHeight() - 1, cy + radius);
        int fromChunkX = (cx - radius) >> 4;
        int toChunkX = (cx + radius) >> 4;
        int fromChunkZ = (cz - radius) >> 4;
        int toChunkZ = (cz + radius) >> 4;
        var chunks = new java.util.ArrayList<int[]>();
        for (int chunkX = fromChunkX; chunkX <= toChunkX; chunkX++) {
            for (int chunkZ = fromChunkZ; chunkZ <= toChunkZ; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) continue;
                // Never read or spawn outside the region this thread owns (Folia); Paper owns every chunk.
                if (BukkitServerThread.isFolia()
                        && !BukkitServerThread.region(plugin, world, chunkX, chunkZ).isServerThread()) continue;
                chunks.add(new int[]{Math.max(cx - radius, chunkX << 4), Math.min(cx + radius, (chunkX << 4) + 15),
                        Math.max(cz - radius, chunkZ << 4), Math.min(cz + radius, (chunkZ << 4) + 15)});
            }
        }
        // Y outermost so each pass walks one chunk section at a time.
        scan:
        for (int y = minY; y <= maxY; y++) {
            for (int[] range : chunks) {
                for (int x = range[0]; x <= range[1]; x++) {
                    for (int z = range[2]; z <= range[3]; z++) {
                        Material type = world.getBlockAt(x, y, z).getType();
                        if (materials.contains(type)) {
                            found.put(new Pos(x, y, z), type);
                            if (found.size() >= current.glowMaxBlocks()) break scan;
                        }
                    }
                }
            }
        }
        return found;
    }

    private void spawn(Player player, Track track, World world, Pos pos, Material material) {
        BlockDisplay display;
        try {
            display = world.spawn(new Location(world, pos.x(), pos.y(), pos.z()), BlockDisplay.class);
        } catch (RuntimeException failure) {
            return;
        }
        display.setPersistent(false);
        display.setGravity(false);
        display.addScoreboardTag(TAG);
        display.addScoreboardTag(TAG + "_" + player.getUniqueId());
        display.setVisibleByDefault(false);
        try {
            player.showEntity(PluginStart.bukkitPlugin(plugin), display);
        } catch (RuntimeException ignored) {
            // The display still follows per-player visibility defaults on the next chunk send.
        }
        display.setBlock(material.createBlockData());
        display.setGlowing(true);
        display.setGlowColorOverride(colorFor(material));
        display.setBrightness(new Display.Brightness(15, 15));
        display.setShadowStrength(0.0f);
        display.setShadowRadius(0.0f);
        display.setViewRange(96.0f);
        display.setInterpolationDuration(0);
        display.setInterpolationDelay(0);
        float offset = -(SCALE - 1.0f) / 2.0f;
        display.setTransformation(new Transformation(new Vector3f(offset, offset, offset), new Quaternionf(),
                new Vector3f(SCALE, SCALE, SCALE), new Quaternionf()));
        track.shown.put(pos, new Shown(display, material));
    }

    private void remove(Track track, Pos pos) {
        Shown shown = track.shown.remove(pos);
        if (shown != null) removeDisplay(shown.display());
    }

    private void remove(Track track, Pos pos, Shown shown) {
        if (track.shown.remove(pos, shown)) removeDisplay(shown.display());
    }

    private void clear(Track track) {
        var shown = track.shown.values().stream().map(Shown::display).toList();
        track.shown.clear();
        shown.forEach(this::removeDisplay);
    }

    private void removeDisplay(BlockDisplay display) {
        try {
            if (display.isValid()) display.remove();
        } catch (RuntimeException ignored) {
            // The entity may already be gone with its chunk.
        }
    }

    private void onPlayer(Player player, Runnable action) {
        if (!BukkitServerThread.isFolia() || plugin.getScheduler() == null) {
            action.run();
            return;
        }
        var owner = BukkitServerThread.entity(plugin, player);
        if (owner.isServerThread()) {
            if (player.isOnline()) action.run();
            return;
        }
        plugin.getScheduler().runOn(owner, () -> {
            if (!closed && player.isOnline()) action.run();
        }, () -> {}, 0L);
    }

    static Color colorFor(Material material) {
        String name = material.name();
        if (name.contains("DIAMOND")) return Color.AQUA;
        if (name.contains("EMERALD")) return Color.GREEN;
        if (name.contains("LAPIS")) return Color.BLUE;
        if (name.contains("ANCIENT_DEBRIS")) return Color.fromRGB(0xFF6400);
        if (name.contains("REDSTONE")) return Color.RED;
        if (name.contains("COPPER")) return Color.ORANGE;
        if (name.contains("GOLD")) return Color.YELLOW;
        if (name.contains("COAL")) return Color.GRAY;
        if (name.contains("IRON") || name.contains("QUARTZ")) return Color.WHITE;
        return Color.YELLOW;
    }
}
