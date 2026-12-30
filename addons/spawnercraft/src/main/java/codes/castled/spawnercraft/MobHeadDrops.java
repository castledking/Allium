package codes.castled.spawnercraft;

import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Supplier;

final class MobHeadDrops implements Listener {
    private static final NamespacedKey MORE_MOB_HEADS = new NamespacedKey("more_mob_heads", "entities/cow");
    private static final NamespacedKey STACK = new NamespacedKey("spawnermeta", "managed_spawned_stack");
    private static final NamespacedKey STACK_AMOUNT = new NamespacedKey("spawnermeta", "managed_spawned_stack_amount");
    private static final NamespacedKey SPAWNED = new NamespacedKey("spawnermeta", "spawned");

    private enum DropMode { SKIP, ROLL, REPLACE }
    private record StackKill(int before, DropMode mode) {}

    private final Server server;
    private final Heads heads;
    private final Supplier<ConfigurationSection> config;
    private final ThreadLocal<Map<EntityDamageEvent, StackKill>> potentialStackKills = ThreadLocal.withInitial(IdentityHashMap::new);

    MobHeadDrops(Server server, Heads heads, Supplier<ConfigurationSection> config) {
        this.server = server;
        this.heads = heads;
        this.config = config;
    }

    boolean moreMobHeadsEnabled() {
        // Check the active loot registry, so renaming a zip or reloading datapacks needs no restart.
        return server.getLootTable(MORE_MOB_HEADS) != null;
    }

    private DropMode mode(String mob, ConfigurationSection settings) {
        if (!settings.getBoolean("drops.enabled", true) || !settings.getBoolean("drops.mobs." + mob + ".enabled", true)) {
            return DropMode.SKIP;
        }
        if (!moreMobHeadsEnabled()) return DropMode.ROLL;
        return heads.isIngredient(mob) ? DropMode.REPLACE : DropMode.SKIP;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        var mob = event.getEntity();
        Player killer = mob.getKiller();
        if (killer == null) return;
        var settings = config.get();
        String family = mob.getType().getKey().getKey();
        DropMode mode = mode(family, settings);
        if (mode == DropMode.SKIP) return;
        if (mode == DropMode.REPLACE) event.getDrops().removeIf(stack -> heads.isDatapackDrop(stack, family));
        var drops = heads.roll(mob, killer, settings);
        // SpawnerMeta multiplies the normal loot list. Keep the configured head roll per mob.
        if (mob.getPersistentDataContainer().getOrDefault(SPAWNED, PersistentDataType.BYTE, (byte) 0) > 0) {
            drops.forEach(drop -> mob.getWorld().dropItemNaturally(mob.getLocation(), drop));
        } else {
            event.getDrops().addAll(drops);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void beforeStackKill(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof LivingEntity mob) || event.getFinalDamage() < mob.getHealth()) return;
        int before = stackAmount(mob);
        if (before <= 1) return;
        DropMode mode = mode(mob.getType().getKey().getKey(), config.get());
        if (mode != DropMode.SKIP) potentialStackKills.get().put(event, new StackKill(before, mode));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onStackLoot(LootGenerateEvent event) {
        // SpawnerMeta generates loot inside the damage event, before multiplying it and
        // decrementing the stack. Only filter the pending mob's own virtual kill.
        if (event.getInventoryHolder() != null || !(event.getEntity() instanceof LivingEntity mob)
                || event.getLootContext().getLootedEntity() != mob) return;
        for (var pending : potentialStackKills.get().entrySet()) {
            if (pending.getKey().getEntity() == mob && pending.getKey().isCancelled()
                    && pending.getValue().mode() == DropMode.REPLACE) {
                String family = mob.getType().getKey().getKey();
                event.getLoot().removeIf(stack -> heads.isDatapackDrop(stack, family));
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void afterStackKill(EntityDamageEvent event) {
        StackKill pending = potentialStackKills.get().remove(event);
        if (pending == null || !event.isCancelled() || !(event.getEntity() instanceof LivingEntity mob)
                || stackAmount(mob) != pending.before() - 1) return;
        // A virtual kill cancels damage, decrements the existing stack, and emits no death event.
        Player killer = killer(event);
        heads.roll(mob, killer == null ? mob.getKiller() : killer, config.get()).forEach(
                drop -> mob.getWorld().dropItemNaturally(mob.getLocation(), drop));
    }

    private static int stackAmount(LivingEntity mob) {
        var data = mob.getPersistentDataContainer();
        if (data.getOrDefault(STACK, PersistentDataType.BYTE, (byte) 0) <= 0) return 0;
        return data.getOrDefault(STACK_AMOUNT, PersistentDataType.INTEGER, 1);
    }

    private static Player killer(EntityDamageEvent event) {
        if (!(event instanceof EntityDamageByEntityEvent attack)) return null;
        if (attack.getDamager() instanceof Player player) return player;
        if (attack.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player player) return player;
        if (attack.getDamager() instanceof Tameable tameable && tameable.getOwner() instanceof Player player) return player;
        return null;
    }
}
