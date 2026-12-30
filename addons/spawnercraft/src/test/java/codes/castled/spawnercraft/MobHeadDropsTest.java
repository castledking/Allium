package codes.castled.spawnercraft;

import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MobHeadDropsTest {
    private static final NamespacedKey MARKER = new NamespacedKey("more_mob_heads", "entities/cow");
    private final Server server = mock(Server.class);
    private final Heads heads = mock(Heads.class);
    private final Player player = mock(Player.class);
    private final LivingEntity mob = mock(LivingEntity.class);
    private final PersistentDataContainer data = mock(PersistentDataContainer.class);
    private final ItemStack packHead = mock(ItemStack.class);
    private final ItemStack signedHead = mock(ItemStack.class);
    private final ItemStack other = mock(ItemStack.class);
    private final List<ItemStack> loot = new ArrayList<>(List.of(packHead, other));
    private final YamlConfiguration config = new YamlConfiguration();
    private final MobHeadDrops drops = new MobHeadDrops(server, heads, () -> config);
    private final EntityDeathEvent death = mock(EntityDeathEvent.class);

    @BeforeEach
    void setup() {
        when(server.getLootTable(MARKER)).thenReturn(mock(LootTable.class));
        when(mob.getType()).thenReturn(EntityType.COW);
        when(mob.getPersistentDataContainer()).thenReturn(data);
        when(data.getOrDefault(new NamespacedKey("spawnermeta", "spawned"),
                PersistentDataType.BYTE, (byte) 0)).thenReturn((byte) 0);
        when(mob.getKiller()).thenReturn(player);
        when(death.getEntity()).thenReturn(mob);
        when(death.getDrops()).thenReturn(loot);
        when(heads.isIngredient("cow")).thenReturn(true);
        when(heads.isDatapackDrop(packHead, "cow")).thenReturn(true);
        when(heads.roll(mob, player, config)).thenReturn(List.of(signedHead));
    }

    @Test
    void ingredientUsesOnlyAddonOddsEvenIfItsRollMisses() {
        when(heads.roll(mob, player, config)).thenReturn(List.of());
        drops.onDeath(death);
        assertEquals(List.of(other), loot);
        verify(heads).roll(mob, player, config);
    }

    @Test
    void decorativeDropsAreLeftToEnabledPackAndResumeWhenPackIsUnloaded() {
        when(mob.getType()).thenReturn(EntityType.FOX);
        drops.onDeath(death);
        assertEquals(List.of(packHead, other), loot);
        verify(heads, never()).roll(any(), any(), any());
        when(server.getLootTable(MARKER)).thenReturn(null);
        loot.clear();
        drops.onDeath(death);
        assertEquals(List.of(signedHead), loot);
    }

    @Test
    void disablingAddonDropsLeavesThePackAlone() {
        config.set("drops.enabled", false);
        drops.onDeath(death);
        assertEquals(List.of(packHead, other), loot);
        verify(heads, never()).roll(any(), any(), any());
    }

    @Test
    void virtualKillsFilterOnlyThePendingMobsLootAndRollOnceAfterDecrement() {
        var damage = mock(EntityDamageByEntityEvent.class);
        var generated = mock(LootGenerateEvent.class);
        var world = mock(World.class);
        var context = mock(LootContext.class);
        when(mob.getWorld()).thenReturn(world);
        when(damage.getEntity()).thenReturn(mob);
        when(damage.getDamager()).thenReturn(player);
        when(damage.isCancelled()).thenReturn(true);
        when(data.getOrDefault(new NamespacedKey("spawnermeta", "managed_spawned_stack"),
                PersistentDataType.BYTE, (byte) 0)).thenReturn((byte) 1);
        when(data.getOrDefault(new NamespacedKey("spawnermeta", "managed_spawned_stack_amount"),
                PersistentDataType.INTEGER, 1)).thenReturn(3, 2);
        when(generated.getEntity()).thenReturn(mob);
        when(generated.getLootContext()).thenReturn(context);
        when(context.getLootedEntity()).thenReturn(mob);
        when(generated.getLoot()).thenReturn(loot);
        drops.onStackLoot(generated);
        assertEquals(List.of(packHead, other), loot);
        drops.beforeStackKill(damage);
        drops.onStackLoot(generated);
        assertEquals(List.of(other), loot);
        verify(heads, never()).roll(any(), any(), any());
        drops.afterStackKill(damage);
        drops.afterStackKill(damage);
        verify(world).dropItemNaturally(mob.getLocation(), signedHead);
        verify(heads, times(1)).roll(mob, player, config);
    }
}
