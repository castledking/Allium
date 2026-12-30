package codes.castled.allium.minecraft;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;

/**
 * Implemented by the ChunkMap mixin on MinecraftNativePlatform's loaders: the live
 * entity-id to tracked-entity map, so vanish visibility sync can refresh one player's
 * tracking for one viewer. Loaders without the mixin do not implement this.
 */
public interface ChunkMapVanishAccess {
    Int2ObjectMap<?> allium$entityMap();
}
