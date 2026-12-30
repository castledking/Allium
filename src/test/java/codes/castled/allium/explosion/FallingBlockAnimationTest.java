package codes.castled.allium.explosion;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.util.Transformation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.concurrent.Semaphore;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FallingBlockAnimationTest {
    private final World world = mock(World.class);
    private final Location center = new Location(world, 15.5, 64.5, 15.5);
    private final BlockDisplay display = mock(BlockDisplay.class);
    private final Semaphore permits = new Semaphore(1);
    private final CapturedBlock cell = new CapturedBlock(17, 60, 15, "minecraft:stone", "minecraft:stone",
            false, mock(BlockState.class), null);

    @Test
    void flightsStayAnchoredAndLandAtTheExactCellEvenWhenDisplaySlotsRunOut() {
        when(world.spawn(center, BlockDisplay.class)).thenReturn(display);
        List<CapturedBlock> blocks = List.of(cell, cell);
        try (var animation = new FallingBlockAnimation(center, permits)) {
            assertEquals(0, animation.advance(blocks, 2));
            for (int i = 0; i < 12; i++) assertEquals(0, animation.advance(blocks, 2));
            assertEquals(0, permits.availablePermits());
            verify(world).spawn(center, BlockDisplay.class);
            verify(display).setPersistent(false);
            verify(display, never()).remove();
            var poses = ArgumentCaptor.forClass(Transformation.class);
            verify(display, times(5)).setTransformation(poses.capture());
            var start = poses.getAllValues().get(0).getTranslation();
            var end = poses.getValue().getTranslation();
            assertTrue(start.y > 3 && start.z > 0);
            assertEquals(cell.x(), center.getX() + end.x);
            assertEquals(cell.y(), center.getY() + end.y);
            assertEquals(cell.z(), center.getZ() + end.z);
            assertEquals(2, animation.advance(blocks, 2));
        }
        verify(display).remove();
        assertEquals(1, permits.availablePermits());
    }

    @Test
    void interruptedFlightsFreeTheirSlots() {
        when(world.spawn(center, BlockDisplay.class)).thenReturn(display);
        try (var animation = new FallingBlockAnimation(center, permits)) {
            assertEquals(0, animation.advance(List.of(cell), 1));
        }
        verify(display).remove();
        assertEquals(1, permits.availablePermits());
    }

    @Test
    void spiralSweepsEachRingBeforeMovingOutAndKeepsAttachmentsLast() {
        record Spot(int x, int y, int z, boolean attached) implements RegenOrder.Placed {}
        var expected = List.of(new Spot(0, 64, 0, false), new Spot(0, 64, -1, false),
                new Spot(1, 64, 0, false), new Spot(0, 64, 1, false), new Spot(-1, 64, 0, false),
                new Spot(0, 64, -2, false), new Spot(0, 65, 0, false), new Spot(1, 63, 0, true));
        var mixed = new java.util.ArrayList<>(expected);
        java.util.Collections.reverse(mixed);
        assertEquals(expected, RegenOrder.spiral(mixed, .5, .5));
    }
}
