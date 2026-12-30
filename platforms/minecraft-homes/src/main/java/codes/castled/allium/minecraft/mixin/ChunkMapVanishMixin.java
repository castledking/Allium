package codes.castled.allium.minecraft.mixin;

import codes.castled.allium.minecraft.ChunkMapVanishAccess;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes ChunkMap's entity-id to tracked-entity map for vanish visibility sync. */
@Mixin(ChunkMap.class)
public abstract class ChunkMapVanishMixin implements ChunkMapVanishAccess {

    @Accessor("entityMap")
    public abstract Int2ObjectMap<?> allium$entityMap();
}
