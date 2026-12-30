package codes.castled.allium.sign;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Rotatable;
import org.bukkit.block.data.type.HangingSign;
import org.bukkit.block.data.type.Sign;
import org.bukkit.block.data.type.WallHangingSign;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.block.sign.Side;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.util.Vector;

import java.lang.reflect.Method;

/** Project a block click onto the rendered text plane. A sign's selection box can be much thicker. */
final class SignLineHit {
    private SignLineHit() {}

    private static final Method CLICKED_POSITION = clickedPositionMethod();
    private static final double ROTATION_STEP = Math.PI / 8;

    private static Method clickedPositionMethod() {
        try {
            return PlayerInteractEvent.class.getMethod("getClickedPosition");
        } catch (NoSuchMethodException unavailable) {
            return null; // Early 1.20 only exposes the block face.
        }
    }

    /** One-based line number from the top, or zero for a miss, post, chain or edge. */
    static int line(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block == null || event.getAction() != Action.RIGHT_CLICK_BLOCK) return 0;
        BlockData data = block.getBlockData();
        if (!(data instanceof Sign || data instanceof WallSign || data instanceof HangingSign || data instanceof WallHangingSign))
            return 0;
        Board board = board(data);
        if (board == null) return 0;
        Location eye = event.getPlayer().getEyeLocation();
        Vector origin = eye.toVector().subtract(new Vector(block.getX(), block.getY(), block.getZ()));
        Vector ray = null;
        if (CLICKED_POSITION != null) {
            try {
                Vector point = (Vector) CLICKED_POSITION.invoke(event);
                if (point != null) ray = point.clone().subtract(origin);
            } catch (ReflectiveOperationException ignored) {
                // Use the player's look direction as on early 1.20.
            }
        }
        if (ray == null || ray.lengthSquared() < 1e-12) ray = eye.getDirection();
        return board.line(origin, ray);
    }

    /** Eye coordinates relative to the block's minimum corner, as used for the click ray. */
    static Side facing(BlockData data, Vector localEye) {
        Board board = board(data);
        return board == null || board.depth(localEye) >= -1e-9 ? Side.FRONT : Side.BACK;
    }

    private static Board board(BlockData data) {
        BlockFace face = data instanceof Directional d ? d.getFacing() : data instanceof Rotatable r ? r.getRotation() : null;
        if (face == null || face == BlockFace.SELF || face.getModY() != 0) return null;
        // Bukkit approximates half-cardinals with integer vectors (e.g. 1:2). The model rotates in 16 exact steps.
        double angle = Math.rint(Math.atan2(face.getModX(), face.getModZ()) / ROTATION_STEP) * ROTATION_STEP;
        return new Board(Math.sin(angle), Math.cos(angle), data instanceof WallSign,
                data instanceof HangingSign || data instanceof WallHangingSign);
    }

    private record Board(double nx, double nz, boolean wall, boolean hanging) {
        double depth(Vector eye) {
            // Only a plain wall sign sits against the supporting block. Wall-hanging signs are centered.
            return (eye.getX() - .5) * nx + (eye.getZ() - .5) * nz + (wall ? 7.0 / 16 : 0);
        }

        int line(Vector eye, Vector ray) {
            double from = depth(eye);
            double along = ray.getX() * nx + ray.getZ() * nz;
            double offset = hanging ? .073 : .046666667;
            if (Math.abs(from) <= offset || along * from >= 0) return 0;
            double t = (Math.copySign(offset, from) - from) / along;
            double x = eye.getX() - .5 + ray.getX() * t;
            double z = eye.getZ() - .5 + ray.getZ() * t;
            if (Math.abs(x * nz - z * nx) > (hanging ? 7.0 / 16 : .5)) return 0;

            // Vanilla centers four lines on this Y. Plain signs use 10 pixels at scale 2/3,
            // hanging signs use 9 at scale 0.9. The text renderer has 64 pixels per block.
            double center = hanging ? 15.0 / 16 - 5.0 / 16 - .32 : .5 + 1.0 / 3 - (wall ? 5.0 / 16 : 0);
            double pitch = hanging ? 9 * .9 / 64 : 10.0 / 96;
            double row = 2 + (center - (eye.getY() + ray.getY() * t)) / pitch;
            return row >= 0 && row < 4 ? 1 + (int) row : 0;
        }
    }
}
