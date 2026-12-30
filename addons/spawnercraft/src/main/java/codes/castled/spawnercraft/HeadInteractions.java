package codes.castled.spawnercraft;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Decorative heads keep vanilla right-click and placement behaviour. */
record HeadInteractions(Heads heads, GuideOpener guide) implements Listener {
    @FunctionalInterface
    interface GuideOpener {
        void open(Player player, String mob, boolean core);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;
        if (action == Action.RIGHT_CLICK_BLOCK && event.useItemInHand() == org.bukkit.event.Event.Result.DENY) return;
        ItemStack item = event.getItem();
        String core = heads.coreMob(item);
        String mob = core != null ? core : heads.mob(item);
        if (!heads.isIngredient(mob)) return;
        event.setCancelled(true);
        if (event.getPlayer().hasPermission("spawnercraft.use")) guide.open(event.getPlayer(), mob, core != null);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onIngredientPlace(BlockPlaceEvent event) {
        // Also cover off-hand placements and previously issued cores.
        ItemStack item = event.getItemInHand();
        if (heads.coreMob(item) != null || heads.isIngredient(heads.mob(item))) event.setCancelled(true);
    }
}
