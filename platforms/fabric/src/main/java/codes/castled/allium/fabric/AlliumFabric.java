package codes.castled.allium.fabric;

import codes.castled.allium.minecraft.MinecraftCommands;
import codes.castled.allium.minecraft.MinecraftNativePlatform;
import codes.castled.allium.minecraft.MinecraftUpdateDialog;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Path;

public final class AlliumFabric implements DedicatedServerModInitializer {
    @Override public void onInitializeServer() {
        FabricLoader loader = FabricLoader.getInstance();
        var mod = loader.getModContainer("allium").orElseThrow();
        String version = mod.getMetadata().getVersion().getFriendlyString();
        Path dataDir = loader.getGameDir().resolve("plugins").resolve("Allium");
        Path origin = mod.getOrigin().getKind() == net.fabricmc.loader.api.metadata.ModOrigin.Kind.PATH
                && mod.getOrigin().getPaths().size() == 1 ? mod.getOrigin().getPaths().get(0) : null;
        MinecraftNativePlatform.configureUpdater(dataDir, origin, loader.getGameDir().resolve("mods"), version,
                codes.castled.allium.portable.update.UpdatePlatform.FABRIC);
        MinecraftNativePlatform.useVoting(new codes.castled.allium.minecraft.MinecraftVoting(dataDir));
        MinecraftNativePlatform.useUpdateDialog(MinecraftUpdateDialog::show);
        MinecraftNativePlatform.useRespawns(codes.castled.allium.minecraft.MinecraftRespawns.forThisVersion());
        MinecraftNativePlatform.useCrafting(codes.castled.allium.minecraft.MinecraftCrafting.forThisVersion());
        MinecraftNativePlatform.useEnchanting(codes.castled.allium.minecraft.MinecraftEnchanting.INSTANCE);
        MinecraftNativePlatform.useClientLanguage(player -> player.clientInformation().language());
        MinecraftNativePlatform.useFireworks(codes.castled.allium.minecraft.MinecraftFireworks.INSTANCE);
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) ->
                MinecraftCommands.register(dispatcher, "Fabric", version, dataDir));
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
}
