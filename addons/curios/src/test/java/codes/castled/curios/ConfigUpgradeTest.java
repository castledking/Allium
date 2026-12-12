package codes.castled.curios;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ConfigUpgradeTest {

    private static YamlConfiguration bundled() throws Exception {
        try (var in = ConfigUpgradeTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    /** A file as builds before version 2 wrote it: no version, card-menu or resource-pack, textures off. */
    private static YamlConfiguration versionOne() throws Exception {
        YamlConfiguration old = YamlConfiguration.loadConfiguration(new java.io.StringReader(bundled().saveToString()));
        old.set("config-version", null);
        old.set("card-menu", null);
        old.set("resource-pack", null);
        old.set("textured-menu", false);
        old.set("frames.red", "custom.permission");
        old.setDefaults(bundled());
        return old;
    }

    @Test
    void bundledConfigIsCurrent() throws Exception {
        YamlConfiguration config = bundled();
        config.setDefaults(bundled());
        assertEquals(ConfigUpgrade.VERSION, config.getInt("config-version"));
        assertFalse(ConfigUpgrade.apply(config));
    }

    @Test
    void versionOneGainsItsMissingSectionsAndTexturesWithoutLosingEdits() throws Exception {
        YamlConfiguration config = versionOne();
        // Before the upgrade Bukkit hands CardRules an empty section, not the jar's mob colours.
        assertTrue(config.getConfigurationSection("card-menu").getKeys(false).isEmpty());

        assertTrue(ConfigUpgrade.apply(config));

        YamlConfiguration saved = YamlConfiguration.loadConfiguration(new java.io.StringReader(config.saveToString()));
        assertEquals(ConfigUpgrade.VERSION, saved.getInt("config-version"));
        assertTrue(saved.getBoolean("textured-menu"));
        assertEquals("allium", saved.getString("resource-pack.delivery"));
        assertEquals("gold", saved.getString("card-menu.mob-colours.fox"));
        assertEquals(8, saved.getConfigurationSection("card-menu.quality-bands").getKeys(false).size());
        assertEquals("custom.permission", saved.getString("frames.red"));
        assertEquals("gold", new CardRules(saved).mobColour("fox"));
        assertFalse(ConfigUpgrade.apply(saved));
    }

    @Test
    void aCurrentConfigKeepsTexturesOff() throws Exception {
        YamlConfiguration config = bundled();
        config.set("textured-menu", false);
        config.setDefaults(bundled());
        assertFalse(ConfigUpgrade.apply(config));
        assertFalse(config.getBoolean("textured-menu"));
    }

    @Test
    void versionFourRemovesTheExtraCardSlotAndKeepsOtherSlots() throws Exception {
        YamlConfiguration config = bundled();
        config.set("config-version", 4);
        config.set("slots.card", 2);
        assertTrue(ConfigUpgrade.apply(config));
        assertEquals(1, config.getInt("slots.card"));
        assertEquals(2, config.getInt("slots.ring"));
        assertEquals(7, new Catalog(config).slots.size());
        config.set("slots.card", 3);
        assertEquals(1L, new Catalog(config).slots.stream().filter(slot -> slot.type().equals("card")).count());
        config.set("slots.card", 0);
        assertEquals(6, new Catalog(config).slots.size());
    }

    @Test
    void versionTwoUpgradesRelicAbilitiesAndAttributesWithoutFlippingTexturedMenu() throws Exception {
        YamlConfiguration v2 = YamlConfiguration.loadConfiguration(new java.io.StringReader(bundled().saveToString()));
        v2.set("config-version", 2);
        v2.set("textured-menu", false);
        v2.set("items.evokers_mantle.abilities", null);
        v2.set("items.evokers_mantle.attributes", null);
        v2.set("items.evokers_mantle.effects", null);
        v2.set("items.strider_hide_girdle.abilities", null);
        v2.set("items.chorus_buckle.abilities", null);
        v2.setDefaults(bundled());

        assertTrue(ConfigUpgrade.apply(v2));
        assertEquals(ConfigUpgrade.VERSION, v2.getInt("config-version"));
        assertFalse(v2.getBoolean("textured-menu"), "v2->v3 upgrade must preserve textured-menu: false");
        assertEquals(java.util.List.of("summon_vex"), v2.getStringList("items.evokers_mantle.abilities"));
        assertEquals(java.util.List.of("lava_walker"), v2.getStringList("items.strider_hide_girdle.abilities"));
        assertEquals(java.util.List.of("chorus_blink"), v2.getStringList("items.chorus_buckle.abilities"));
        assertEquals(1, v2.getMapList("items.evokers_mantle.attributes").size());
        assertEquals(600, v2.getInt("items.evokers_mantle.effects.cooldown-ticks"));
        assertFalse(ConfigUpgrade.apply(v2));
    }

    @Test
    void versionThreeRestoresTheLegacyHeartWithItsRaidDropAndOriginalStats() throws Exception {
        var v3 = bundled();
        v3.set("config-version", 3);
        v3.set("items.heart_of_village", null);
        v3.setDefaults(bundled());
        assertTrue(ConfigUpgrade.apply(v3));

        var saved = YamlConfiguration.loadConfiguration(new java.io.StringReader(v3.saveToString()));
        var heart = new Catalog(saved).entries.get("heart_of_village");
        assertEquals("antiquities:heart_of_village", heart.legacyRelic());
        assertEquals("RAVAGER", heart.dropMob());
        assertEquals(Catalog.DropCondition.RAID, heart.dropCondition());
        assertEquals(java.util.Set.of(Catalog.Ability.GOLEM_KNOCKBACK_IMMUNITY), heart.abilities());
        assertEquals(java.util.List.of(4.0, 0.4, -0.02),
                heart.attributes().stream().map(Catalog.AttributeBonus::amount).toList());
        assertFalse(ConfigUpgrade.apply(saved));
    }

    @Test
    void cardTitlesKeepLegacyColoursEvenWithoutAConfiguredSection() {
        CardRules rules = new CardRules(new YamlConfiguration());
        assertEquals("gold", rules.mobColour("fox"));
        assertEquals("dark_gray", rules.mobColour("wither_skeleton"));
        assertEquals(36, CardRules.LEGACY_MOB_COLOURS.size());
        assertEquals("white", rules.mobColour("warden"));
    }
}
