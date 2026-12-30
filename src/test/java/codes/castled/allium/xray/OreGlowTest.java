package codes.castled.allium.xray;

import codes.castled.allium.PluginStart;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OreGlowTest {
    @Test
    void colorsFollowTheOre() {
        assertEquals(Color.AQUA, OreGlow.colorFor(Material.DIAMOND_ORE));
        assertEquals(Color.GREEN, OreGlow.colorFor(Material.DEEPSLATE_EMERALD_ORE));
        assertEquals(Color.BLUE, OreGlow.colorFor(Material.LAPIS_ORE));
        assertEquals(Color.RED, OreGlow.colorFor(Material.REDSTONE_ORE));
        assertEquals(Color.YELLOW, OreGlow.colorFor(Material.GOLD_ORE));
        assertEquals(Color.ORANGE, OreGlow.colorFor(Material.COPPER_ORE));
        assertEquals(Color.GRAY, OreGlow.colorFor(Material.COAL_ORE));
        assertEquals(Color.WHITE, OreGlow.colorFor(Material.IRON_ORE));
        assertEquals(Color.fromRGB(0xFF6400), OreGlow.colorFor(Material.ANCIENT_DEBRIS));
        assertEquals(Color.YELLOW, OreGlow.colorFor(Material.STONE));
    }

    @Test
    void bundledSettingsCarryTheGlowLimits() {
        XraySettings settings = bundledSettings();
        assertEquals(32, settings.glowRadius());
        assertEquals(512, settings.glowMaxBlocks());
    }

    @Test
    void toggleTracksStateOnlyWhileSpectating() {
        PluginStart plugin = mock(PluginStart.class);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Alex");
        when(player.isOnline()).thenReturn(true);
        when(player.getGameMode()).thenReturn(GameMode.SPECTATOR);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, 0, 0, 0));

        var glow = new OreGlow(plugin, OreGlowTest::bundledSettings);
        assertFalse(glow.enabled(player));
        assertTrue(glow.toggle(player, null));
        assertTrue(glow.enabled(player));
        assertTrue(glow.toggle(player, true), "enabling again stays on");
        assertTrue(glow.enabled(player));
        assertFalse(glow.toggle(player, null));
        assertFalse(glow.enabled(player));
        assertFalse(glow.toggle(player, false));

        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        glow.toggle(player, true);
        assertFalse(glow.enabled(player), "leaving spectator drops the outlines on the next refresh");
        glow.close();
    }

    @Test
    void swapHandsTogglesOnlyForSpectatingStaff() {
        PluginStart plugin = mock(PluginStart.class);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Alex");
        when(player.isOnline()).thenReturn(true);
        when(player.getGameMode()).thenReturn(GameMode.SPECTATOR);
        when(player.hasPermission(OreGlow.PERMISSION)).thenReturn(true);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, 0, 0, 0));
        PlayerSwapHandItemsEvent event = mock(PlayerSwapHandItemsEvent.class);
        when(event.getPlayer()).thenReturn(player);

        var toggled = new java.util.concurrent.atomic.AtomicInteger();
        var glow = new OreGlow(plugin, OreGlowTest::bundledSettings, p -> toggled.incrementAndGet());
        glow.swapHands(event);
        assertEquals(1, toggled.get());
        glow.swapHands(event);
        assertEquals(2, toggled.get());

        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        glow.swapHands(event);
        assertEquals(2, toggled.get(), "outside spectator the key does nothing");
        when(player.getGameMode()).thenReturn(GameMode.SPECTATOR);
        when(player.hasPermission(OreGlow.PERMISSION)).thenReturn(false);
        glow.swapHands(event);
        assertEquals(2, toggled.get(), "without the glow permission the key does nothing");
        glow.close();
    }

    private static XraySettings bundledSettings() {
        var in = OreGlowTest.class.getResourceAsStream("/modules/xray.yml");
        assertNotNull(in);
        return XraySettings.read(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
    }
}
