package codes.castled.allium.legacy;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyRequestLandingTest {
    private final World world = mock(World.class);
    private final WorldBorder border = mock(WorldBorder.class);
    private final Map<Integer, Block> terrain = new HashMap<>();
    private final Location anchor = new Location(world, -4.5, 185.75, 6.625, 44, -25);

    @BeforeEach
    void setup() {
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any(Location.class))).thenReturn(true);
        Block air = mock(Block.class);
        when(air.getType()).thenReturn(Material.AIR);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            int y = call.getArgument(1);
            assertTrue(y >= -64 && y < 320);
            return terrain.getOrDefault(y, air);
        });
    }

    private void layer(int y, Material type) {
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(type);
        terrain.put(y, block);
    }

    @Test void firstFloorBelowCanBeUndergroundAndBelowZero() {
        layer(219, Material.STONE);
        layer(-9, Material.STONE);
        layer(-18, Material.STONE);
        Location landing = LegacyTeleportSafety.requestLanding(anchor);
        assertEquals(new Location(world, -4.5, -8, 6.625, 44, -25), landing);
        assertEquals(185.75, anchor.getY());
        verify(world, never()).getHighestBlockYAt(anyInt(), anyInt());
    }

    @Test void anchoredOnTerrainOrSlabKeepsTheExactLocation() {
        layer(64, Material.STONE);
        anchor.setY(65);
        assertEquals(anchor, LegacyTeleportSafety.requestLanding(anchor));
        layer(64, Material.OAK_SLAB);
        anchor.setY(64.5);
        assertEquals(anchor, LegacyTeleportSafety.requestLanding(anchor));
    }

    @Test void voidHazardsAndUnsupportedFloorsAreRefusedWithoutTunneling() {
        assertNull(LegacyTeleportSafety.requestLanding(anchor));
        layer(62, Material.STONE);
        for (Material unsafe : new Material[]{Material.MAGMA_BLOCK, Material.LAVA, Material.CACTUS,
                Material.FIRE, Material.POWDER_SNOW, Material.OAK_FENCE_GATE, Material.SAND}) {
            layer(72, unsafe);
            assertNull(LegacyTeleportSafety.requestLanding(anchor), unsafe.name());
        }
        layer(71, Material.STONE);
        assertEquals(73, LegacyTeleportSafety.requestLanding(anchor).getY());
        when(border.isInside(any(Location.class))).thenReturn(false);
        assertNull(LegacyTeleportSafety.requestLanding(anchor));
    }

    @Test void rejectsLowCeilingsAndHandlesFlightAboveBuildLimit() {
        layer(62, Material.STONE);
        layer(64, Material.STONE);
        anchor.setY(63);
        assertNull(LegacyTeleportSafety.requestLanding(anchor));
        anchor.setY(800);
        assertEquals(65, LegacyTeleportSafety.requestLanding(anchor).getY());
    }

    @Test void bothRequestDirectionsMoveOnlyTheTravelerAndClearTheirFall() {
        layer(62, Material.STONE);
        for (boolean here : new boolean[]{false, true}) {
            Player mover = mock(Player.class), host = mock(Player.class);
            when(host.getLocation()).thenReturn(anchor);
            when(mover.getVelocity()).thenReturn(new Vector(0.1, -2, 0.2));
            when(mover.teleport(any(Location.class))).thenReturn(true);
            assertTrue(LegacyTeleportSafety.moveRequest(here ? host : mover, here ? mover : host,
                    here, mock(LegacyMessageManager.class)));
            verify(mover).teleport(new Location(world, -4.5, 63, 6.625, 44, -25));
            verify(mover).setFallDistance(0);
            verify(mover).setVelocity(new Vector());
            verify(host, never()).teleport(any(Location.class));
        }
    }

    @Test void cancellationOrMissingGroundLeavesMovementUntouched() {
        Player traveler = mock(Player.class), host = mock(Player.class);
        LegacyMessageManager messages = mock(LegacyMessageManager.class);
        when(host.getLocation()).thenReturn(anchor);
        assertFalse(LegacyTeleportSafety.moveRequest(traveler, host, false, messages));
        verify(traveler, never()).teleport(any(Location.class));
        layer(23, Material.STONE);
        when(traveler.teleport(any(Location.class))).thenReturn(false);
        assertFalse(LegacyTeleportSafety.moveRequest(traveler, host, false, messages));
        verify(traveler).teleport(any(Location.class));
        verify(traveler, never()).setFallDistance(anyFloat());
        verify(traveler, never()).setVelocity(any(Vector.class));
    }
}
