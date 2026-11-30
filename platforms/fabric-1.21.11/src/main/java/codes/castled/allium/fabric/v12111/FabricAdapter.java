package codes.castled.allium.fabric.v12111;

import codes.castled.allium.portable.UtilityMessages;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.minecraft.commands.Commands;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class FabricAdapter implements DedicatedServerModInitializer {
    @Override
    public void onInitializeServer() {
        MinecraftNativePlatform.useItemText(new ComponentItemText());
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

    /** Item names and lore from 1.20.5: the custom_name and lore data components. */
    static final class ComponentItemText implements MinecraftNativePlatform.ItemText {
        @Override
        public Component customName(ItemStack stack) {
            return stack.get(DataComponents.CUSTOM_NAME);
        }

        @Override
        public void setCustomName(ItemStack stack, Component name) {
            if (name == null) stack.remove(DataComponents.CUSTOM_NAME);
            else stack.set(DataComponents.CUSTOM_NAME, name);
        }

        @Override
        public List<Component> lore(ItemStack stack) {
            ItemLore lore = stack.get(DataComponents.LORE);
            return lore == null ? new ArrayList<>() : new ArrayList<>(lore.lines());
        }

        @Override
        public void setLore(ItemStack stack, List<Component> lines) {
            if (lines.isEmpty()) stack.remove(DataComponents.LORE);
            else stack.set(DataComponents.LORE, new ItemLore(lines));
        }
    }

    /** Clickable text for 1.21.5 and newer, where click and hover events are records. */
    private static MutableComponent clickable(MutableComponent text, String command, boolean run, Component hover) {
        ClickEvent click = command == null ? null : run ? new ClickEvent.RunCommand(command) : new ClickEvent.SuggestCommand(command);
        HoverEvent show = hover == null ? null : new HoverEvent.ShowText(hover);
        return text.withStyle(style -> style.withClickEvent(click).withHoverEvent(show));
    }
}
