package codes.castled.crops;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class PickSlotsTest {
    /** A 36-slot inventory backed by an array, with a held slot. */
    private static final class Inv {
        final ItemStack[] items = new ItemStack[36];
        int held;
        final PlayerInventory mock = mock(PlayerInventory.class);

        Inv() {
            when(mock.getItem(anyInt())).thenAnswer(call -> items[(int) call.getArgument(0)]);
            doAnswer(call -> {
                items[(int) call.getArgument(0)] = call.getArgument(1);
                return null;
            }).when(mock).setItem(anyInt(), any());
            when(mock.getHeldItemSlot()).thenAnswer(call -> held);
            doAnswer(call -> {
                held = call.getArgument(0);
                return null;
            }).when(mock).setHeldItemSlot(anyInt());
        }
    }

    private static ItemStack item(String name) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.PAPER);
        when(stack.getEnchantments()).thenReturn(Map.of());
        when(stack.toString()).thenReturn(name);
        return stack;
    }

    @Test
    void selectsSeedsAlreadyOnTheHotbar() {
        Inv inv = new Inv();
        ItemStack seeds = item("seeds");
        inv.items[4] = seeds;
        assertTrue(PickSlots.pick(inv.mock, false, stack -> stack == seeds, () -> fail("no new item")));
        assertEquals(4, inv.held);
        assertSame(seeds, inv.items[4]);
    }

    @Test
    void swapsSeedsFromStorageIntoTheFirstEmptyHotbarSlot() {
        Inv inv = new Inv();
        ItemStack seeds = item("seeds"), sword = item("sword");
        inv.held = 2;
        for (int slot = 0; slot < 9; slot++) inv.items[slot] = slot == 5 ? null : item("filler" + slot);
        inv.items[2] = sword;
        inv.items[20] = seeds;
        assertTrue(PickSlots.pick(inv.mock, false, stack -> stack == seeds, () -> fail("no new item")));
        assertEquals(5, inv.held);
        assertSame(seeds, inv.items[5]);
        assertNull(inv.items[20]);
        assertSame(sword, inv.items[2]);
    }

    @Test
    void survivalWithoutSeedsChangesNothing() {
        Inv inv = new Inv();
        inv.held = 3;
        assertFalse(PickSlots.pick(inv.mock, false, stack -> false, () -> fail("no new item")));
        assertEquals(3, inv.held);
    }

    @Test
    void creativeAddsSeedsAndKeepsTheReplacedItem() {
        Inv inv = new Inv();
        for (int slot = 0; slot < 9; slot++) inv.items[slot] = item("filler" + slot);
        ItemStack held = inv.items[0];
        ItemStack seeds = item("seeds");
        assertTrue(PickSlots.pick(inv.mock, true, stack -> false, () -> seeds));
        assertEquals(0, inv.held);
        assertSame(seeds, inv.items[0]);
        assertSame(held, inv.items[9]);
    }
}
