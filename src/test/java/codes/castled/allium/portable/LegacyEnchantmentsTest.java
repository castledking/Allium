package codes.castled.allium.portable;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyEnchantmentsTest {

    @Test
    void oldBukkitNamesAndEssentialsAliasesBecomeRegistryKeys() {
        assertEquals("sharpness", LegacyEnchantments.modern("damage_all"));
        assertEquals("sharpness", LegacyEnchantments.modern("DAMAGE_ALL"));
        assertEquals("unbreaking", LegacyEnchantments.modern("durability"));
        assertEquals("efficiency", LegacyEnchantments.modern("dig_speed"));
        assertEquals("aqua_affinity", LegacyEnchantments.modern("water_worker"));
        assertEquals("protection", LegacyEnchantments.modern("protection_environmental"));
        assertEquals("feather_falling", LegacyEnchantments.modern("protection_fall"));
        assertEquals("luck_of_the_sea", LegacyEnchantments.modern("luck"));
        assertEquals("sharpness", LegacyEnchantments.modern("sharp"));
        assertEquals("fire_protection", LegacyEnchantments.modern("fireprot"));
        assertEquals("fire_aspect", LegacyEnchantments.modern("fire"));
    }

    @Test
    void registryKeysAndUnknownNamesPassThrough() {
        assertEquals("sharpness", LegacyEnchantments.modern("sharpness"));
        assertEquals("fire_aspect", LegacyEnchantments.modern("fire_aspect"));
        assertEquals("keen", LegacyEnchantments.modern("Keen"));
        assertTrue(LegacyEnchantments.keys("sharpness").isEmpty());
        assertTrue(LegacyEnchantments.keys("keen").isEmpty());
    }

    @Test
    void sweepingEdgeAlsoTriesItsKeyFromBefore1205() {
        assertEquals(List.of("sweeping_edge", "sweeping"), LegacyEnchantments.keys("sweepingedge"));
        assertEquals(List.of("sweeping_edge", "sweeping"), LegacyEnchantments.keys("sweeping"));
        assertEquals("minecraft:sweeping", LegacyEnchantments.before1205("minecraft:sweeping_edge"));
        assertEquals("minecraft:sharpness", LegacyEnchantments.before1205("minecraft:sharpness"));
    }
}
