package codes.castled.allium.legacy;

import codes.castled.allium.portable.ConfigLayout;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/** The RTP portal commands and walk-in trigger for Bukkit 1.12.2–1.19.4. */
final class LegacyRtpPortals implements Listener {
    static final String MANAGE = "allium.rtp.portal";
    static final String USE = "allium.rtp.portal.use";
    private static final List<String> ACTIONS = Arrays.asList("pos1", "pos2", "create", "remove", "list");
    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_.-]{1,64}");

    private final JavaPlugin plugin;
    private final LegacyBukkitRuntime runtime;
    private final Function<World, Location> savedCenter;
    private final Random random = new Random();
    private final Map<UUID, Location[]> selections = new HashMap<>();
    private final Map<UUID, Long> lastUse = new HashMap<>();
    private final Map<UUID, Player> pending = new HashMap<>();
    private Map<String, Portal> portals = Collections.emptyMap();
    private YamlConfiguration settings = new YamlConfiguration();

    LegacyRtpPortals(JavaPlugin plugin, LegacyBukkitRuntime runtime, Function<World, Location> savedCenter) {
        this.plugin = plugin;
        this.runtime = runtime;
        this.savedCenter = savedCenter;
    }

    void enable() {
        reload();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    void reload() {
        try {
            load(readFile(configFile()));
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException invalid) {
            plugin.getLogger().warning("Could not load RTP portals from rtp.yml: " + invalid.getMessage());
        }
    }

    void disable() {
        HandlerList.unregisterAll(this);
        selections.clear();
        lastUse.clear();
        pending.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (portals.isEmpty() || event instanceof PlayerTeleportEvent || event.getTo() == null) return;
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from.getWorld() == to.getWorld() && from.getBlockX() == to.getBlockX()
                && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) return;
        Player player = event.getPlayer();
        if (!player.hasPermission(USE) || !runtime.canUseRtpPortal(player)) return;
        for (Portal portal : portals.values()) {
            if (portal.contains(to)) {
                if (!portal.contains(from)) queue(player, portal);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        selections.remove(id);
        lastUse.remove(id);
        pending.remove(id);
    }

    private void queue(Player player, Portal portal) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        long until = lastUse.getOrDefault(id, 0L) + settings.getLong("portal-cooldown", 5L) * 1000L;
        if (until > now) {
            tell(player, ChatColor.RED, "Wait " + ((until - now + 999) / 1000) + "s before using an RTP portal again.");
            return;
        }
        if (pending.putIfAbsent(id, player) != null) return;
        // Bukkit applies the move after firing PlayerMoveEvent. Teleport on the next tick.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!stillEntering(player, portal)) return;
            lastUse.put(id, System.currentTimeMillis());
            Destination target = resolve(settings, portal);
            if (target == null) {
                pending.remove(id, player);
                tell(player, ChatColor.RED, "RTP portal destination '" + destination(settings, portal) + "' is unavailable.");
                return;
            }
            search(player, portal, target, target.attempts);
        });
    }

    private boolean stillEntering(Player player, Portal portal) {
        UUID id = player.getUniqueId();
        if (pending.get(id) == player && player.isOnline() && player.hasPermission(USE)
                && runtime.canUseRtpPortal(player) && portals.get(portal.name) == portal
                && portal.contains(player.getLocation())) return true;
        pending.remove(id, player);
        return false;
    }

    void command(CommandSender sender, String[] args) {
        if (!sender.hasPermission(MANAGE)) {
            tell(sender, ChatColor.RED, "You do not have permission to manage RTP portals.");
            return;
        }
        String action = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "pos1":
            case "pos2":
                if (args.length != 2) LegacyUsageCards.invalid(sender, "/rtp portal " + action);
                else if (sender instanceof Player) mark((Player) sender, action.equals("pos1") ? 0 : 1);
                else tell(sender, ChatColor.RED, "Only players can mark portal corners.");
                return;
            case "create":
                if (args.length < 3 || args.length > 4) LegacyUsageCards.invalid(sender, "/rtp portal create <name> [location]");
                else if (sender instanceof Player) create((Player) sender, args[2], args.length == 4 ? args[3] : null);
                else tell(sender, ChatColor.RED, "Only players can create RTP portals.");
                return;
            case "delete":
            case "remove":
                if (args.length != 3) LegacyUsageCards.invalid(sender, "/rtp portal remove <name>");
                else edit(sender, args[2], null);
                return;
            case "list":
                if (args.length != 2) LegacyUsageCards.invalid(sender, "/rtp portal list");
                else list(sender);
                return;
            default:
                LegacyUsageCards.invalid(sender, "/rtp portal");
        }
    }

    List<String> complete(CommandSender sender, String[] args, String prefix) {
        if (!sender.hasPermission(MANAGE)) return Collections.emptyList();
        if (args.length == 2) return matching(ACTIONS, prefix);
        if (args.length == 3 && ("remove".equalsIgnoreCase(args[1]) || "delete".equalsIgnoreCase(args[1]))) {
            return matching(portals.keySet(), prefix);
        }
        if (args.length == 4 && "create".equalsIgnoreCase(args[1])) {
            TreeSet<String> targets = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            ConfigurationSection named = settings.getConfigurationSection("locations");
            if (named != null) targets.addAll(named.getKeys(false));
            for (World world : plugin.getServer().getWorlds()) targets.add(world.getName());
            return matching(targets, prefix);
        }
        return Collections.emptyList();
    }

    private static List<String> matching(Iterable<String> values, String prefix) {
        List<String> matches = new ArrayList<>();
        for (String value : values) {
            if (value.toLowerCase(Locale.ROOT).startsWith(prefix) && matches.size() < 64) matches.add(value);
        }
        return matches;
    }

    private void mark(Player player, int corner) {
        Block target = player.getTargetBlock((Set<Material>) null, 10);
        Location point = target == null || Destination.air(target.getType()) ? player.getLocation() : target.getLocation();
        Location[] pair = selections.computeIfAbsent(player.getUniqueId(), id -> new Location[2]);
        pair[corner] = point.clone();
        tell(player, ChatColor.GREEN, "Portal corner " + (corner + 1) + " marked at " + coordinates(point) + ".");
        if (pair[0] != null && pair[1] != null && pair[0].getWorld() == pair[1].getWorld()) {
            tell(player, ChatColor.GREEN, "Use /rtp portal create <name> [location] to save this portal.");
        }
    }

    private void create(Player player, String name, String destination) {
        Location[] pair = selections.get(player.getUniqueId());
        if (pair == null || pair[0] == null || pair[1] == null || pair[0].getWorld() != pair[1].getWorld()) {
            tell(player, ChatColor.RED, "Mark two portal corners in the same world first.");
            return;
        }
        try {
            Portal portal = new Portal(name.toLowerCase(Locale.ROOT), pair[0].getWorld().getName(),
                    pair[0].getBlockX(), pair[0].getBlockY(), pair[0].getBlockZ(),
                    pair[1].getBlockX(), pair[1].getBlockY(), pair[1].getBlockZ(), destination);
            if (edit(player, name, portal)) selections.remove(player.getUniqueId());
        } catch (IllegalArgumentException invalid) {
            tell(player, ChatColor.RED, invalid.getMessage());
        }
    }

    private boolean edit(CommandSender sender, String rawName, Portal portal) {
        String name = rawName.toLowerCase(Locale.ROOT);
        if (!NAME.matcher(name).matches()) {
            tell(sender, ChatColor.RED, "Invalid portal name '" + rawName + "'.");
            return false;
        }
        try {
            File file = configFile();
            YamlConfiguration next = readFile(file);
            Map<String, Portal> existing = readPortals(next);
            Portal old = existing.get(name);
            if (portal != null && old != null) {
                tell(sender, ChatColor.RED, "RTP portal '" + name + "' already exists.");
                return false;
            }
            if (portal == null) {
                if (old == null) {
                    tell(sender, ChatColor.RED, "Unknown RTP portal '" + name + "'.");
                    return false;
                }
                next.set("portals/" + old.key, null);
            } else {
                if (resolve(next, portal) == null) {
                    tell(sender, ChatColor.RED, "Unknown RTP location or world '" + destination(next, portal) + "'.");
                    return false;
                }
                portal.save(next.createSection("portals/" + name));
            }
            validateCooldown(next);
            Map<String, Portal> changed = readPortals(next);
            LegacyCompat.saveYamlAtomically(next, file);
            settings = next;
            portals = changed;
            tell(sender, ChatColor.GREEN, "RTP portal '" + name + "' "
                    + (portal == null ? "removed." : "created, destination: " + destination(next, portal) + "."));
            return true;
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException failed) {
            tell(sender, ChatColor.RED, "Could not save RTP portals: " + failed.getMessage());
            return false;
        }
    }

    private void list(CommandSender sender) {
        if (portals.isEmpty()) {
            tell(sender, ChatColor.YELLOW, "No RTP portals are configured.");
            return;
        }
        for (Portal portal : portals.values()) {
            tell(sender, ChatColor.GREEN, portal.name + ": " + portal.world + " (" + portal.minX + ", "
                    + portal.minY + ", " + portal.minZ + ") to (" + portal.maxX + ", " + portal.maxY + ", "
                    + portal.maxZ + ") -> " + destination(settings, portal));
        }
    }

    private void search(Player player, Portal portal, Destination target, int remaining) {
        if (!stillEntering(player, portal)) return;
        Location landing = target.tryColumn(random, player.getLocation());
        if (landing == null && remaining > 1 && target.valid()) {
            // The legacy Bukkit API may load a chunk synchronously. Try at most one column per tick.
            plugin.getServer().getScheduler().runTask(plugin, () -> search(player, portal, target, remaining - 1));
            return;
        }
        pending.remove(player.getUniqueId(), player);
        if (landing == null) {
            tell(player, ChatColor.RED, "Could not find a safe random location.");
        } else if (player.teleport(landing, PlayerTeleportEvent.TeleportCause.PLUGIN)) {
            tell(player, ChatColor.GREEN, "Randomly teleported to " + coordinates(landing)
                    + " in " + landing.getWorld().getName() + ".");
        }
    }

    private static String coordinates(Location location) {
        return location.getBlockX() + ", " + location.getBlockY() + ", " + location.getBlockZ();
    }

    private static String destination(ConfigurationSection config, Portal portal) {
        String name = portal.location == null ? config.getString("default-location", "{world}") : portal.location;
        return name.trim().isEmpty() ? portal.world : name.replace("{world}", portal.world);
    }

    private Destination resolve(ConfigurationSection config, Portal portal) {
        String name = destination(config, portal);
        ConfigurationSection named = config.getConfigurationSection("locations");
        ConfigurationSection area = null;
        if (named != null) {
            for (String key : named.getKeys(false)) {
                if (key.equalsIgnoreCase(name)) {
                    area = named.getConfigurationSection(key);
                    if (area == null) return null;
                    break;
                }
            }
        }
        World world = plugin.getServer().getWorld(area == null ? name : area.getString("world", name));
        if (world == null) return null;
        return new Destination(world, area == null ? savedCenter.apply(world) : null, config, area);
    }

    private File configFile() {
        return ConfigLayout.featureFile(plugin.getDataFolder().toPath(), "rtp.yml").toFile();
    }

    private YamlConfiguration readFile(File file) throws IOException, InvalidConfigurationException {
        YamlConfiguration config = new YamlConfiguration();
        config.options().pathSeparator('/');
        if (file.isFile()) config.load(file);
        return config;
    }

    private void load(YamlConfiguration config) {
        validateCooldown(config);
        portals = readPortals(config);
        settings = config;
    }

    private static void validateCooldown(ConfigurationSection config) {
        long seconds = config.getLong("portal-cooldown", 5L);
        if (seconds < 0 || seconds > 86400) throw new IllegalArgumentException("portal-cooldown must be 0 to 86400 seconds");
    }

    private static Map<String, Portal> readPortals(ConfigurationSection config) {
        Map<String, Portal> result = new TreeMap<>();
        ConfigurationSection section = config.getConfigurationSection("portals");
        if (section == null) return result;
        for (String key : section.getKeys(false)) {
            ConfigurationSection row = section.getConfigurationSection(key);
            if (row == null) throw new IllegalArgumentException("portals." + key + " must be a section");
            String location = row.getString("location", "").trim();
            Portal portal = new Portal(key, row.getString("world", ""),
                    readCoordinate(row, "from/x"), readCoordinate(row, "from/y"), readCoordinate(row, "from/z"),
                    readCoordinate(row, "to/x"), readCoordinate(row, "to/y"), readCoordinate(row, "to/z"),
                    location.isEmpty() ? null : location);
            if (result.put(portal.name, portal) != null) throw new IllegalArgumentException("Duplicate portal " + key);
        }
        return result;
    }

    private static int readCoordinate(ConfigurationSection section, String key) {
        if (!section.isInt(key)) throw new IllegalArgumentException(section.getName() + ": " + key + " must be an integer");
        return section.getInt(key);
    }

    private void tell(CommandSender sender, ChatColor color, String message) {
        runtime.send(sender, color + message);
    }

    private static final class Portal {
        final String key, name, world, location;
        final int minX, minY, minZ, maxX, maxY, maxZ;

        Portal(String key, String world, int x1, int y1, int z1, int x2, int y2, int z2, String location) {
            if (!NAME.matcher(key).matches() || world.trim().isEmpty() || location != null && !NAME.matcher(location).matches()) {
                throw new IllegalArgumentException("Invalid portal name, world or location for '" + key + "'.");
            }
            this.key = key;
            this.name = key.toLowerCase(Locale.ROOT);
            this.world = world;
            this.location = location;
            minX = Math.min(x1, x2);
            minY = Math.min(y1, y2);
            minZ = Math.min(z1, z2);
            maxX = Math.max(x1, x2);
            maxY = Math.max(y1, y2);
            maxZ = Math.max(z1, z2);
        }

        boolean contains(Location point) {
            return point.getWorld() != null && world.equals(point.getWorld().getName())
                    && point.getBlockX() >= minX && point.getBlockX() <= maxX
                    && point.getBlockY() >= minY && point.getBlockY() <= maxY
                    && point.getBlockZ() >= minZ && point.getBlockZ() <= maxZ;
        }

        void save(ConfigurationSection section) {
            section.set("world", world);
            section.set("from/x", minX);
            section.set("from/y", minY);
            section.set("from/z", minZ);
            section.set("to/x", maxX);
            section.set("to/y", maxY);
            section.set("to/z", maxZ);
            if (location != null) section.set("location", location);
        }
    }

    private static final class Destination {
        final World world;
        final double centerX, centerZ, minRange, maxRange;
        final int minY, maxY, attempts;
        final boolean circle, scanUp;

        Destination(World world, Location savedCenter, ConfigurationSection config, ConfigurationSection area) {
            this.world = world;
            Location center = savedCenter != null ? savedCenter : world.getWorldBorder().getCenter();
            centerX = area == null ? center.getX() : area.getDouble("center/x", center.getX());
            centerZ = area == null ? center.getZ() : area.getDouble("center/z", center.getZ());
            minRange = area == null ? 0 : area.getDouble("min-range", 0);
            double fallbackRange = config.getDouble("default-max-range", 5000);
            maxRange = area == null ? fallbackRange : area.getDouble("max-range", fallbackRange);
            boolean nether = world.getEnvironment() == World.Environment.NETHER;
            int floor = minHeight(world) + 1;
            minY = Math.max(floor, area == null ? (nether ? 32 : floor) : area.getInt("min-y", nether ? 32 : floor));
            int ceiling = nether ? Math.min(120, world.getMaxHeight() - 2) : world.getMaxHeight() - 2;
            maxY = Math.min(ceiling, area == null ? ceiling : area.getInt("max-y", ceiling));
            scanUp = nether || area != null && area.contains("max-y");
            circle = area != null && "circle".equalsIgnoreCase(area.getString("shape", "square"));
            attempts = Math.max(1, Math.min(200, config.getInt("find-attempts", 24)));
        }

        boolean valid() {
            return Double.isFinite(centerX) && Double.isFinite(centerZ) && Double.isFinite(maxRange)
                    && Double.isFinite(minRange) && minRange >= 0 && maxRange > minRange && maxY >= minY;
        }

        Location tryColumn(Random random, Location facing) {
            if (!valid()) return null;
            WorldBorder border = world.getWorldBorder();
            Location borderCenter = border.getCenter();
            double half = border.getSize() / 2;
            double xOffset, zOffset;
            if (circle) {
                double radius = Math.sqrt(minRange * minRange + random.nextDouble()
                        * (maxRange * maxRange - minRange * minRange));
                double angle = random.nextDouble() * 2 * Math.PI;
                xOffset = Math.cos(angle) * radius;
                zOffset = Math.sin(angle) * radius;
            } else {
                xOffset = (random.nextDouble() * 2 - 1) * maxRange;
                zOffset = (random.nextDouble() * 2 - 1) * maxRange;
            }
            double x = Math.floor(centerX + xOffset) + 0.5;
            double z = Math.floor(centerZ + zOffset) + 0.5;
            double range = circle ? Math.hypot(x - centerX, z - centerZ)
                    : Math.max(Math.abs(x - centerX), Math.abs(z - centerZ));
            if (range < minRange || range > maxRange || Math.abs(x) >= 30_000_000 || Math.abs(z) >= 30_000_000
                    || Math.abs(x - borderCenter.getX()) + 0.3 >= half
                    || Math.abs(z - borderCenter.getZ()) + 0.3 >= half) return null;
            int y = landingY((int) Math.floor(x), (int) Math.floor(z));
            return y < minY ? null : new Location(world, x, y, z, facing.getYaw(), facing.getPitch());
        }

        private int landingY(int x, int z) {
            if (scanUp) {
                for (int y = minY; y <= maxY; y++) if (safe(x, y, z)) return y;
            } else {
                // Bukkit versions disagree on whether the heightmap returns the surface or the space above it.
                int height = world.getHighestBlockYAt(x, z);
                for (int y = Math.min(maxY, height + 1); y >= Math.max(minY, height); y--) {
                    if (safe(x, y, z)) return y;
                }
            }
            return Integer.MIN_VALUE;
        }

        private boolean safe(int x, int y, int z) {
            return LegacyTravelModule.isSafeGround(world.getBlockAt(x, y - 1, z).getType())
                    && air(world.getBlockAt(x, y, z).getType())
                    && air(world.getBlockAt(x, y + 1, z).getType());
        }

        private static boolean air(Material material) {
            String name = material.name();
            return name.equals("AIR") || name.equals("CAVE_AIR") || name.equals("VOID_AIR");
        }

        private static int minHeight(World world) {
            try {
                return (Integer) World.class.getMethod("getMinHeight").invoke(world);
            } catch (ReflectiveOperationException unavailable) {
                return 0;
            }
        }
    }
}
