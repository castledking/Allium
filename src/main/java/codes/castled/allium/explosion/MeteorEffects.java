package codes.castled.allium.explosion;

import codes.castled.allium.tool.BukkitParticles;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * One strike's scenery. Every entity stays in the impact chunk, including during flight.
 * Interpolating local transforms keeps the debris on the same Folia region and out of physics.
 */
final class MeteorEffects implements AutoCloseable {
    private static final double TAU = 2 * Math.PI;
    private static final double GOLDEN_ANGLE = Math.PI * (3 - Math.sqrt(5));
    private static final Display.Brightness LIT = new Display.Brightness(15, 15);
    private static final int FRAME_TICKS = 2;
    // Stand the cube on one corner before stretching it into an ice crystal.
    private static final Quaternionf CRYSTAL = new Quaternionf().rotateZ(.61548f).rotateX(.7854f);

    private record Palette(Material core, Material crust, String spark, String trail, String sound) {}

    private final Location center;
    private final World world;
    private final MeteorType type;
    private final int radius;
    private final Palette palette;
    private final List<BlockDisplay> model = new ArrayList<>();
    private final List<BlockDisplay> fragments = new ArrayList<>();

    MeteorEffects(Location center, MeteorType type, int radius) {
        this.center = center.clone();
        this.center.setYaw(0);
        this.center.setPitch(0);
        this.world = center.getWorld();
        this.type = type;
        this.radius = radius;
        this.palette = switch (type) {
            case FIRE -> new Palette(Material.MAGMA_BLOCK, Material.BLACKSTONE, "flame", "smoke", "block.lava.ambient");
            case ICE -> new Palette(Material.BLUE_ICE, Material.PACKED_ICE, "snowflake", "cloud", "block.glass.break");
            case VOID -> new Palette(Material.CRYING_OBSIDIAN, Material.OBSIDIAN, "witch", "reverse_portal", "block.portal.travel");
        };
    }

    void warn(int ticksRemaining) {
        if (ticksRemaining % 20 == 0) {
            sound("block.note_block.bell", 1.3f, Math.max(.5f, 1.65f - ticksRemaining * .014f));
        }
        target(ticksRemaining);
    }

    private void target(int ticksRemaining) {
        if (ticksRemaining % 3 == 0) ring(palette.spark, radius, .65, ticksRemaining * .01, ticksRemaining % 12 == 0);
        double angle = ticksRemaining * .14;
        for (int i = 0; i < 2; i++, angle += Math.PI) {
            spray("end_rod", radius * Math.cos(angle), .8, radius * Math.sin(angle), 1, 0, 0, .01);
        }
    }

    void descend(int tick, int duration) {
        if (tick == 0) sound("entity.blaze.shoot", 2f, .55f);
        target(duration - tick);
        double time = (double) tick / duration;
        double height = altitude(time);
        if (tick % FRAME_TICKS == 0) {
            // Start at the first pose and send subsequent keyframes slightly ahead of the particles.
            double next = tick == 0 ? 0 : Math.min(1, (tick + FRAME_TICKS) / (double) duration);
            meteor(next);
        }
        double spread = .35 + radius * .075;
        spray(palette.trail, 0, height + 3, 0, 16, spread, 1.1, .06, true);
        spray(palette.spark, 0, height + 1, 0, 22, spread * 1.4, 1.4, .08, true);
        spray("firework", 0, height + 2, 0, 4, spread, 1.2, .05, true);
        if (tick % 10 == 0) sound("entity.ender_dragon.flap", .7f + (float) time, 1.4f - (float) time * .8f);
    }

    private static double altitude(double time) {
        return 56 * (1 - time * (.25 + .75 * time));
    }

    private void meteor(double time) {
        Quaternionf spin = new Quaternionf().rotateY((float) (time * 5)).rotateX((float) (time * 3));
        float side = .75f + radius * .1f;
        int index = 0;
        // A three-block cube with the eight corners knocked off.
        for (int x = -1; x <= 1; x++) {
            for (int y = -1; y <= 1; y++) {
                for (int z = -1; z <= 1; z++) {
                    if (x * y * z != 0) continue;
                    Vector3f offset = new Vector3f(x, y, z).mul(side).rotate(spin).add(0, (float) altitude(time), 0);
                    Material material = index % 3 == 1 ? palette.crust : palette.core;
                    pose(part(index++, material), offset, spin, new Vector3f(side));
                }
            }
        }
    }

    void impact(List<BlockData> debris) {
        clear(model);
        sound("entity.generic.explode", 3f, .65f);
        sound(palette.sound, 1.6f, .8f);
        spray("cloud", 0, .6, 0, 70, 1, .6, .28, true);
        spray(palette.spark, 0, .8, 0, 120, radius * .45, 1, .25, true);
        spray("firework", 0, .7, 0, 40, 1.5, .5, .4, true);
        int count = Math.min(debris.size(), Math.min(24, radius * 4));
        for (int i = 0; i < count; i++) {
            spawn(fragments, debris.get(i * debris.size() / count));
        }
        scatter(0);
    }

    void aftermath(int tick, int duration) {
        if (tick % FRAME_TICKS != 0) return;
        if (tick < 12) ring("cloud", radius * (tick + 2) / 8.0, .7, tick * .05, tick % 4 == 0);
        if (tick == 0) return; // Keep the crater display spawns off the impact tick.
        float time = Math.min(1, (tick + FRAME_TICKS) / (float) duration);
        float flight = type == MeteorType.VOID ? time / .85f : (tick + FRAME_TICKS) / (float) Math.min(32, duration);
        if (flight < 1) scatter(flight);
        else clear(fragments);

        // Emerge from the hollow, linger, then recede before the first blocks return.
        float rise = Math.min(1, Math.min(time * 2.35f, (1 - time) * 5));
        switch (type) {
            case FIRE -> lava(rise, tick);
            case ICE -> ice(rise, tick);
            case VOID -> vortex(rise, tick);
        }
    }

    private void scatter(float time) {
        float pull = type == MeteorType.VOID ? time * time : 0;
        for (int i = 0; i < fragments.size(); i++) {
            double angle = i * GOLDEN_ANGLE + pull * TAU * 1.4;
            double reach = radius * (.12 + i % 4 * .05 + time * 1.2) * (1 - pull);
            double height = .65 + 4 * time * (1 - time) * (3 + i % 7) + pull * 1.5;
            float side = (.6f + .1f * (i % 4)) * Math.min(1, 5 * (1 - time));
            Quaternionf spin = new Quaternionf().rotateY((float) angle).rotateX(time * (4 + i % 9));
            pose(fragments.get(i), polar(reach, angle, height), spin, new Vector3f(side));
        }
    }

    /** A glowing pool with a broken rim. The lava splashes are particles, so nothing can spread. */
    private void lava(float rise, int tick) {
        float step = radius / 3.5f;
        // Leave room above the glowing base for the client-side lava surface.
        float surface = .20f - radius * (1 - rise);
        int index = 0;
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                int distance = x * x + z * z;
                if (distance > 11) continue;
                boolean rim = distance >= 8;
                Material block = rim ? (index % 4 == 0 ? palette.crust : palette.core) : Material.SHROOMLIGHT;
                float lip = rim ? (float) (.45 + .45 * Math.sin(index * 5 + tick * .16)) : 0;
                Vector3f position = new Vector3f(x * step, surface - .5f + lip, z * step);
                pose(part(index++, block), position, new Quaternionf(), new Vector3f(step, 1, step));
            }
        }
        // Stagger three fountains. Each molten chunk ducks under the surface between arcs.
        for (int i = 0; i < 3; i++) {
            int age = tick + i * 8;
            float phase = age % 24 / 24f;
            double angle = (age / 24) * GOLDEN_ANGLE + i * TAU / 3;
            double lift = radius * 1.8 * phase * (1 - phase);
            Vector3f rock = polar(radius * (.3 + .38 * phase), angle, surface + lift - .6);
            pose(part(index++, palette.core), rock, new Quaternionf().rotateX(phase * 4), new Vector3f(.8f));
            spray("lava", rock.x, rock.y, rock.z, 2, .25, .1, 0);
        }
        spray("flame", 0, surface + .2, 0, 12, radius * .46, .12, .05);
        if (tick % 12 == 0) sound("block.lava.pop", 1.4f, .85f);
    }

    private void ice(float rise, int tick) {
        for (int i = 0; i < 18; i++) {
            double angle = i * GOLDEN_ANGLE;
            double distance = radius * Math.sqrt(i / 22.0);
            float height = (.5f + .18f * (i % 4)) * radius * Math.max(.01f, rise - i * .016f);
            float side = radius * .22f;
            Quaternionf tilt = new Quaternionf().rotateY((float) -angle).rotateZ(-.06f * (i % 8));
            pose(part(i, i % 3 == 0 ? palette.crust : palette.core), polar(distance, angle, height / 2 - 1),
                    tilt, new Vector3f(side, (height + 1) / (float) Math.sqrt(3), side), CRYSTAL);
        }
        spray("snowflake", 0, 2, 0, 18, radius * .6, 1.5, .04);
        spray("end_rod", 0, 1, 0, 5, radius * .4, 1.8, .02);
        if (tick < 16 && tick % 4 == 0) sound("block.amethyst_block.chime", 1.5f, .8f + tick * .08f);
    }

    private void vortex(float rise, int tick) {
        float size = (.9f + radius * .2f) * rise;
        for (int i = 0; i < 3; i++) {
            Quaternionf spin = new Quaternionf().rotateY(tick * .055f + i * 1.1f).rotateX(i * .7f);
            pose(part(i, Material.BLACK_CONCRETE), new Vector3f(0, 2.15f, 0), spin, new Vector3f(size));
        }
        // Two inclined arms winding into the dark center, with a bright inner edge.
        for (int i = 0; i < 32; i++) {
            double t = (i % 16) / 16.0;
            double angle = tick * .22 - t * 3 + (i < 16 ? 0 : Math.PI);
            double reach = size * .87 + radius * t * rise;
            Vector3f point = polar(reach, angle, 2.15);
            spray(i % 4 == 0 ? "end_rod" : "witch", point.x, point.y + point.x * .25, point.z, 2, .12, .12, .015);
        }
        spray("portal", 0, 2.15, 0, 30, .2, .2, .9);
    }

    private BlockDisplay part(int index, Material material) {
        if (index == model.size()) spawn(model, material.createBlockData());
        return model.get(index);
    }

    private void spawn(List<BlockDisplay> parts, BlockData data) {
        BlockDisplay display = world.spawn(center, BlockDisplay.class);
        parts.add(display);
        display.setPersistent(false);
        display.setGravity(false);
        display.setBlock(data);
        display.setBrightness(LIT);
        display.setViewRange(2);
        display.setInterpolationDuration(FRAME_TICKS);
    }

    private static void pose(BlockDisplay part, Vector3f position, Quaternionf rotation, Vector3f scale) {
        pose(part, position, rotation, scale, new Quaternionf());
    }

    private static void pose(BlockDisplay part, Vector3f position, Quaternionf rotation, Vector3f scale, Quaternionf shape) {
        // Block displays rotate about their lower corner. Move it so the center follows the path.
        Vector3f corner = new Vector3f(-.5f).rotate(shape).mul(scale).rotate(rotation).add(position);
        part.setTransformation(new Transformation(corner, rotation, scale, shape));
        part.setInterpolationDelay(0);
    }

    private static Vector3f polar(double distance, double angle, double height) {
        return new Vector3f((float) (distance * Math.cos(angle)), (float) height, (float) (distance * Math.sin(angle)));
    }

    private void ring(String particle, double distance, double height, double offset, boolean distant) {
        int points = 18 + radius * 3;
        for (int i = 0; i < points; i++) {
            double angle = offset + TAU * i / points;
            spray(particle, distance * Math.cos(angle), height, distance * Math.sin(angle), 2, .06, .05, .01, distant);
        }
    }

    private void spray(String name, double x, double y, double z, int count, double width, double height, double speed) {
        spray(name, x, y, z, count, width, height, speed, false);
    }

    private void spray(String name, double x, double y, double z, int count, double width, double height, double speed, boolean distant) {
        BukkitParticles.resolve(name).ifPresent(particle -> world.spawnParticle(particle,
                center.getX() + x, center.getY() + y, center.getZ() + z, count, width, height, width, speed, null, distant));
    }

    private void sound(String name, float volume, float pitch) {
        world.playSound(center, "minecraft:" + name, volume, pitch);
    }

    private static void clear(List<BlockDisplay> displays) {
        displays.forEach(BlockDisplay::remove);
        displays.clear();
    }

    @Override
    public void close() {
        clear(fragments);
        clear(model);
    }
}
