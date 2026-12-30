package codes.castled.allium.minecraft;

import net.minecraft.server.level.ServerPlayer;

/**
 * Implemented by the tracked-entity mixin on MinecraftNativePlatform's loaders, so vanish
 * visibility sync can re-run vanilla's tracking decision for one viewer at once (spawning a
 * player who became visible, or dropping one who became hidden). Loaders without the mixin
 * applied simply do not implement this.
 */
public interface TrackedEntityVanishAccess {
    /** Vanilla's {@code ChunkMap$TrackedEntity#updatePlayer} for this viewer. */
    void allium$updatePlayer(ServerPlayer player);
}
