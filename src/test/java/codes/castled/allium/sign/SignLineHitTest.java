package codes.castled.allium.sign;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.HangingSign;
import org.bukkit.block.data.type.Sign;
import org.bukkit.block.data.type.WallHangingSign;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SignLineHitTest {
    private final Player player = mock(Player.class);
    private final Block block = mock(Block.class);
    private final PlayerInteractEvent click = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null,
            block, BlockFace.SOUTH, EquipmentSlot.HAND);

    private int aim(Vector from, Vector at) {
        when(block.getX()).thenReturn(-715);
        when(block.getY()).thenReturn(90);
        when(block.getZ()).thenReturn(130);
        Location eye = new Location(null, -715, 90, 130).add(from).setDirection(at.clone().subtract(from));
        when(player.getEyeLocation()).thenReturn(eye);
        return SignLineHit.line(click);
    }

    @Test void wallSignUsesTheBoardNextToItsSupportAndWorksAtSteepAngles() {
        var sign = mock(WallSign.class);
        when(sign.getFacing()).thenReturn(BlockFace.SOUTH);
        when(block.getBlockData()).thenReturn(sign);
        double[] centers = {.67708, .57292, .46875, .36458};
        for (int i = 0; i < centers.length; i++) {
            assertEquals(i + 1, aim(new Vector(1.2, 2.5, 1.4), new Vector(.5, centers[i], .10917)));
        }
        // Even inside this half of the block the player's eyes are in front of the wall sign.
        assertEquals(Side.FRONT, SignLineHit.facing(sign, new Vector(.25, 1, .25)));
        assertEquals(Side.BACK, SignLineHit.facing(sign, new Vector(.25, 1, -.5)));
    }

    @Test void standingSignsResolveAllSixteenRotationsFromEitherFace() {
        var sign = mock(Sign.class);
        when(block.getBlockData()).thenReturn(sign);
        BlockFace[] rotations = {BlockFace.SOUTH, BlockFace.SOUTH_SOUTH_EAST, BlockFace.SOUTH_EAST, BlockFace.EAST_SOUTH_EAST,
                BlockFace.EAST, BlockFace.EAST_NORTH_EAST, BlockFace.NORTH_EAST, BlockFace.NORTH_NORTH_EAST,
                BlockFace.NORTH, BlockFace.NORTH_NORTH_WEST, BlockFace.NORTH_WEST, BlockFace.WEST_NORTH_WEST,
                BlockFace.WEST, BlockFace.WEST_SOUTH_WEST, BlockFace.SOUTH_WEST, BlockFace.SOUTH_SOUTH_WEST};
        double[] centers = {.98958, .88542, .78125, .67708};
        for (int step = 0; step < rotations.length; step++) {
            when(sign.getRotation()).thenReturn(rotations[step]);
            double a = Math.toRadians(22.5 * step);
            double nx = Math.sin(a), nz = Math.cos(a);
            for (int side : new int[]{1, -1}) {
                Vector eye = new Vector(.5 + side * nx * .65, 2.5, .5 + side * nz * .65);
                assertEquals(side > 0 ? Side.FRONT : Side.BACK, SignLineHit.facing(sign, eye));
                for (int i = 0; i < centers.length; i++) {
                    Vector target = new Vector(.5 + side * nx * .046667 + .37 * nz, centers[i],
                            .5 + side * nz * .046667 - .37 * nx);
                    assertEquals(i + 1, aim(eye, target), rotations[step].name());
                }
            }
        }
    }

    @Test void hangingBoardsHaveWiderLineSpacingAndWallHangingSignsAreCentered() {
        var hanging = mock(HangingSign.class);
        when(hanging.getRotation()).thenReturn(BlockFace.EAST);
        var wallHanging = mock(WallHangingSign.class);
        when(wallHanging.getFacing()).thenReturn(BlockFace.EAST);
        double[] centers = {.49484, .36828, .24172, .11516};
        for (var sign : new BlockData[]{hanging, wallHanging}) {
            when(block.getBlockData()).thenReturn(sign);
            for (int i = 0; i < centers.length; i++) {
                assertEquals(i + 1, aim(new Vector(2, 1.66, .4), new Vector(.573, centers[i], .3)));
                assertEquals(i + 1, aim(new Vector(-2, -.6, .2), new Vector(.427, centers[i], .8)));
            }
            assertEquals(0, aim(new Vector(2, 1.66, .4), new Vector(.573, .8, .4))); // chain
            assertEquals(0, aim(new Vector(2, 1.66, .4), new Vector(.573, .25, .99))); // outside width
        }
    }

    @Test void missesDoNotSelectAnOuterRow() {
        var sign = mock(Sign.class);
        when(sign.getRotation()).thenReturn(BlockFace.SOUTH);
        when(block.getBlockData()).thenReturn(sign);
        Vector eye = new Vector(.5, .75, 2.5);
        assertEquals(0, aim(eye, new Vector(.5, .28, .54667))); // post
        assertEquals(0, aim(eye, new Vector(.5, 1.1, .54667)));
        assertEquals(0, aim(eye, new Vector(.5, .75, 3))); // facing away
        assertEquals(0, aim(eye, new Vector(1, .75, 2.5))); // parallel
        when(block.getBlockData()).thenReturn(mock(BlockData.class));
        assertEquals(0, aim(eye, new Vector(.5, .75, .54667)));
        assertEquals(0, SignLineHit.line(new PlayerInteractEvent(player, Action.RIGHT_CLICK_AIR, null, null, BlockFace.SELF)));
    }
}
