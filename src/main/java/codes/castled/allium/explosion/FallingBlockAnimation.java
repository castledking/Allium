package codes.castled.allium.explosion;

import org.bukkit.Location;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;

/**
 * Each wave travels down a curved path to the exact cells the journal will restore. Using
 * displays keeps gravity, item drops and block placement entirely out of the animation.
 * All entities stay in the centre chunk, even when the visible blocks cross a region boundary.
 */
final class FallingBlockAnimation implements AutoCloseable {
    private static final int FLIGHT = 12;
    private static final int STEP = 3;
    private final Location center;
    private final Semaphore slots;
    private final ArrayDeque<Wave> waves = new ArrayDeque<>();
    private int tick;
    private int launched;
    private int landed;

    private record Flight(BlockDisplay display, CapturedBlock block) {}
    private record Wave(int start, int end, List<Flight> flights) {}

    FallingBlockAnimation(Location center, Semaphore slots) {
        this.center = center;
        this.slots = slots;
    }

    /** How many entries may now be restored, including those skipped under high entity load. */
    int advance(List<CapturedBlock> blocks, int count) {
        tick++;
        while (!waves.isEmpty() && tick - waves.peek().start >= FLIGHT + 1) {
            Wave wave = waves.remove();
            landed = wave.end;
            remove(wave);
        }
        for (Wave wave : waves) {
            int age = tick - wave.start - 1;
            if (age % STEP != 0) continue;
            for (Flight flight : wave.flights) {
                flight.display.setInterpolationDelay(0);
                flight.display.setInterpolationDuration(STEP);
                flight.display.setTransformation(pose(flight.block, (age + STEP) / (float) FLIGHT));
            }
        }
        if (count > 0 && launched < blocks.size()) {
            int end = Math.min(blocks.size(), launched + count);
            List<Flight> flights = new ArrayList<>();
            waves.add(new Wave(tick, end, flights));
            // A high configured restore rate must not turn into thousands of entities.
            int stride = Math.max(1, (end - launched + 7) / 8);
            for (int i = launched; i < end; i += stride) {
                CapturedBlock block = blocks.get(i);
                if (block.live() == null || !slots.tryAcquire()) break;
                BlockDisplay display;
                try {
                    display = center.getWorld().spawn(center, BlockDisplay.class);
                } catch (RuntimeException | LinkageError failed) {
                    slots.release();
                    throw failed;
                }
                flights.add(new Flight(display, block));
                display.setPersistent(false);
                display.setGravity(false);
                display.setBlock(block.live().getBlockData());
                display.setTransformation(pose(block, 0));
            }
            launched = end;
        }
        return landed;
    }

    private Transformation pose(CapturedBlock block, float t) {
        double dx = block.x() + 0.5 - center.getX();
        double dz = block.z() + 0.5 - center.getZ();
        double angle = (1 - t) * 1.35;
        double cos = Math.cos(angle), sin = Math.sin(angle);
        float scale = 0.55f + 0.45f * t;
        float y = (float) (block.y() + 0.5 - center.getY());
        Vector3f offset = new Vector3f((float) (dx * cos - dz * sin),
                y + (4.5f + Math.max(0, -y)) * (1 - t * t), (float) (dx * sin + dz * cos));
        offset.sub(scale / 2, scale / 2, scale / 2);
        return new Transformation(offset, new Quaternionf(), new Vector3f(scale), new Quaternionf());
    }

    private void remove(Wave wave) {
        for (Flight flight : wave.flights) {
            try {
                flight.display.remove();
            } finally {
                slots.release();
            }
        }
    }

    @Override
    public void close() {
        while (!waves.isEmpty()) remove(waves.remove());
    }
}
