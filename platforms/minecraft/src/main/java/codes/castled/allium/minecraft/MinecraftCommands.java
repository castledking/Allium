package codes.castled.allium.minecraft;

import codes.castled.allium.brigadier.NativeCommandTree;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.portable.UtilityMessages;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.function.Function;

/** The native Minecraft implementation shared by Fabric and NeoForge for this target. */
public final class MinecraftCommands {
    private MinecraftCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, String platform, String version) {
        register(dispatcher, platform, version, Paths.get("plugins", "Allium"));
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, String platform, String version,
                                Path dataDirectory) {
        String game = SharedConstants.getCurrentVersion().name();
        MinecraftNativePlatform.useGameCompat(MinecraftCompat.INSTANCE);
        MinecraftNativePlatform.useInvseeMenus(MinecraftInvseeMenu::new);
        MinecraftNativePlatform.useClickEvents(MinecraftCommands::clickable);
        MinecraftNativePlatform.useItemText(new MinecraftItemText());
        MinecraftNativePlatform.usePlayerClock(new MinecraftPlayerClock());
        MinecraftNativePlatform.register(dispatcher, UtilityMessages.version(version, platform, game), dataDirectory,
                MinecraftCompat.gamemaster(),
                ServerPlayer::level,
                level -> level.dimension().identifier().toString(),
                level -> level.getRespawnData().pos(),
                player -> player.connection.latency(),
                item -> BuiltInRegistries.ITEM.getKey(item).toString(),
                (player, level, point) -> player.teleportTo(level, point.x, point.y, point.z,
                        Collections.emptySet(), point.yaw, point.pitch, true));
        playerUtility(dispatcher, CoreCommandSpecs.PING,
                player -> UtilityMessages.ping(player.getScoreboardName(), player.connection.latency()));
        playerUtility(dispatcher, CoreCommandSpecs.COORDS, player -> {
            var position = player.blockPosition();
            return UtilityMessages.coordinates(player.getScoreboardName(), position.getX(), position.getY(),
                    position.getZ(), player.level().dimension().identifier().toString());
        });
        MinecraftCommandBoxes.prepare(dispatcher);
    }

    private static void playerUtility(CommandDispatcher<CommandSourceStack> dispatcher, CommandSpec spec,
                                      Function<ServerPlayer, String> message) {
        register(dispatcher, spec, root -> root
                .executes(ctx -> reply(ctx.getSource(), message.apply(ctx.getSource().getPlayerOrException())))
                .then(Commands.argument("player", MinecraftCompat.playerArgument())
                        .requires(MinecraftCompat.gamemaster())
                        .executes(ctx -> reply(ctx.getSource(), message.apply(EntityArgument.getPlayer(ctx, "player"))))));
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandSpec spec,
                                 Function<LiteralArgumentBuilder<CommandSourceStack>, LiteralArgumentBuilder<CommandSourceStack>> build) {
        String namespaced = spec.namespace() + ":" + spec.canonicalName();
        NativeCommandTree.register(dispatcher, build.apply(Commands.literal(namespaced)),
                spec.allOwnedLabels().toArray(new String[0]));
    }

    /** Clickable text for 1.21.5 and newer, where click and hover events are records. */
    static MutableComponent clickable(MutableComponent text, String command, boolean run, Component hover) {
        ClickEvent click = command == null ? null : run ? new ClickEvent.RunCommand(command) : new ClickEvent.SuggestCommand(command);
        HoverEvent show = hover == null ? null : new HoverEvent.ShowText(hover);
        return text.withStyle(style -> style.withClickEvent(click).withHoverEvent(show));
    }

    private static int reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
        return 1;
    }
}
