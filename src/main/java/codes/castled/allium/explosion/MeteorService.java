package codes.castled.allium.explosion;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/** Owns a strike from selection through the crater effect. Regeneration outlives the strike. */
public final class MeteorService implements Listener {
    private final PluginStart plugin;
    private final RegenerationService regeneration;
    private final MeteorProtection protection;
    private final Map<UUID, Strike> active = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public MeteorService(PluginStart plugin, RegenerationService regeneration) {
        this.plugin = plugin;
        this.regeneration = regeneration;
        this.protection = new MeteorProtection(plugin);
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, PluginStart.bukkitPlugin(plugin));
    }

    public void disable() {
        closed = true;
        HandlerList.unregisterAll(this);
        for (Strike strike : active.values()) strike.stop();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onUnload(WorldUnloadEvent event) {
        for (Strike strike : active.values()) {
            if (strike.center.getWorld() == event.getWorld()) strike.stop();
        }
    }

    public void launch(Player player, MeteorType type, int power) {
        if (closed || !player.isOnline()) return;
        if (!player.hasPermission("allium.meteor")) {
            UtilitySupport.send(plugin, player, Messages.NO_PERMISSION);
            return;
        }
        if (active.containsKey(player.getUniqueId())) {
            UtilitySupport.send(plugin, player, Messages.METEOR_BUSY);
            return;
        }
        MeteorSettings options = regeneration.settings().meteor();
        Location eye = player.getEyeLocation();
        int range = traceRange(eye, options.range());
        RayTraceResult hit = range == 0 ? null :
                player.getWorld().rayTraceBlocks(eye, eye.getDirection(), range, FluidCollisionMode.NEVER, true);
        if (hit == null || hit.getHitBlock() == null) {
            UtilitySupport.send(plugin, player, Messages.EXPLOSIVE_NO_TARGET);
            return;
        }
        Location center = hit.getHitBlock().getLocation().add(.5, .5, .5);
        Strike strike = new Strike(player, center, type, power, options);
        UtilitySupport.onRegion(plugin, center.getWorld(), center.getBlockX() >> 4, center.getBlockZ() >> 4, strike::start);
    }

    /** Clip the ray before Bukkit can synchronously load a chunk or trace into a foreign region.
     * Each eight-block segment fits entirely within four blocks of its midpoint on both axes. */
    int traceRange(Location eye, int range) {
        Vector direction = eye.getDirection();
        for (int start = 0; start < range; start += 8) {
            int length = Math.min(8, range - start);
            Location midpoint = eye.clone().add(direction.clone().multiply(start + length / 2.0));
            if (!MeteorCrater.loaded(plugin, midpoint, (length + 1) / 2)) return start;
        }
        return range;
    }

    private final class Strike {
        final Player player;
        final Location center;
        final MeteorType type;
        final MeteorSettings options;
        final int power;
        final int radius;
        final MeteorEffects effects;
        MeteorLava lava;
        TaskHandle task = TaskHandle.NONE;
        int age;

        Strike(Player player, Location center, MeteorType type, int power, MeteorSettings options) {
            this.player = player;
            this.center = center;
            this.type = type;
            this.options = options;
            this.power = power;
            this.radius = options.radius(power);
            this.effects = new MeteorEffects(center, type, radius);
        }

        void start() {
            if (closed) return;
            MeteorCrater plan = MeteorCrater.plan(plugin, regeneration, protection, center, radius);
            if (plan.refusal() != null) {
                UtilitySupport.send(plugin, player, plan.refusal());
                return;
            }
            if (active.putIfAbsent(player.getUniqueId(), this) != null) {
                UtilitySupport.send(plugin, player, Messages.METEOR_BUSY);
                return;
            }
            World world = center.getWorld();
            task = plugin.getScheduler().repeatOn(BukkitServerThread.region(plugin, world, center.getBlockX() >> 4,
                    center.getBlockZ() >> 4), this::tick, 50, 50);
            if (task == TaskHandle.NONE) {
                stop();
                return;
            }
            UtilitySupport.audit(plugin, player, "meteor", "type=" + type + " power=" + power + " world=" + world.getName()
                    + " target=" + center.getBlockX() + "," + center.getBlockY() + "," + center.getBlockZ());
        }

        boolean tick() {
            try {
                if (!closed && MeteorCrater.loaded(plugin, center, 0) && advance(age++)) return true;
            } catch (RuntimeException | LinkageError failure) {
                plugin.logger().warning("Meteor strike stopped at " + center + ": " + failure);
                UtilitySupport.send(plugin, player, Messages.METEOR_UNAVAILABLE);
            }
            stop();
            return false;
        }

        private boolean advance(int tick) {
            int remaining = options.countdownTicks() - tick;
            if (remaining > 0) {
                if (remaining % 20 == 0) title(Messages.METEOR_COUNTDOWN, remaining / 20, 17);
                effects.warn(remaining);
                return true;
            }
            int descent = -remaining;
            if (descent < options.descentTicks()) {
                if (descent == 0) title(Messages.METEOR_LOOK_UP, 0, options.descentTicks() - 4);
                effects.descend(descent, options.descentTicks());
                return true;
            }
            int aftermath = descent - options.descentTicks();
            if (aftermath == 0 && !impact()) return false;
            if (aftermath >= options.aftermathTicks()) return false;
            if (lava != null) {
                if (aftermath == options.aftermathTicks() * 2 / 5) lava.show();
                if (aftermath == options.aftermathTicks() * 4 / 5) lava.close();
            }
            effects.aftermath(aftermath, options.aftermathTicks());
            return true;
        }

        private boolean impact() {
            // Never use a stale block list or an approval from before the countdown.
            MeteorCrater crater = MeteorCrater.plan(plugin, regeneration, protection, center, radius);
            if (crater.refusal() != null) {
                UtilitySupport.send(plugin, player, crater.refusal());
                return false;
            }
            List<Block> blocks = crater.blocks();
            List<BlockData> debris = new ArrayList<>();
            int samples = Math.min(24, blocks.size());
            for (int i = 0; i < samples; i++) {
                debris.add(blocks.get(i * blocks.size() / samples).getBlockData());
            }
            if (!regeneration.meteor(center, blocks, options)) {
                UtilitySupport.send(plugin, player, Messages.METEOR_UNAVAILABLE);
                return false;
            }
            if (type == MeteorType.FIRE) lava = new MeteorLava(plugin, center, radius, blocks);
            effects.impact(debris);
            if (options.knockback() > 0) knockback(center, radius + 4, options.knockback());
            return true;
        }

        @SuppressWarnings("deprecation")
        private void title(Messages message, int seconds, int stay) {
            UtilitySupport.onOwner(plugin, player, () -> {
                if (!player.isOnline() || player.getWorld() != center.getWorld()) return;
                String text = plugin.getMessageManager().resolveFor(player, message, "{seconds}", Integer.toString(seconds),
                        "{color}", type.color());
                String[] lines = MessageManager.colorize(text).split("\n", 2);
                player.sendTitle(lines[0], lines.length == 2 ? lines[1] : "", 0, stay, 4);
            });
        }

        void stop() {
            if (!active.remove(player.getUniqueId(), this)) return;
            task.cancel();
            // All displays are non-persistent. Folia cannot accept tasks once its regions halt.
            if (BukkitServerThread.isFolia() && !plugin.isEnabled()) return;
            UtilitySupport.onRegion(plugin, center.getWorld(), center.getBlockX() >> 4, center.getBlockZ() >> 4, () -> {
                effects.close();
                if (lava != null) lava.close();
            });
        }
    }

    private void knockback(Location center, int reach, double strength) {
        World world = center.getWorld();
        Predicate<Location> allowed = protection.query(world);
        for (Entity entity : world.getNearbyEntities(center, reach, reach, reach)) {
            if (!(entity instanceof Player || entity instanceof Mob)) continue;
            if (BukkitServerThread.isFolia() && !BukkitServerThread.entity(plugin, entity).isServerThread()) continue;
            if (entity.isInsideVehicle()) continue;
            if (entity instanceof Player player && player.getGameMode() == GameMode.SPECTATOR) continue;
            Location at = entity.getLocation();
            if (!allowed.test(at)) continue;
            Vector push = impulse(at.toVector().subtract(center.toVector()), reach, strength);
            if (push.lengthSquared() > 0) entity.setVelocity(push);
        }
    }

    static Vector impulse(Vector offset, double reach, double strength) {
        double force = strength * Math.max(0, 1 - offset.length() / reach);
        Vector horizontal = offset.clone().setY(0);
        if (horizontal.lengthSquared() > 1e-6) horizontal.normalize();
        return horizontal.multiply(force).setY(force * .65);
    }
}
