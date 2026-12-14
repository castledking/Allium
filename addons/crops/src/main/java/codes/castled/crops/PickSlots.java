package codes.castled.crops;

import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.function.Predicate;
import java.util.function.Supplier;

/** Vanilla pick-block rules for an item the server resolves itself: select, swap in, or (creative) add. */
final class PickSlots {
    private static final int HOTBAR = 9, STORAGE = 36;

    private PickSlots() {}

    /** Returns whether the held slot or the inventory changed. */
    static boolean pick(PlayerInventory inventory, boolean creative, Predicate<ItemStack> matches, Supplier<ItemStack> fresh) {
        int found = -1;
        for (int slot = 0; slot < STORAGE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack != null && !stack.getType().isAir() && matches.test(stack)) {
                found = slot;
                break;
            }
        }
        if (found >= 0 && found < HOTBAR) {
            if (inventory.getHeldItemSlot() == found) return false;
            inventory.setHeldItemSlot(found);
            return true;
        }
        int target = suitableHotbarSlot(inventory);
        if (found >= HOTBAR) {
            ItemStack moved = inventory.getItem(found);
            inventory.setItem(found, inventory.getItem(target));
            inventory.setItem(target, moved);
            inventory.setHeldItemSlot(target);
            return true;
        }
        if (!creative) return false;
        ItemStack added = fresh.get();
        if (added == null) return false;
        ItemStack previous = inventory.getItem(target);
        if (previous != null && !previous.getType().isAir()) {
            int free = freeStorageSlot(inventory);
            if (free >= 0) inventory.setItem(free, previous);
        }
        inventory.setItem(target, added);
        inventory.setHeldItemSlot(target);
        return true;
    }

    /** The first empty hotbar slot from the held one, else the first unenchanted one, else the held one. */
    static int suitableHotbarSlot(PlayerInventory inventory) {
        int held = inventory.getHeldItemSlot();
        for (int i = 0; i < HOTBAR; i++) {
            int slot = (held + i) % HOTBAR;
            ItemStack stack = inventory.getItem(slot);
            if (stack == null || stack.getType().isAir()) return slot;
        }
        for (int i = 0; i < HOTBAR; i++) {
            int slot = (held + i) % HOTBAR;
            ItemStack stack = inventory.getItem(slot);
            if (stack.getEnchantments().isEmpty()) return slot;
        }
        return held;
    }

    private static int freeStorageSlot(PlayerInventory inventory) {
        for (int slot = 0; slot < STORAGE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack == null || stack.getType().isAir()) return slot;
        }
        return -1;
    }
}
