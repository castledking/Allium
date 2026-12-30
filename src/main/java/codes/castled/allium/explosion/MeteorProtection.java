package codes.castled.allium.explosion;

import codes.castled.allium.PluginStart;
import codes.castled.allium.protection.ProtectionService;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/** Meteors require wilderness, including for operators, region owners and trusted builders. */
public final class MeteorProtection {
    private static final Predicate<Location> DENY = at -> false;
    private static final Set<String> TERRAIN_FLAGS = Set.of(
            "passthrough", "build", "block-break", "block-place", "other-explosion");

    private final PluginStart plugin;
    private final AtomicBoolean warned = new AtomicBoolean();

    public MeteorProtection(PluginStart plugin) {
        this.plugin = plugin;
    }

    public boolean allows(Location at) {
        return at != null && query(at.getWorld()).test(at);
    }

    /**
     * Bind the optional APIs once per synchronous pass through a crater. Get a fresh query at
     * impact, since regions, claims and even the installed plugins can change during the descent.
     */
    public Predicate<Location> query(World world) {
        if (world == null) return DENY;
        try {
            PluginManager plugins = plugin.getServer().getPluginManager();
            ProtectionService claims = plugin.getProtectionService();
            Plugin gp = plugins.getPlugin("GriefPrevention");
            Plugin gp3d = plugins.getPlugin("GriefPrevention3D");
            if (gp != null || gp3d != null) {
                // GP3D also provides "GriefPrevention". The shared hook can only inspect one datastore.
                if (gp != null && gp3d != null && gp != gp3d) {
                    return unavailable("two different GriefPrevention plugins are installed");
                }
                if ((gp != null && !gp.isEnabled()) || (gp3d != null && !gp3d.isEnabled())
                        || claims == null || !claims.hookNames().contains("GriefPrevention")) {
                    return unavailable("GriefPrevention claim checks are unavailable");
                }
            }

            Plugin guard = plugins.getPlugin("WorldGuard");
            if (guard != null && !guard.isEnabled()) return unavailable("WorldGuard is disabled");
            RegionCheck regions = guard == null ? at -> true : worldGuard(world, guard.getClass().getClassLoader());
            return at -> {
                try {
                    return at != null && at.getWorld() == world && (claims == null || !claims.claimed(at))
                            && regions.allows(at);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    unavailable(failure.toString());
                    return false;
                }
            };
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            return unavailable(failure.toString());
        }
    }

    private Predicate<Location> unavailable(String reason) {
        if (warned.compareAndSet(false, true)) {
            plugin.logger().warning("Denying meteor strikes where protection cannot be verified: " + reason);
        }
        return DENY;
    }

    @FunctionalInterface
    interface RegionCheck {
        boolean allows(Location at) throws ReflectiveOperationException;
    }

    private static RegionCheck worldGuard(World world, ClassLoader loader) throws ReflectiveOperationException {
        return worldGuard(world, Class.forName("com.sk89q.worldguard.WorldGuard", false, loader),
                Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter", false, loader),
                Class.forName("com.sk89q.worldedit.math.BlockVector3", false, loader));
    }

    /** Query the live spatial index. WorldGuard's cached query may still describe the area before a new claim. */
    static RegionCheck worldGuard(World world, Class<?> guard, Class<?> adapter, Class<?> vector)
            throws ReflectiveOperationException {
        Object instance = guard.getMethod("getInstance").invoke(null);
        Method platform = guard.getMethod("getPlatform");
        Method container = platform.getReturnType().getMethod("getRegionContainer");
        Method adapt = adapter.getMethod("adapt", World.class);
        Method get = container.getReturnType().getMethod("get", adapt.getReturnType());
        Object manager = get.invoke(container.invoke(platform.invoke(instance)), adapt.invoke(null, world));
        if (manager == null) throw new IllegalStateException("WorldGuard regions unavailable for " + world.getName());

        Method region = get.getReturnType().getMethod("getRegion", String.class);
        Object global = region.invoke(manager, "__global__");
        if (global != null && protectsWilderness(region.getReturnType(), global)) return at -> false;
        Method position = vector.getMethod("at", int.class, int.class, int.class);
        Method ids = get.getReturnType().getMethod("getApplicableRegionsIDs", vector);
        return at -> {
            Object point = position.invoke(null, at.getBlockX(), at.getBlockY(), at.getBlockZ());
            return ((List<?>) ids.invoke(manager, point)).isEmpty();
        };
    }

    // WorldGuard stores world defaults separately from spatial regions. An unrelated flag such as
    // fall-damage can create __global__. Read only explicit restrictions, once per crater pass.
    private static boolean protectsWilderness(Class<?> region, Object global) throws ReflectiveOperationException {
        Map<?, ?> flags = (Map<?, ?>) region.getMethod("getFlags").invoke(global);
        boolean passthrough = false;
        for (var entry : flags.entrySet()) {
            Object flag = entry.getKey();
            String name = (String) flag.getClass().getMethod("getName").invoke(flag);
            if (!TERRAIN_FLAGS.contains(name)) continue;
            if (!"ALLOW".equals(((Enum<?>) entry.getValue()).name())) return true;
            if ("passthrough".equals(name)) passthrough = true;
        }
        // By default a global region with members or owners protects the world from non-members.
        return !passthrough && (boolean) region.getMethod("hasMembersOrOwners").invoke(global);
    }
}
