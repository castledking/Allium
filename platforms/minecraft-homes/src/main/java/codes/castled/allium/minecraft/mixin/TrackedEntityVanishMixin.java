package codes.castled.allium.minecraft.mixin;

import codes.castled.allium.minecraft.MinecraftNativePlatform;
import codes.castled.allium.minecraft.TrackedEntityVanishAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Vanish entity tracking: vanilla keeps a per-viewer "seen by" set in
 * {@code ChunkMap$TrackedEntity} and spawns the entity for a viewer when
 * {@code updatePlayer} first finds them in range (sending the spawn packets from
 * {@code ServerEntity#addPairing}). A vanished player the viewer may not see is dropped
 * from that set instead, so they are never spawned, moved or removed-to for that viewer.
 * The target is named as a string because the class itself is private.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class TrackedEntityVanishMixin implements TrackedEntityVanishAccess {

    @Shadow
    private Entity entity;

    @Shadow
    public abstract void removePlayer(ServerPlayer player);

    @Invoker("updatePlayer")
    public abstract void allium$updatePlayer(ServerPlayer player);

    @Inject(method = "updatePlayer", at = @At("HEAD"), cancellable = true)
    private void allium$vanishTrack(ServerPlayer viewer, CallbackInfo ci) {
        if (entity instanceof ServerPlayer) {
            ServerPlayer target = (ServerPlayer) entity;
            if (MinecraftNativePlatform.vanishHiddenFrom(viewer, target)) {
                removePlayer(viewer);
                ci.cancel();
            }
        }
    }
}
