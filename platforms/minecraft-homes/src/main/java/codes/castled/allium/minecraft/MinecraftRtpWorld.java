package codes.castled.allium.minecraft;

import codes.castled.allium.portable.NativeRtp;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Optional;

/**
 * A Mojang-mapped world for random teleport searches. It only uses members whose names and
 * signatures are the same from Minecraft 1.20.1 through 26.3, and reads ids through
 * {@code ResourceKey#toString()} (unchanged across those versions) instead of
 * {@code ResourceLocation}/{@code Identifier}, which was renamed.
 */
final class MinecraftRtpWorld implements NativeRtp.World {
    private final ServerLevel level;
    private final String id;
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

    MinecraftRtpWorld(ServerLevel level, String id) {
        this.level = level;
        this.id = id;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public boolean hasCeiling() {
        return level.dimensionType().hasCeiling();
    }

    @Override
    public int minY() {
        return level.dimensionType().minY();
    }

    @Override
    public int maxY() {
        return level.dimensionType().minY() + level.dimensionType().height() - 1;
    }

    @Override
    public double borderCenterX() {
        return level.getWorldBorder().getCenterX();
    }

    @Override
    public double borderCenterZ() {
        return level.getWorldBorder().getCenterZ();
    }

    @Override
    public double borderSize() {
        return level.getWorldBorder().getSize();
    }

    @Override
    public void loadChunk(int chunkX, int chunkZ) {
        level.getChunk(chunkX, chunkZ);
    }

    @Override
    public int surfaceY(int x, int z) {
        // The heightmap holds the first free height above the column's top block.
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
    }

    @Override
    public int topY(int x, int z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
    }

    @Override
    public String blockId(int x, int y, int z) {
        BlockState state = level.getBlockState(cursor.set(x, y, z));
        return keyId(BuiltInRegistries.BLOCK.getResourceKey(state.getBlock()));
    }

    @Override
    public boolean sturdyTop(int x, int y, int z) {
        BlockState state = level.getBlockState(cursor.set(x, y, z));
        return state.getFluidState().isEmpty() && state.isFaceSturdy(level, cursor, Direction.UP);
    }

    @Override
    public boolean open(int x, int y, int z) {
        BlockState state = level.getBlockState(cursor.set(x, y, z));
        return state.getFluidState().isEmpty() && state.getCollisionShape(level, cursor).isEmpty();
    }

    @Override
    public String biome(int x, int y, int z) {
        return keyId(level.getBiome(cursor.set(x, y, z)).unwrapKey());
    }

    /** {@code minecraft:stone} from {@code ResourceKey[minecraft:block / minecraft:stone]}. */
    static String keyId(Optional<?> key) {
        if (key == null || !key.isPresent()) return null;
        String text = String.valueOf(key.get());
        int start = text.lastIndexOf(" / ");
        int end = text.lastIndexOf(']');
        return start < 0 || end <= start ? text : text.substring(start + 3, end);
    }
}
