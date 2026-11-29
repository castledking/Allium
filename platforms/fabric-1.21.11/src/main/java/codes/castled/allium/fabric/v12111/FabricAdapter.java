package codes.castled.allium.fabric.v12111;

import codes.castled.allium.portable.UtilityMessages;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collections;

public final class FabricAdapter implements DedicatedServerModInitializer {
    @Override
    public void onInitializeServer() {
        FabricUtilityCommands.initialize(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS),
                player -> player.connection.latency(), player -> {
                    var pos = player.blockPosition();
                    return UtilityMessages.coordinates(player.getScoreboardName(), pos.getX(), pos.getY(), pos.getZ(),
                            player.level().dimension().identifier().toString());
                }, ServerPlayer::level, level -> level.dimension().identifier().toString(),
                level -> level.getRespawnData().pos(),
                (player, level, point) -> player.teleportTo(level, point.x, point.y, point.z,
                        Collections.emptySet(), point.yaw, point.pitch, true),
                FabricAdapter::clickable);
    }

    /** Clickable text for 1.21.5 and newer, where click and hover events are records. */
    private static MutableComponent clickable(MutableComponent text, String command, boolean run, Component hover) {
        ClickEvent click = command == null ? null : run ? new ClickEvent.RunCommand(command) : new ClickEvent.SuggestCommand(command);
        HoverEvent show = hover == null ? null : new HoverEvent.ShowText(hover);
        return text.withStyle(style -> style.withClickEvent(click).withHoverEvent(show));
    }
}
