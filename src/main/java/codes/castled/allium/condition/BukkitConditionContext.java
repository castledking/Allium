package codes.castled.allium.condition;

import codes.castled.allium.PluginStart;
import codes.castled.allium.module.PlayerInfoModule;
import codes.castled.allium.naming.PlayerNameVisibility;
import codes.castled.allium.placeholder.AlliumPlaceholders;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A {@link Condition}'s facts on Paper and Spigot: permissions, world, game mode, Allium's AFK and
 * vanish, WorldGuard regions, and placeholders ({@code %allium_...%} always, the rest through
 * PlaceholderAPI when it is installed). Use it on the subject's owning thread.
 */
public final class BukkitConditionContext implements ConditionContext {

    private static final Pattern ALLIUM = Pattern.compile("%allium_([A-Za-z0-9_]+)%");

    private final PluginStart plugin;
    private final Player subject;
    private final @Nullable Player viewer;
    private final Map<String, BiPredicate<Player, String>> custom;

    public BukkitConditionContext(PluginStart plugin, Player subject, @Nullable Player viewer,
                                  Map<String, BiPredicate<Player, String>> custom) {
        this.plugin = plugin;
        this.subject = subject;
        this.viewer = viewer;
        this.custom = custom;
    }

    public static boolean test(Condition condition, PluginStart plugin, Player subject, @Nullable Player viewer) {
        return condition == Condition.ALWAYS || condition.test(new BukkitConditionContext(plugin, subject, viewer, Map.of()));
    }

    private Player player(Side side) {
        return side == Side.VIEWER && viewer != null ? viewer : subject;
    }

    @Override
    public boolean permission(Side side, String node) {
        return player(side).hasPermission(node);
    }

    @Override
    public String world(Side side) {
        var world = player(side).getWorld();
        return world == null ? null : world.getName();
    }

    @Override
    public String gameMode(Side side) {
        var mode = player(side).getGameMode();
        return mode == null ? null : mode.name().toLowerCase(Locale.ROOT);
    }

    @Override
    public boolean afk(Side side) {
        return plugin.getModuleManager() != null
                && plugin.getModuleManager().getModule("info") instanceof PlayerInfoModule info
                && info.isEnabled() && info.info() != null && info.info().isAfk(player(side));
    }

    @Override
    public boolean vanished(Side side) {
        return PlayerNameVisibility.isVanished(player(side));
    }

    @Override
    public boolean inRegion(Side side, String region) {
        Player player = player(side);
        return WorldGuardRegions.contains(plugin.getServer().getPluginManager().getPlugin("WorldGuard"), player.getLocation(), region);
    }

    @Override
    public String placeholders(Side side, String text) {
        Player player = player(side);
        String result = alliumPlaceholders(player, text);
        if (result.indexOf('%') < 0 || plugin.getServer().getPluginManager() == null
                || !plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            return result;
        }
        try {
            if (result.toLowerCase(Locale.ROOT).contains("%rel_")) {
                result = Papi.relational(viewer != null ? viewer : subject, subject, result);
            }
            return Papi.apply(player, result);
        } catch (LinkageError | RuntimeException unavailable) {
            return result;
        }
    }

    private String alliumPlaceholders(Player player, String text) {
        AlliumPlaceholders placeholders = plugin.getPlaceholders();
        if (placeholders == null || !text.contains("%allium_")) return text;
        Matcher matcher = ALLIUM.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String value = placeholders.request(player, matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? matcher.group() : value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    @Override
    public Boolean custom(Side side, String name, String argument) {
        BiPredicate<Player, String> check = custom.get(name);
        return check == null ? null : check.test(player(side), argument);
    }

    private static final class Papi {
        static String apply(Player player, String text) {
            return me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(player, text);
        }

        static String relational(Player one, Player two, String text) {
            return me.clip.placeholderapi.PlaceholderAPI.setRelationalPlaceholders(one, two, text);
        }
    }

    /**
     * WorldGuard's regions at a location, through reflection so Allium needs neither WorldGuard nor
     * WorldEdit to load. The calls go through WorldGuard's public API types.
     */
    static final class WorldGuardRegions {
        private static volatile Handles handles;

        private record Handles(ClassLoader loader, Method instance, Method platform, Method container, Method query,
                               Method applicable, Method adapt, Method id) {}

        static boolean contains(@Nullable Plugin worldGuard, Location location, String region) {
            if (worldGuard == null || !worldGuard.isEnabled() || location == null) return false;
            try {
                Handles found = handles(worldGuard.getClass().getClassLoader());
                Object guard = found.instance().invoke(null);
                Object container = found.container().invoke(found.platform().invoke(guard));
                Object query = found.query().invoke(container);
                Object regions = found.applicable().invoke(query, found.adapt().invoke(null, location));
                for (Object each : (Iterable<?>) regions) {
                    if (region.equalsIgnoreCase((String) found.id().invoke(each))) return true;
                }
                return false;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                return false;
            }
        }

        private static Handles handles(ClassLoader loader) throws ReflectiveOperationException {
            Handles current = handles;
            if (current != null && current.loader() == loader) return current;
            Class<?> guard = Class.forName("com.sk89q.worldguard.WorldGuard", false, loader);
            Class<?> adapter = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter", false, loader);
            Class<?> regionType = Class.forName("com.sk89q.worldguard.protection.regions.ProtectedRegion", false, loader);
            Method instance = guard.getMethod("getInstance");
            Method platform = guard.getMethod("getPlatform");
            Method container = platform.getReturnType().getMethod("getRegionContainer");
            Method query = container.getReturnType().getMethod("createQuery");
            Method adapt = adapter.getMethod("adapt", Location.class);
            Method applicable = query.getReturnType().getMethod("getApplicableRegions", adapt.getReturnType());
            Method id = regionType.getMethod("getId");
            current = new Handles(loader, instance, platform, container, query, applicable, adapt, id);
            handles = current;
            return current;
        }
    }
}
