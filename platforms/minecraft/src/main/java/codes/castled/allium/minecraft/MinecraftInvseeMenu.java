package codes.castled.allium.minecraft;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;

/**
 * The /invsee menu from 26.1. On 26.4 the locked cells after the off-hand cannot be swapped for
 * refusing slots (slots take a section there), so clicks on them are refused here instead.
 */
public final class MinecraftInvseeMenu extends MinecraftNativePlatform.InvseeMenu {
    public MinecraftInvseeMenu(int id, Inventory viewerInventory, SimpleContainer view, ServerPlayer owner) {
        super(id, viewerInventory, view, owner);
    }

    @Override
    public void clicked(int slot, int button, ContainerInput input, Player player) {
        if (lockedCell(slot)) return;
        super.clicked(slot, button, input, player);
    }
}
