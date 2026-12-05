package codes.castled.allium.xray;

import codes.castled.allium.scheduler.BukkitServerThread;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.Map;

/** Chunk-local placed and found marks. One event loads and saves each touched container at most once. */
final class OreMarks {
    private static final NamespacedKey KEY = new NamespacedKey("allium", "xray_ore_marks");
    static final int PLACED = 1;
    static final int FOUND = 2;

    record Pos(int x, int y, int z) {
        static Pos of(Block block) {
            return new Pos(block.getX(), block.getY(), block.getZ());
        }

        Pos add(int dx, int dy, int dz) {
            return new Pos(x + dx, y + dy, z + dz);
        }

        private int local() {
            return (y << 8) | ((z & 15) << 4) | (x & 15);
        }
    }

    private final Plugin plugin;
    private final World world;
    private final Map<Long, ChunkMarks> chunks = new HashMap<>();

    OreMarks(Plugin plugin, World world) {
        this.plugin = plugin;
        this.world = world;
    }

    Block block(Pos pos) {
        if (pos.y() < world.getMinHeight() || pos.y() >= world.getMaxHeight() || chunk(pos) == null) return null;
        return world.getBlockAt(pos.x(), pos.y(), pos.z());
    }

    int get(Pos pos) {
        ChunkMarks chunk = chunk(pos);
        return chunk == null ? 0 : chunk.flags.getOrDefault(pos.local(), 0);
    }

    void set(Pos pos, int flags) {
        ChunkMarks chunk = chunk(pos);
        if (chunk == null || chunk.flags.getOrDefault(pos.local(), 0) == flags) return;
        if (flags == 0) chunk.flags.remove(pos.local());
        else chunk.flags.put(pos.local(), flags);
        chunk.dirty = true;
    }

    void save() {
        for (ChunkMarks chunk : chunks.values()) {
            if (chunk == null || !chunk.dirty) continue;
            if (chunk.flags.isEmpty()) chunk.data.remove(KEY);
            else chunk.data.set(KEY, PersistentDataType.INTEGER_ARRAY, chunk.flags.entrySet().stream()
                    .mapToInt(entry -> (entry.getKey() << 2) | entry.getValue()).toArray());
        }
    }

    private ChunkMarks chunk(Pos pos) {
        int x = pos.x() >> 4;
        int z = pos.z() >> 4;
        long key = ((long) x << 32) | (z & 0xffffffffL);
        if (!chunks.containsKey(key)) chunks.put(key, read(x, z));
        return chunks.get(key);
    }

    private ChunkMarks read(int x, int z) {
        // Never load a chunk to count a vein or read outside the caller's Folia region.
        if (BukkitServerThread.isFolia() && !BukkitServerThread.region(plugin, world, x, z).isServerThread()) return null;
        if (!world.isChunkLoaded(x, z)) return null;
        return new ChunkMarks(world.getChunkAt(x, z).getPersistentDataContainer());
    }

    private static final class ChunkMarks {
        private final PersistentDataContainer data;
        private final Map<Integer, Integer> flags = new HashMap<>();
        private boolean dirty;

        private ChunkMarks(PersistentDataContainer data) {
            this.data = data;
            int[] packed = data.get(KEY, PersistentDataType.INTEGER_ARRAY);
            if (packed == null) return;
            for (int entry : packed) flags.put(entry >> 2, entry & 3);
        }
    }
}
