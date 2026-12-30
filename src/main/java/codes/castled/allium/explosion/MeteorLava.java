package codes.castled.allium.explosion;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.scheduler.BukkitServerThread;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/** A liquid has no BlockDisplay model. Show the lava texture only to the clients watching
 * the pool, on cells already reserved for repair. Never apply the lava snapshots to the world. */
final class MeteorLava implements AutoCloseable {
    private final PluginStart plugin;
    private final Location center;
    private final List<BlockState> air = new ArrayList<>();
    private final List<BlockState> lava = new ArrayList<>();
    private final List<Player> viewers = new ArrayList<>();

    MeteorLava(PluginStart plugin, Location center, int radius, List<Block> crater) {
        this.plugin = plugin;
        this.center = center;
        int inside = radius - 1;
        // Snapshot both views at impact, while the region still owns the entire crater.
        for (Block block : crater) {
            if (block.getY() != center.getBlockY()) continue;
            int dx = block.getX() - center.getBlockX(), dz = block.getZ() - center.getBlockZ();
            if (dx * dx + dz * dz > inside * inside) continue;
            BlockState snapshot = block.getState();
            if (!snapshot.getType().isAir()) continue;
            air.add(block.getState());
            snapshot.setType(Material.LAVA);
            lava.add(snapshot);
        }
    }

    void show() {
        if (lava.isEmpty()) return;
        for (Player viewer : center.getWorld().getPlayers()) {
            if (BukkitServerThread.isFolia() && !BukkitServerThread.entity(plugin, viewer).isServerThread()) continue;
            if (viewer.getLocation().distanceSquared(center) > 64 * 64) continue;
            viewers.add(viewer);
            viewer.sendBlockChanges(lava);
        }
    }

    @Override
    public void close() {
        if (viewers.isEmpty()) return;
        for (Player viewer : viewers) {
            UtilitySupport.onOwner(plugin, viewer, () -> {
                if (viewer.isOnline() && viewer.getWorld() == center.getWorld()) viewer.sendBlockChanges(air);
            });
        }
        viewers.clear();
    }
}
