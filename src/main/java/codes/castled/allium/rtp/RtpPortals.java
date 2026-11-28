package codes.castled.allium.rtp;

import codes.castled.allium.PluginStart;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BukkitServerThread;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Random teleport portals ({@code portals} in {@code rtp.yml}): boxes of blocks that send whoever walks
 * into them to a random spot of a location, as BetterRTP's portals addon does. Staff mark two corners
 * ({@code /rtp portal pos1}, {@code pos2}: the block they look at, or the one they stand in) and name the
 * box ({@code /rtp portal create <name> [location]}).
 *
 * <p>A portal fires when a player with {@code allium.rtp.portal.use} steps into it from outside it, so
 * walking around inside, or being teleported into one, does nothing. Its teleport is free and skips the
 * warmup and the {@code /rtp} cooldown; {@code portal-cooldown} keeps one player from using portals
 * again straight away.
 */
public final class RtpPortals implements Listener {

    /** How far {@code pos1} and {@code pos2} look for a block. */
    static final int REACH = 10;
    static final List<String> SUBCOMMANDS = List.of("pos1", "pos2", "create", "remove", "list");

    private final PluginStart plugin;
    private final RtpService rtp;
    private final Map<UUID, Selection> selections = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastUse = new ConcurrentHashMap<>();

    /** A portal being marked: its corners, each in its world. */
    static final class Selection {
        @Nullable Location first;
        @Nullable Location second;
    }

    RtpPortals(PluginStart plugin, RtpService rtp) {
        this.plugin = plugin;
        this.rtp = rtp;
    }

    void clear() {
        selections.clear();
        lastUse.clear();
    }

    // -- Walking in ------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location to = event.getTo();
        Location from = event.getFrom();
        if (to == null || to.getWorld() == null || sameBlock(from, to)) return;
        RtpSettings settings = rtp.settings();
        if (settings.portals().isEmpty()) return;
        String world = to.getWorld().getName();
        Optional<RtpSettings.Portal> entered = settings.portalAt(world, to.getBlockX(), to.getBlockY(), to.getBlockZ());
        if (entered.isEmpty()) return;
        RtpSettings.Portal portal = entered.get();
        if (from.getWorld() != null && portal.contains(from.getWorld().getName(), from.getBlockX(), from.getBlockY(), from.getBlockZ())) {
            return;
        }
        enter(event.getPlayer(), portal, settings.portalCooldownSeconds(), System.currentTimeMillis());
    }

    /** A player stepped into {@code portal} at {@code now}: sends them off unless they used a portal too recently. */
    void enter(Player player, RtpSettings.Portal portal, long cooldownSeconds, long now) {
        if (!player.hasPermission(RtpService.PERMISSION_PORTAL_USE)) return;
        Long last = lastUse.get(player.getUniqueId());
        long wait = last == null ? 0 : last + cooldownSeconds * 1000L - now;
        if (wait > 0) {
            send(player, Messages.RTP_PORTAL_WAIT, "{time}", ((wait + 999) / 1000) + "s");
            return;
        }
        lastUse.put(player.getUniqueId(), now);
        rtp.portal(player, portal);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        selections.remove(event.getPlayer().getUniqueId());
        lastUse.remove(event.getPlayer().getUniqueId());
    }

    private static boolean sameBlock(Location from, Location to) {
        return from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()
                && from.getWorld() == to.getWorld();
    }

    // -- /rtp portal -----------------------------------------------------------------------------

    /** {@code /rtp portal <pos1|pos2|create <name> [location]|remove <name>|list>}. */
    public void command(CommandSender sender, String[] args, Consumer<String> usage) {
        if (!sender.hasPermission(RtpService.PERMISSION_PORTAL)) {
            send(sender, Messages.NO_PERMISSION);
            return;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "pos1", "pos2" -> {
                if (args.length != 1) {
                    usage.accept("/rtp portal " + sub);
                } else if (!(sender instanceof Player player)) {
                    send(sender, Messages.PLAYER_ONLY);
                } else {
                    mark(player, sub.equals("pos1"));
                }
            }
            case "create" -> {
                if (args.length < 2 || args.length > 3) {
                    usage.accept("/rtp portal create <name> [location]");
                } else if (!(sender instanceof Player player)) {
                    send(sender, Messages.PLAYER_ONLY);
                } else {
                    create(player, args[1], args.length == 3 ? args[2] : null);
                }
            }
            case "remove", "delete" -> {
                if (args.length != 2) usage.accept("/rtp portal remove <name>");
                else remove(sender, args[1]);
            }
            case "list" -> {
                if (args.length != 1) usage.accept("/rtp portal list");
                else list(sender);
            }
            default -> usage.accept("/rtp portal");
        }
    }

    private void mark(Player player, boolean first) {
        Block target = null;
        try {
            target = player.getTargetBlockExact(REACH);
        } catch (RuntimeException | LinkageError unavailable) {
            // Older servers: the block the player stands in.
        }
        Block block = target == null || target.getType().isAir() ? player.getLocation().getBlock() : target;
        Location corner = block.getLocation();
        Selection selection = selections.computeIfAbsent(player.getUniqueId(), id -> new Selection());
        boolean wasReady = selection.first != null && selection.second != null;
        if (first) selection.first = corner;
        else selection.second = corner;
        try {
            player.sendBlockChange(corner, Material.GLOWSTONE.createBlockData());
        } catch (RuntimeException | LinkageError ignored) {
            // The marker is only a hint.
        }
        send(player, Messages.RTP_PORTAL_CORNER, "{corner}", first ? "1" : "2",
                "{x}", Integer.toString(corner.getBlockX()), "{y}", Integer.toString(corner.getBlockY()),
                "{z}", Integer.toString(corner.getBlockZ()));
        if (!wasReady && selection.first != null && selection.second != null) send(player, Messages.RTP_PORTAL_READY);
    }

    private void create(Player player, String rawName, @Nullable String location) {
        String name = rawName.toLowerCase(Locale.ROOT);
        Selection selection = selections.get(player.getUniqueId());
        if (selection == null || selection.first == null || selection.second == null
                || selection.first.getWorld() == null || selection.first.getWorld() != selection.second.getWorld()) {
            send(player, Messages.RTP_PORTAL_NO_SELECTION);
            return;
        }
        if (!RtpSettings.validName(name) || location != null && !RtpSettings.validName(location)) {
            send(player, Messages.RTP_INVALID_VALUE, "{reason}", "names use letters, digits, '.', '_' and '-'");
            return;
        }
        String worldName = selection.first.getWorld().getName();
        if (location != null && rtp.settings().resolve(location, worldName, w -> plugin.getServer().getWorld(w) != null).isEmpty()) {
            send(player, Messages.RTP_UNKNOWN_LOCATION, "{location}", location);
            return;
        }
        if (rtp.settings().portals().containsKey(name)) {
            send(player, Messages.RTP_PORTAL_EXISTS, "{portal}", name);
            return;
        }
        Location a = selection.first;
        Location b = selection.second;
        RtpSettings.Portal portal;
        try {
            portal = new RtpSettings.Portal(name, worldName, a.getBlockX(), a.getBlockY(), a.getBlockZ(),
                    b.getBlockX(), b.getBlockY(), b.getBlockZ(), location);
        } catch (IllegalArgumentException invalid) {
            send(player, Messages.RTP_INVALID_VALUE, "{reason}", String.valueOf(invalid.getMessage()));
            return;
        }
        try {
            boolean created = rtp.edit(yaml -> {
                String path = "portals." + name;
                if (yaml.contains(path)) return false;
                yaml.set(path + ".world", portal.world());
                yaml.set(path + ".from.x", portal.minX());
                yaml.set(path + ".from.y", portal.minY());
                yaml.set(path + ".from.z", portal.minZ());
                yaml.set(path + ".to.x", portal.maxX());
                yaml.set(path + ".to.y", portal.maxY());
                yaml.set(path + ".to.z", portal.maxZ());
                if (portal.location() != null) yaml.set(path + ".location", portal.location());
                return true;
            });
            if (!created) {
                send(player, Messages.RTP_PORTAL_EXISTS, "{portal}", name);
                return;
            }
        } catch (IllegalArgumentException invalid) {
            send(player, Messages.RTP_INVALID_VALUE, "{reason}", String.valueOf(invalid.getMessage()));
            return;
        } catch (IOException | InvalidConfigurationException failed) {
            send(player, Messages.RTP_SAVE_FAILED, "{reason}", String.valueOf(failed.getMessage()));
            return;
        }
        selections.remove(player.getUniqueId());
        plugin.logger().info("Random teleport portal " + name + " created by " + player.getName() + " in " + worldName
                + " from " + portal.minX() + "," + portal.minY() + "," + portal.minZ()
                + " to " + portal.maxX() + "," + portal.maxY() + "," + portal.maxZ() + ".");
        send(player, Messages.RTP_PORTAL_CREATED, "{portal}", name, "{size}", Long.toString(portal.volume()),
                "{location}", destination(portal));
    }

    private void remove(CommandSender sender, String rawName) {
        String name = rawName.toLowerCase(Locale.ROOT);
        try {
            boolean removed = rtp.edit(yaml -> {
                String path = "portals." + name;
                if (!yaml.contains(path)) return false;
                yaml.set(path, null);
                return true;
            });
            if (!removed) {
                send(sender, Messages.RTP_PORTAL_UNKNOWN, "{portal}", name);
                return;
            }
        } catch (IllegalArgumentException invalid) {
            send(sender, Messages.RTP_INVALID_VALUE, "{reason}", String.valueOf(invalid.getMessage()));
            return;
        } catch (IOException | InvalidConfigurationException failed) {
            send(sender, Messages.RTP_SAVE_FAILED, "{reason}", String.valueOf(failed.getMessage()));
            return;
        }
        plugin.logger().info("Random teleport portal " + name + " removed by " + sender.getName() + ".");
        send(sender, Messages.RTP_PORTAL_REMOVED, "{portal}", name);
    }

    private void list(CommandSender sender) {
        var portals = rtp.settings().portals();
        if (portals.isEmpty()) {
            send(sender, Messages.RTP_PORTAL_NONE);
            return;
        }
        send(sender, Messages.RTP_PORTAL_LIST, "{count}", Integer.toString(portals.size()));
        for (RtpSettings.Portal portal : new java.util.TreeMap<>(portals).values()) {
            send(sender, Messages.RTP_PORTAL_LIST_ENTRY, "{portal}", portal.name(), "{world}", portal.world(),
                    "{from}", portal.minX() + ", " + portal.minY() + ", " + portal.minZ(),
                    "{to}", portal.maxX() + ", " + portal.maxY() + ", " + portal.maxZ(),
                    "{location}", destination(portal));
        }
    }

    private String destination(RtpSettings.Portal portal) {
        return portal.location() != null ? portal.location()
                : rtp.settings().defaultLocation().replace("{world}", portal.world());
    }

    /** Completion after {@code /rtp portal}. */
    public List<String> complete(CommandSender sender, String[] args) {
        if (!sender.hasPermission(RtpService.PERMISSION_PORTAL) || args.length == 0) return List.of();
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> values = new ArrayList<>();
        if (args.length == 1) {
            values.addAll(SUBCOMMANDS);
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("remove") || args[0].equalsIgnoreCase("delete"))) {
            values.addAll(new java.util.TreeSet<>(rtp.settings().portals().keySet()));
        } else if (args.length == 3 && args[0].equalsIgnoreCase("create")) {
            values.addAll(rtp.names());
        }
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix)).limit(64).toList();
    }

    /** When {@code player} last used a portal, for tests. */
    @Nullable
    Long lastUse(UUID player) {
        return lastUse.get(player);
    }

    /** The marked corners of {@code player}'s portal, for tests. */
    @Nullable
    Selection selection(UUID player) {
        return selections.get(player);
    }

    private void send(CommandSender to, Messages message, String... replacements) {
        BukkitServerThread.onOwner(plugin, plugin.getScheduler(), to, () -> plugin.getMessageManager().send(to, message, replacements));
    }
}
