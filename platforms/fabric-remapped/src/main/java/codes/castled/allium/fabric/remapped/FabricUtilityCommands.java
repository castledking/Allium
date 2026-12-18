package codes.castled.allium.fabric.remapped;

import codes.castled.allium.brigadier.NativeCommandTree;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.portable.UtilityMessages;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

public final class FabricUtilityCommands {
    private FabricUtilityCommands() {}

    public static void initialize(Predicate<CommandSourceStack> canInspect, ToIntFunction<ServerPlayer> latencyOf,
                                  Function<ServerPlayer, String> coordinates,
                                  Function<ServerPlayer, ServerLevel> levelOf,
                                  Function<ServerLevel, String> worldId,
                                  Function<ServerLevel, BlockPos> spawnPos,
                                  MinecraftHomes.Teleport teleport,
                                  MinecraftNativePlatform.ClickStyler clicks) {
        FabricLoader loader = FabricLoader.getInstance();
        var mod = loader.getModContainer("allium").orElseThrow();
        String version = mod.getMetadata().getVersion().getFriendlyString();
        String game = loader.getModContainer("minecraft").orElseThrow().getMetadata().getVersion().getFriendlyString();
        Path dataDir = loader.getGameDir().resolve("plugins").resolve("Allium");
        Path origin = mod.getOrigin().getKind() == net.fabricmc.loader.api.metadata.ModOrigin.Kind.PATH
                && mod.getOrigin().getPaths().size() == 1 ? mod.getOrigin().getPaths().get(0) : null;
        MinecraftNativePlatform.configureUpdater(dataDir, origin, loader.getGameDir().resolve("mods"), version,
                codes.castled.allium.portable.update.UpdatePlatform.FABRIC);
        MinecraftNativePlatform.useClickEvents(clicks);
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> {
            MinecraftNativePlatform.register(dispatcher, UtilityMessages.version(version, "Fabric", game), dataDir,
                    canInspect, levelOf, worldId, spawnPos, latencyOf,
                    item -> BuiltInRegistries.ITEM.getKey(item).toString(), teleport);
            playerUtility(dispatcher, CoreCommandSpecs.PING, canInspect,
                    player -> UtilityMessages.ping(player.getScoreboardName(), latencyOf.applyAsInt(player)));
            playerUtility(dispatcher, CoreCommandSpecs.COORDS, canInspect, coordinates);
        });
        try {
            ChatHook.register();
        } catch (LinkageError ignored) {
        }
        MinecraftNativePlatform.tryHookFabricConnectionEvents();
        MinecraftNativePlatform.tryHookFabricConfigurationEvents();
        MinecraftNativePlatform.tryHookFabricTickEvents();
        MinecraftNativePlatform.tryHookFabricDamageEvents();
        MinecraftNativePlatform.tryHookFabricUseItemEvents();
        MinecraftNativePlatform.tryHookFabricUseEntityEvents();
    }

    private static final class ChatHook {
        static void register() {
            ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) ->
                    !MinecraftNativePlatform.handleChat(sender, message.signedContent()));
        }
    }

    private static void playerUtility(CommandDispatcher<CommandSourceStack> dispatcher, CommandSpec spec,
                                      Predicate<CommandSourceStack> canInspect, Function<ServerPlayer, String> message) {
        register(dispatcher, spec, root -> root
                .executes(ctx -> reply(ctx.getSource(), message.apply(ctx.getSource().getPlayerOrException())))
                .then(Commands.argument("player", EntityArgument.player()).requires(canInspect)
                        .executes(ctx -> reply(ctx.getSource(), message.apply(EntityArgument.getPlayer(ctx, "player"))))));
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandSpec spec,
                                 Function<LiteralArgumentBuilder<CommandSourceStack>, LiteralArgumentBuilder<CommandSourceStack>> build) {
        NativeCommandTree.register(dispatcher, build.apply(Commands.literal(spec.namespace() + ":" + spec.canonicalName())),
                spec.allOwnedLabels().toArray(new String[0]));
    }

    private static int reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
        return 1;
    }
}
