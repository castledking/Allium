package codes.castled.allium.discord.fabric;

import codes.castled.allium.chatshare.NativeChatBridge;
import codes.castled.allium.discord.bridge.DiscordService;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.loader.api.FabricLoader;

public final class DiscordFabric implements DedicatedServerModInitializer {
    @Override public void onInitializeServer() {
        String version = FabricLoader.getInstance().getModContainer("minecraft").orElseThrow()
                .getMetadata().getVersion().getFriendlyString();
        NativeChatBridge.register((root, host) -> DiscordService.open(root.resolve("addons/Discord"), host,
                message -> System.out.println("[Allium Discord] " + message), version));
    }
}
