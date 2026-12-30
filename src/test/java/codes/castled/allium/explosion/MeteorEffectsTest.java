package codes.castled.allium.explosion;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.util.Transformation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MeteorEffectsTest {
    private final List<BlockDisplay> displays = new ArrayList<>();
    private final World world = mock(World.class);
    private final Location center = new Location(world, 15.5, 64.5, 15.5);

    MeteorEffectsTest() {
        when(world.spawn(eq(center), eq(BlockDisplay.class))).thenAnswer(call -> {
            BlockDisplay display = mock(BlockDisplay.class);
            displays.add(display);
            return display;
        });
    }

    @ParameterizedTest
    @EnumSource(MeteorType.class)
    void visualsStayInOneChunkAndLeaveNoEntities(MeteorType type) {
        BlockData dirt = mock(BlockData.class);
        EnumSet<Material> materials = EnumSet.noneOf(Material.class);
        try (var bukkit = mockStatic(Bukkit.class); var effects = new MeteorEffects(center, type, 10)) {
            bukkit.when(() -> Bukkit.createBlockData(any(Material.class))).thenAnswer(call -> {
                materials.add(call.getArgument(0));
                return dirt;
            });
            effects.warn(20);
            assertTrue(displays.isEmpty());
            for (int tick = 0; tick < 40; tick++) effects.descend(tick, 40);
            assertEquals(19, displays.size());
            var poses = ArgumentCaptor.forClass(Transformation.class);
            verify(displays.get(0), atLeast(2)).setTransformation(poses.capture());
            assertTrue(poses.getAllValues().get(0).getTranslation().y > 50);
            assertTrue(poses.getValue().getTranslation().y < 4);

            materials.clear();
            effects.impact(Collections.nCopies(500, dirt));
            displays.subList(0, 19).forEach(display -> verify(display).remove());
            for (int tick = 0; tick < 80; tick++) effects.aftermath(tick, 80);
            assertTrue(displays.size() <= 19 + 64, "debris and crater have a bounded display budget");
            assertTrue(materials.contains(switch (type) {
                case FIRE -> Material.MAGMA_BLOCK;
                case ICE -> Material.BLUE_ICE;
                case VOID -> Material.BLACK_CONCRETE;
            }));
            verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
        }
        for (BlockDisplay display : displays) {
            verify(display).setPersistent(false);
            verify(display).setGravity(false);
            verify(display).remove();
            verify(display, never()).teleport(any(Location.class));
        }
    }

    @Test
    void interruptedFlightCanBeClosedTwice() {
        try (var bukkit = mockStatic(Bukkit.class)) {
            BlockData data = mock(BlockData.class);
            bukkit.when(() -> Bukkit.createBlockData(any(Material.class))).thenReturn(data);
            MeteorEffects effects = new MeteorEffects(center, MeteorType.FIRE, 3);
            effects.descend(0, 40);
            effects.close();
            effects.close();
            displays.forEach(display -> verify(display).remove());
        }
    }
}
