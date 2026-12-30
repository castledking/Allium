package codes.castled.allium.portable;

import java.util.Locale;

/** Finds the first surface below a teleport request, never a room below an unsafe surface. */
public final class NativeRequestLanding {
    public static final double WATER = -1;

    /** Local standing height, zero for clear air, WATER for still water, or NaN for an obstacle or hazard. */
    @FunctionalInterface
    public interface Surface {
        double height(int x, int y, int z, NativeRequestLanding footprint);
    }

    private final double minX, minZ, maxX, maxZ;

    private NativeRequestLanding(double x, double z, double radius) {
        minX = x - radius;
        minZ = z - radius;
        maxX = x + radius;
        maxZ = z + radius;
    }

    /** The highest shape intersecting the player must support their entire footprint in this block. */
    public double support(int x, int z, double left, double near, double right, double far, double top) {
        if (x + left >= maxX || x + right <= minX || z + near >= maxZ || z + far <= minZ) return 0;
        if (left > Math.max(0, minX - x) || right < Math.min(1, maxX - x)
                || near > Math.max(0, minZ - z) || far < Math.min(1, maxZ - z) || top > 1) return Double.NaN;
        return top;
    }

    public static boolean hazardous(String block) {
        return block == null || NativeRtp.HAZARDS.contains(NativeRtp.label(block).toUpperCase(Locale.ROOT));
    }

    public static Homes.Position find(Homes.Position anchor, double width, double height, int minY, int maxY,
                                      double borderX, double borderZ, double borderSize, Surface surface) {
        // Require standing room even if the traveller is crawling or gliding at acceptance time.
        double radius = width <= 0.600001 ? 0.3 : width / 2;
        height = Math.max(1.8, height);
        if (!(radius <= 8 && height <= 32) || anchor.y < minY
                || Math.abs(anchor.x - borderX) + radius > borderSize / 2
                || Math.abs(anchor.z - borderZ) + radius > borderSize / 2) return null;
        int cx = (int) Math.floor(anchor.x), cz = (int) Math.floor(anchor.z);
        NativeRequestLanding footprint = new NativeRequestLanding(anchor.x, anchor.z, radius);
        for (int y = Math.min(maxY, (int) Math.floor(anchor.y)); y >= minY; y--) {
            double top = surface.height(cx, y, cz, footprint);
            if (top == 0) continue;
            // On a cliff or against a wall, retry at this block's centre, never a lower surface.
            for (int attempt = 0; attempt < 2; attempt++) {
                double x = attempt == 0 ? anchor.x : cx + 0.5;
                double z = attempt == 0 ? anchor.z : cz + 0.5;
                if (attempt == 1) {
                    if (Math.abs(x - borderX) + radius > borderSize / 2
                            || Math.abs(z - borderZ) + radius > borderSize / 2) return null;
                    footprint = new NativeRequestLanding(x, z, radius);
                    top = surface.height(cx, y, cz, footprint);
                }
                if (top != WATER && (!(top > 0 && top <= 1) || y + top > anchor.y + 1.0e-6)) continue;
                double feet = y + (top == WATER ? 1 : top);
                if (feet + height <= maxY + 1 && footprint.clear(y, feet, height, surface)) {
                    return new Homes.Position(anchor.world, x, feet, z, anchor.yaw, anchor.pitch);
                }
            }
            return null;
        }
        return null;
    }

    private boolean clear(int y, double feet, double height, Surface surface) {
        for (int x = (int) Math.floor(minX); x < maxX; x++) {
            for (int z = (int) Math.floor(minZ); z < maxZ; z++) {
                double support = surface.height(x, y, z, this);
                if (y + (support == WATER ? 1 : support) != feet) return false;
                for (int body = y + 1; body < feet + height; body++) {
                    if (surface.height(x, body, z, this) != 0) return false;
                }
            }
        }
        return true;
    }
}
