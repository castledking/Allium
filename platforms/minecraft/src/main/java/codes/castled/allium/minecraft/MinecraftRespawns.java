package codes.castled.allium.minecraft;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.portal.TeleportTransition;

/**
 * Beds and respawn anchors once a respawn point is a {@code RespawnConfig} holding {@code RespawnData}: the game's
 * own respawn lookup, told not to use up an anchor charge.
 */
public final class MinecraftRespawns implements MinecraftNativePlatform.Respawns {
    /** Null on game versions whose respawn point has other members. */
    public static MinecraftRespawns forThisVersion() {
        try {
            ServerPlayer.class.getMethod("getRespawnConfig");
            ServerPlayer.RespawnConfig.class.getMethod("respawnData");
            ServerPlayer.class.getMethod("findRespawnPositionAndUseSpawnBlock", boolean.class,
                    TeleportTransition.PostTeleportTransition.class);
            return new MinecraftRespawns();
        } catch (NoSuchMethodException | LinkageError older) {
            return null;
        }
    }

    @Override
    public MinecraftNativePlatform.Respawn find(ServerPlayer player) {
        ServerPlayer.RespawnConfig config = player.getRespawnConfig();
        if (config == null) return null;
        TeleportTransition found = player.findRespawnPositionAndUseSpawnBlock(false, TeleportTransition.DO_NOTHING);
        if (found == null || found.missingRespawnBlock()) return null;
        // Without its world the game falls back to world spawn, which is not a bed.
        if (!found.newLevel().dimension().equals(config.respawnData().dimension())) return null;
        ServerLevel level = found.newLevel();
        return new MinecraftNativePlatform.Respawn(level, found.position().x, found.position().y, found.position().z,
                found.yRot(), found.xRot());
    }
}
