package codes.castled.allium.legacy;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

final class LegacyTeleportSafety {
    private static final Set<String> HAZARDS = new HashSet<>(Arrays.asList("LAVA", "STATIONARY_LAVA",
            "FIRE", "SOUL_FIRE", "CACTUS", "MAGMA", "MAGMA_BLOCK", "POWDER_SNOW",
            "SWEET_BERRY_BUSH", "CAMPFIRE", "SOUL_CAMPFIRE", "WATER", "STATIONARY_WATER"));

    private LegacyTeleportSafety() {}

    static boolean moveRequest(Player from, Player target, boolean here, LegacyMessageManager messages) {
        Player mover = here ? target : from;
        Player anchor = here ? from : target;
        Location landing = requestLanding(anchor.getLocation());
        if (landing == null || !mover.teleport(landing)) {
            String key = landing == null ? "teleport.unsafe" : "teleport.request-cancelled";
            String fallback = landing == null ? "{prefix} &cNo safe destination was found."
                    : "{prefix} &cTeleport request cancelled.";
            messages.send(from, key, fallback);
            messages.send(target, key, fallback);
            return false;
        }
        mover.setFallDistance(0);
        mover.setVelocity(new Vector());
        return true;
    }

    /** Search the anchor's column, stopping at the first obstruction even when it is unsafe.
     * A heightmap would put underground players on their roof. */
    static Location requestLanding(Location anchor) {
        World world = anchor.getWorld();
        if (world == null || !Double.isFinite(anchor.getY())) return null;
        Location point = anchor.clone();
        int top = world.getMaxHeight() - 1;
        point.setY(Math.min(anchor.getY(), top));
        if (!inBounds(point)) return null;
        int x = point.getBlockX(), z = point.getBlockZ(), bottom = minimumHeight(world);
        for (int y = point.getBlockY(); y >= bottom; y--) {
            Material ground = world.getBlockAt(x, y, z).getType();
            if (clear(ground)) continue;
            if (!supports(ground) || y + 2 > top) return null;
            // A grounded anchor may stand partway up a slab or a path block.
            boolean partial = y == point.getBlockY() && point.getY() > y && lowSurface(ground.name());
            if (y == point.getBlockY() && !partial) return null;
            for (int base = y; ground.hasGravity(); ) {
                if (--base < bottom) return null;
                ground = world.getBlockAt(x, base, z).getType();
                if (!supports(ground)) return null;
            }
            point.setY(y + 1);
            if (fits(point)) {
                if (partial) point.setY(anchor.getY());
                return point;
            }
            // An anchor near an edge can overlap a cliff or wall at ground level.
            point.setX(x + 0.5);
            point.setZ(z + 0.5);
            return fits(point) ? point : null;
        }
        return null;
    }

    private static boolean fits(Location point) {
        World world = point.getWorld();
        if (!world.getWorldBorder().isInside(point)) return false;
        int feet = point.getBlockY();
        for (int x = (int) Math.floor(point.getX() - .3); x <= Math.floor(point.getX() + .3); x++) {
            for (int z = (int) Math.floor(point.getZ() - .3); z <= Math.floor(point.getZ() + .3); z++) {
                if (!clear(world.getBlockAt(x, feet, z).getType())
                        || !clear(world.getBlockAt(x, feet + 1, z).getType())
                        || !supports(world.getBlockAt(x, feet - 1, z).getType())) return false;
            }
        }
        return true;
    }

    private static boolean clear(Material type) {
        String name = type.name();
        return !type.isSolid() && !HAZARDS.contains(name) && !name.contains("PORTAL")
                && !name.equals("END_GATEWAY") && !name.equals("POINTED_DRIPSTONE");
    }

    // isSolid alone includes open doors, gates and signs on legacy servers.
    private static boolean supports(Material type) {
        String name = type.name();
        return type.isSolid() && !HAZARDS.contains(name) && (type.isOccluding() || name.endsWith("GLASS")
                || name.endsWith("ICE") || name.endsWith("LEAVES") || name.equals("LEAVES_2")
                || lowSurface(name));
    }

    private static boolean lowSurface(String name) {
        return name.endsWith("_SLAB") || name.endsWith("_STAIRS") || name.endsWith("STEP")
                || name.equals("GRASS_PATH") || name.equals("DIRT_PATH") || name.equals("FARMLAND")
                || name.equals("SOIL");
    }

    static boolean inBounds(Location point) {
        World world = point.getWorld();
        return Math.abs(point.getX()) < 30_000_000 && Math.abs(point.getZ()) < 30_000_000
                && point.getY() >= minimumHeight(world) && point.getY() < world.getMaxHeight()
                && Float.isFinite(point.getYaw()) && Float.isFinite(point.getPitch());
    }

    static boolean safe(Location point) {
        Material feet = point.getBlock().getType();
        Material head = point.clone().add(0, 1, 0).getBlock().getType();
        Material floor = point.clone().subtract(0, 1, 0).getBlock().getType();
        return !feet.isSolid() && !head.isSolid() && floor.isSolid()
                && !HAZARDS.contains(feet.name()) && !HAZARDS.contains(head.name()) && !HAZARDS.contains(floor.name());
    }

    private static int minimumHeight(World world) {
        try {
            Method minimum = World.class.getMethod("getMinHeight");
            return (Integer) minimum.invoke(world);
        } catch (ReflectiveOperationException | LinkageError unsupported) {
            return 0;
        }
    }
}
