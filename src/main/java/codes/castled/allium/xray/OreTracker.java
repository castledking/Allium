package codes.castled.allium.xray;

import codes.castled.allium.PluginStart;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.xray.OreHistory.Mining;
import codes.castled.allium.xray.OreHistory.Site;
import codes.castled.allium.xray.OreMarks.Pos;
import codes.castled.allium.xray.XraySettings.Rule;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Takes region-owned block snapshots, then hands immutable mining records to storage. */
final class OreTracker implements Listener {
    static final String BYPASS = "allium.xray.bypass";
    private static final int MAX_VEIN = 500;

    record Detection(Mining mining, XraySettings settings, Rule rule) {}

    private final PluginStart plugin;
    private final Supplier<XraySettings> settings;
    private final Predicate<Detection> record;

    OreTracker(PluginStart plugin, Supplier<XraySettings> settings, Predicate<Detection> record) {
        this.plugin = plugin;
        this.settings = settings;
        this.record = record;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void placed(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (!settings.get().byMaterial().containsKey(block.getType())) return;
        var marks = new OreMarks(plugin, block.getWorld());
        marks.set(Pos.of(block), OreMarks.PLACED);
        marks.save();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void broken(BlockBreakEvent event) {
        Block block = event.getBlock();
        XraySettings current = settings.get();
        Rule rule = current.byMaterial().get(block.getType());
        if (rule == null) return;
        World world = block.getWorld();
        Pos origin = Pos.of(block);
        var marks = new OreMarks(plugin, world);
        int flags = marks.get(origin);
        Player player = event.getPlayer();
        if (current.tracks(world.getName()) && rule.allows(origin.y(), block.getLightLevel()) && canTrack(player)
                && !ignoredPlaced(current, flags) && (!current.ignoreSilkTouch()
                        || !player.getInventory().getItemInMainHand().containsEnchantment(Enchantment.SILK_TOUCH))) {
            List<Pos> discovered = vein(marks, origin, rule, current.ignorePlaced());
            var mining = new Mining(player.getUniqueId(), player.getName(), rule.id(), 1, discovered.size(),
                    site(world, origin), System.currentTimeMillis(), false);
            if (record.test(new Detection(mining, current, rule))) {
                for (Pos pos : discovered) marks.set(pos, marks.get(pos) | OreMarks.FOUND);
            }
        }
        marks.set(origin, 0);
        marks.save();
    }

    private static List<Pos> vein(OreMarks marks, Pos origin, Rule rule, boolean ignorePlaced) {
        var pending = new ArrayDeque<Pos>();
        var visited = new HashSet<Pos>();
        var discovered = new ArrayList<Pos>();
        pending.add(origin);
        visited.add(origin);
        while (!pending.isEmpty() && discovered.size() < MAX_VEIN) {
            Pos pos = pending.removeFirst();
            Block block = marks.block(pos);
            if (block == null || !rule.materials().contains(block.getType())) continue;
            int flags = marks.get(pos);
            if ((flags & OreMarks.FOUND) != 0 || ignorePlaced && (flags & OreMarks.PLACED) != 0) continue;
            discovered.add(pos);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        Pos neighbor = pos.add(dx, dy, dz);
                        if (visited.add(neighbor)) pending.addLast(neighbor);
                    }
                }
            }
        }
        return discovered;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void entityExplosion(EntityExplodeEvent event) {
        Player miner = event.getEntity() instanceof TNTPrimed tnt && tnt.getSource() instanceof Player player ? player : null;
        exploded(event.getLocation().getWorld(), event.blockList(), miner);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void blockExplosion(BlockExplodeEvent event) {
        exploded(event.getBlock().getWorld(), event.blockList(), null);
    }

    private void exploded(World world, List<Block> blocks, Player miner) {
        if (world == null || blocks.isEmpty()) return;
        XraySettings current = settings.get();
        var marks = new OreMarks(plugin, world);
        var batches = new LinkedHashMap<Rule, Blast>();
        boolean credit = miner != null && current.tracks(world.getName());
        for (Block block : blocks) {
            Pos pos = Pos.of(block);
            if (marks.block(pos) == null) continue;
            Rule rule = current.byMaterial().get(block.getType());
            if (rule == null) continue;
            int flags = marks.get(pos);
            marks.set(pos, 0);
            if (credit && rule.tnt() && rule.allows(pos.y(), block.getLightLevel()) && !ignoredPlaced(current, flags)) {
                batches.computeIfAbsent(rule, key -> new Blast(site(world, pos))).add((flags & OreMarks.FOUND) == 0);
            }
        }
        marks.save();
        if (batches.isEmpty()) return;
        long time = System.currentTimeMillis();
        BukkitServerThread.onOwner(plugin, plugin.getScheduler(), miner, () -> {
            if (!canTrack(miner)) return;
            batches.forEach((rule, batch) -> record.test(new Detection(new Mining(miner.getUniqueId(), miner.getName(),
                    rule.id(), batch.mined, batch.found, batch.site, time, true), current, rule)));
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void extended(BlockPistonExtendEvent event) {
        moveMarks(event.getBlock().getWorld(), event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void retracted(BlockPistonRetractEvent event) {
        moveMarks(event.getBlock().getWorld(), event.getBlocks(), event.getDirection());
    }

    private void moveMarks(World world, List<Block> blocks, BlockFace direction) {
        if (blocks.isEmpty()) return;
        var marks = new OreMarks(plugin, world);
        Map<Pos, Integer> moved = new LinkedHashMap<>();
        for (Block block : blocks) {
            Pos pos = Pos.of(block);
            moved.put(pos, marks.get(pos));
            marks.set(pos, 0);
        }
        moved.forEach((pos, flags) -> marks.set(pos.add(direction.getModX(), direction.getModY(), direction.getModZ()), flags));
        marks.save();
    }

    private static boolean canTrack(Player player) {
        GameMode mode = player.getGameMode();
        return (mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE) && !player.hasPermission(BYPASS);
    }

    private static boolean ignoredPlaced(XraySettings settings, int flags) {
        return settings.ignorePlaced() && (flags & OreMarks.PLACED) != 0;
    }

    private static Site site(World world, Pos pos) {
        return new Site(world.getName(), pos.x(), pos.y(), pos.z());
    }

    private static final class Blast {
        private final Site site;
        private int mined;
        private int found;

        private Blast(Site site) {
            this.site = site;
        }

        private void add(boolean newOre) {
            mined++;
            if (newOre) found++;
        }
    }
}
