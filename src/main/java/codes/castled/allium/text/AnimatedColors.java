package codes.castled.allium.text;

import java.util.Arrays;

/**
 * The animated tags' colours. Each is a pure function of the glyph, the moment and a seed, so the
 * same text at the same moment looks the same for every viewer and every call.
 *
 * <ul>
 *   <li>{@code <gradient:#a:#b:scroll>} and {@code <rainbow:scroll>}: the colours move along the
 *       text, one full loop per cycle (2 seconds, or the number after {@code scroll}).</li>
 *   <li>{@code <shift:#a:#b:...>}: each letter steps to the next colour every 100 ms (or the number
 *       given), so the colours march along the text.</li>
 *   <li>{@code <pulse:#base:#flash...>}: a flash starts on a random letter and fades out across its
 *       neighbours, then starts again elsewhere.</li>
 *   <li>{@code <sparkle:#base:#glint...>}: random letters glint for a frame (12% of them, or the
 *       percentage given).</li>
 * </ul>
 */
final class AnimatedColors {

    /** One frame of {@code shift}, {@code pulse} and {@code sparkle}. */
    static final long FRAME_MS = 100;
    static final long DEFAULT_CYCLE_MS = 2000;
    /** {@code pulse}: the flash fades by 0.05 a frame from 1.0, so a cycle is 19 frames. */
    static final int PULSE_FRAMES = 19;
    static final double DEFAULT_SPARKLE_CHANCE = 0.12;

    private AnimatedColors() {
    }

    static long frame(long timeMs) {
        return Math.floorDiv(timeMs, FRAME_MS);
    }

    /** How far through its cycle {@code timeMs} is, in {@code [0, 1)}. */
    static double phase(long timeMs, long cycleMs) {
        return (double) Math.floorMod(timeMs, cycleMs) / (double) cycleMs;
    }

    private static double fraction(double value) {
        return value - Math.floor(value);
    }

    /** A gradient that loops back to its first stop and moves along the text. */
    static GlyphColorSource scrollingGradient(int[] stops, long timeMs, long cycleMs, boolean reversed) {
        int[] loop = Arrays.copyOf(stops, stops.length + 1);
        loop[stops.length] = stops[0];
        for (int i = 0; i < loop.length; i++) loop[i] &= 0xFFFFFF;
        double phase = phase(timeMs, cycleMs) * (reversed ? -1 : 1);
        int segments = loop.length - 1;
        return (glyphIndex, length) -> {
            double position = length <= 1 ? 0.0 : (double) glyphIndex / (double) length;
            double scaled = fraction(position - phase) * segments;
            int segment = Math.min((int) Math.floor(scaled), segments - 1);
            return GlyphColorSource.lerpRgb(loop[segment], loop[segment + 1], scaled - segment);
        };
    }

    static GlyphColorSource scrollingRainbow(long timeMs, long cycleMs, boolean reversed) {
        return GlyphColorSource.rainbow(-phase(timeMs, cycleMs), reversed);
    }

    static GlyphColorSource shift(int[] palette, long timeMs, long stepMs) {
        int[] colors = masked(palette);
        long step = Math.floorDiv(timeMs, stepMs);
        return (glyphIndex, length) -> colors[(int) Math.floorMod(glyphIndex - step, (long) colors.length)];
    }

    static GlyphColorSource pulse(int[] palette, long timeMs, int seed) {
        int[] colors = masked(palette);
        int base = colors[0];
        long frame = frame(timeMs);
        long cycle = Math.floorDiv(frame, PULSE_FRAMES);
        // In twentieths, so the steps are exact: 20/20 at the start of a cycle, 0.05 less each frame,
        // and 0.1 less for each letter away from the flash.
        int intensity = 20 - (int) Math.floorMod(frame, PULSE_FRAMES);
        long origin = mix(seed, cycle, 1);
        int flash = colors[1 + (int) Math.floorMod(mix(seed, cycle, 2), (long) (colors.length - 1))];
        return (glyphIndex, length) -> {
            int peak = (int) Math.floorMod(origin, (long) Math.max(1, length));
            int weight = Math.max(0, Math.min(20, intensity - 2 * Math.abs(peak - glyphIndex)));
            return GlyphColorSource.lerpRgb(base, flash, weight / 20.0);
        };
    }

    static GlyphColorSource sparkle(int[] palette, long timeMs, int seed, double chance) {
        int[] colors = masked(palette);
        int base = colors[0];
        long frame = frame(timeMs);
        return (glyphIndex, length) -> {
            long roll = mix(seed, frame, glyphIndex);
            if ((roll >>> 11) * 0x1.0p-53 >= chance) return base;
            return colors[1 + (int) Math.floorMod(mix(roll, frame, 7), (long) (colors.length - 1))];
        };
    }

    private static int[] masked(int[] palette) {
        int[] colors = Arrays.copyOf(palette, palette.length);
        for (int i = 0; i < colors.length; i++) colors[i] &= 0xFFFFFF;
        return colors;
    }

    /** SplitMix64 over three values: a stable pseudo-random number for the same inputs. */
    static long mix(long a, long b, long c) {
        long z = a * 0x9E3779B97F4A7C15L + b;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L + c;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
