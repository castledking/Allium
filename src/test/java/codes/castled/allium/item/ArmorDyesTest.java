package codes.castled.allium.item;

import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ArmorDyesTest {
    @Test
    void acceptsVanillaNamesHexAndRgbAndRejectsInvalidColors() {
        assertEquals(DyeColor.LIGHT_GRAY.getColor(), ArmorDyes.parse("light-grey").color());
        Color gold = Color.fromRGB(0xFCD05C);
        for (String input : new String[]{"#FCD05C", "FCD05C", "&#FCD05C", "<#FCD05C>", "252,208,92"}) {
            assertEquals(gold, ArmorDyes.parse(input).color(), input);
        }
        for (String input : new String[]{"256,0,0", "-1,2,3", "#red", "#FCD05", "nonsense"}) {
            assertNull(ArmorDyes.parse(input), input);
        }
    }

    @Test
    void paletteReactsToTheClockBiomeAndHealthRatio() {
        assertNotEquals(ArmorDyes.rainbow(0), ArmorDyes.rainbow(500));
        assertEquals(ArmorDyes.rainbow(0), ArmorDyes.rainbow(6000));
        assertNotEquals(ArmorDyes.daylight(6000), ArmorDyes.daylight(18000));
        assertEquals(ArmorDyes.daylight(6000), ArmorDyes.daylight(30000));
        assertNotEquals(ArmorDyes.biome("desert"), ArmorDyes.biome("frozen_ocean"));
        assertNotEquals(ArmorDyes.biome("forest"), ArmorDyes.biome("plains"));
        assertEquals(ArmorDyes.health(5, 20), ArmorDyes.health(10, 40));
        assertNotEquals(ArmorDyes.health(5, 20), ArmorDyes.health(20, 20));
    }

    @Test
    void paintsAllWornLeatherWhenTheMainHandHasNoArmor() {
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        armor(inventory, EquipmentSlot.HAND, Material.STONE);
        ItemStack helmet = armor(inventory, EquipmentSlot.HEAD, Material.LEATHER_HELMET);
        ItemStack boots = armor(inventory, EquipmentSlot.FEET, Material.LEATHER_BOOTS);
        armor(inventory, EquipmentSlot.CHEST, Material.IRON_CHESTPLATE);

        var change = new ArmorDyes(null).apply(player, ArmorDyes.parse("random"));
        assertEquals(List.of(Material.LEATHER_HELMET, Material.LEATHER_BOOTS), change.materials());
        Color selected = ArmorDyes.parse(change.style()).color();
        verify((LeatherArmorMeta) helmet.getItemMeta()).setColor(selected);
        verify((LeatherArmorMeta) boots.getItemMeta()).setColor(selected);
        verify(inventory).setItem(EquipmentSlot.HEAD, helmet);
        verify(inventory).setItem(EquipmentSlot.FEET, boots);
        verify(inventory, never()).setItem(eq(EquipmentSlot.CHEST), any());
    }

    @Test
    void heldLeatherStillTakesPriorityOverWornArmor() {
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        ItemStack held = armor(inventory, EquipmentSlot.HAND, Material.LEATHER_LEGGINGS);
        armor(inventory, EquipmentSlot.HEAD, Material.LEATHER_HELMET);

        var change = new ArmorDyes(null).apply(player, ArmorDyes.parse("blue"));
        assertEquals(List.of(Material.LEATHER_LEGGINGS), change.materials());
        verify(inventory).setItem(EquipmentSlot.HAND, held);
        verify(inventory, never()).setItem(eq(EquipmentSlot.HEAD), any());
    }

    @Test
    void animatedHelmetUpdatesInPlaceAndClearRemovesTheMarker() {
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack armor = mock(ItemStack.class);
        LeatherArmorMeta meta = mock(LeatherArmorMeta.class);
        PersistentDataContainer tags = mock(PersistentDataContainer.class);
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getItem(EquipmentSlot.HEAD)).thenReturn(armor);
        when(armor.getType()).thenReturn(Material.LEATHER_HELMET);
        when(armor.getItemMeta()).thenReturn(meta);
        when(armor.setItemMeta(meta)).thenReturn(true);
        when(meta.getColor()).thenReturn(ArmorDyes.rainbow(0));
        when(meta.getPersistentDataContainer()).thenReturn(tags);
        when(tags.has(ArmorDyes.MODE_KEY, PersistentDataType.STRING)).thenReturn(true);
        when(tags.get(ArmorDyes.MODE_KEY, PersistentDataType.STRING)).thenReturn("rainbow");

        ArmorDyes service = new ArmorDyes(null);
        service.update(player, 0, true);
        verify(inventory, never()).setItem(EquipmentSlot.HEAD, armor);
        service.update(player, 100, false);
        verify(meta).setColor(ArmorDyes.rainbow(100));
        verify(inventory).setItem(EquipmentSlot.HEAD, armor);

        assertTrue(ArmorDyes.paint(armor, meta, ArmorDyes.Mode.CLEAR, null));
        verify(tags).remove(ArmorDyes.MODE_KEY);
        verify(meta).setColor(null);
    }

    @Test
    void updateSkipsWhileAnItemIsOnTheCursor() {
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack armor = mock(ItemStack.class);
        LeatherArmorMeta meta = mock(LeatherArmorMeta.class);
        PersistentDataContainer tags = mock(PersistentDataContainer.class);
        when(player.getInventory()).thenReturn(inventory);
        when(player.getItemOnCursor()).thenReturn(new ItemStack(Material.DIAMOND));
        when(inventory.getItem(EquipmentSlot.HEAD)).thenReturn(armor);
        when(armor.getType()).thenReturn(Material.LEATHER_HELMET);
        when(armor.getItemMeta()).thenReturn(meta);
        when(armor.setItemMeta(meta)).thenReturn(true);
        when(meta.getColor()).thenReturn(ArmorDyes.rainbow(0));
        when(meta.getPersistentDataContainer()).thenReturn(tags);
        when(tags.has(ArmorDyes.MODE_KEY, PersistentDataType.STRING)).thenReturn(true);
        when(tags.get(ArmorDyes.MODE_KEY, PersistentDataType.STRING)).thenReturn("rainbow");

        new ArmorDyes(null).update(player, 100, false);

        verify(meta, never()).setColor(any());
        verify(inventory, never()).setItem(eq(EquipmentSlot.HEAD), any());
    }

    @Test
    void updateDoesNotWriteBackWhenTheSlotWasEmptied() {
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack armor = mock(ItemStack.class);
        LeatherArmorMeta meta = mock(LeatherArmorMeta.class);
        PersistentDataContainer tags = mock(PersistentDataContainer.class);
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getItem(EquipmentSlot.HEAD)).thenReturn(armor, null);
        when(armor.getType()).thenReturn(Material.LEATHER_HELMET);
        when(armor.getItemMeta()).thenReturn(meta);
        when(armor.setItemMeta(meta)).thenReturn(true);
        when(meta.getColor()).thenReturn(ArmorDyes.rainbow(0));
        when(meta.getPersistentDataContainer()).thenReturn(tags);
        when(tags.has(ArmorDyes.MODE_KEY, PersistentDataType.STRING)).thenReturn(true);
        when(tags.get(ArmorDyes.MODE_KEY, PersistentDataType.STRING)).thenReturn("rainbow");

        new ArmorDyes(null).update(player, 100, false);

        verify(inventory, never()).setItem(eq(EquipmentSlot.HEAD), any());
    }

    private static ItemStack armor(PlayerInventory inventory, EquipmentSlot slot, Material material) {
        ItemStack item = mock(ItemStack.class);
        LeatherArmorMeta meta = mock(LeatherArmorMeta.class);
        PersistentDataContainer tags = mock(PersistentDataContainer.class);
        when(inventory.getItem(slot)).thenReturn(item);
        when(item.getType()).thenReturn(material);
        when(item.getItemMeta()).thenReturn(meta);
        when(item.setItemMeta(meta)).thenReturn(true);
        when(meta.getPersistentDataContainer()).thenReturn(tags);
        return item;
    }
}
