package codes.castled.allium.explosion;

import codes.castled.allium.PluginStart;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BukkitServerThread;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** A complete, read-only plan. No vanilla explosion, physics or search for extra blocks runs after approval. */
record MeteorCrater(List<Block> blocks, Messages refusal) {
    private static final MeteorCrater PROTECTED = new MeteorCrater(List.of(), Messages.METEOR_PROTECTED);
    private static final MeteorCrater UNAVAILABLE = new MeteorCrater(List.of(), Messages.METEOR_UNAVAILABLE);
    private static final List<BlockFace> EXPOSED = List.of(BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH,
            BlockFace.WEST, BlockFace.EAST);

    static MeteorCrater plan(PluginStart plugin, RegenerationService regen, MeteorProtection protection,
                             Location center, int radius) {
        World world = center.getWorld();
        ExplosionSettings settings = regen.settings();
        if (!settings.worldEnabled(world.getName()) || !loaded(plugin, center, radius + 1)) return UNAVAILABLE;
        Predicate<Location> allowed = protection.query(world);
        int x = center.getBlockX(), y = center.getBlockY(), z = center.getBlockZ();
        int bottom = world.getMinHeight(), top = world.getMaxHeight();
        List<Block> blocks = new ArrayList<>();
        // Check a one-block shell too: no support can be pulled from the edge of protected land.
        int guard = radius + 1;
        for (int dx = -guard; dx <= guard; dx++) {
            for (int dz = -guard; dz <= guard; dz++) {
                int horizontal = dx * dx + dz * dz;
                if (horizontal > guard * guard) continue;
                int height = (int) Math.sqrt(guard * guard - horizontal);
                for (int dy = -height; dy <= height; dy++) {
                    if (y + dy < bottom || y + dy >= top) continue;
                    Location at = new Location(world, x + dx, y + dy, z + dz);
                    if (!allowed.test(at)) return PROTECTED;
                    if (horizontal + dy * dy > radius * radius) continue;
                    Block block = at.getBlock();
                    if (regen.waiting(block)) return UNAVAILABLE;
                    Material material = block.getType();
                    if (material.isAir() || block.isLiquid() || material.getHardness() < 0
                            || settings.ignored().contains(material)) continue;
                    // Leave containers, signs, spawners and their supports entirely alone.
                    if (block.getState() instanceof TileState) return UNAVAILABLE;
                    blocks.add(block);
                    if (blocks.size() > settings.maxBlocks()) return UNAVAILABLE;
                }
            }
        }
        if (blocks.isEmpty()) return UNAVAILABLE;

        // Include plants and gravity stacks carried on the upper surface, even above the sphere.
        // Look up each extra cell and its support margin before committing any change.
        for (Block block : List.copyOf(blocks)) {
            if (block.getY() < y || block.getY() + 1 >= top) continue;
            int dx = block.getX() - x, dz = block.getZ() - z, dy = block.getY() - y + 1;
            if (dx * dx + dz * dz + dy * dy <= radius * radius) continue;
            Block above = block.getRelative(BlockFace.UP);
            while (above.getY() < top && !above.getType().isAir() && !above.isLiquid()) {
                Material material = above.getType();
                if (material.isSolid() && !material.hasGravity() && !upperHalf(above)) break;
                for (BlockFace face : EXPOSED) {
                    if (face == BlockFace.UP && above.getY() + 1 >= top) continue;
                    if (!allowed.test(above.getRelative(face).getLocation())) return PROTECTED;
                }
                if (regen.waiting(above) || settings.ignored().contains(material) || material.getHardness() < 0
                        || above.getState() instanceof TileState || blocks.size() >= settings.maxBlocks()) return UNAVAILABLE;
                blocks.add(above);
                if (above.getY() + 1 >= top) break;
                above = above.getRelative(BlockFace.UP);
            }
        }
        return new MeteorCrater(blocks, null);
    }

    private static boolean upperHalf(Block block) {
        return block.getBlockData() instanceof Bisected half && !(half instanceof Stairs) && !(half instanceof TrapDoor)
                && half.getHalf() == Bisected.Half.TOP;
    }

    /** Never load new chunks for the effect or read a chunk belonging to a different Folia region. */
    static boolean loaded(PluginStart plugin, Location center, int radius) {
        World world = center.getWorld();
        for (int cx = (center.getBlockX() - radius) >> 4; cx <= (center.getBlockX() + radius) >> 4; cx++) {
            for (int cz = (center.getBlockZ() - radius) >> 4; cz <= (center.getBlockZ() + radius) >> 4; cz++) {
                if (BukkitServerThread.isFolia() && !BukkitServerThread.region(plugin, world, cx, cz).isServerThread()) return false;
                if (!world.isChunkLoaded(cx, cz)) return false;
            }
        }
        return true;
    }
}
