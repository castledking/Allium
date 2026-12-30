package codes.castled.allium.discord.neoforge;

import codes.castled.allium.chatshare.NativeChatBridge;
import codes.castled.allium.discord.bridge.DiscordService;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;

/** Allium supplies the server lifecycle and Minecraft bindings on every supported NeoForge version. */
@Mod("allium_discord")
public final class DiscordNeoForge {
    public DiscordNeoForge() {
        if (dedicatedServer()) Server.register();
    }

    // FML 1 has no @Mod.dist. The public FMLEnvironment.dist field became getDist() in newer FML.
    private static boolean dedicatedServer() {
        try {
            Class<?> environment = Class.forName("net.neoforged.fml.loading.FMLEnvironment");
            Object side;
            try {
                side = environment.getMethod("getDist").invoke(null);
            } catch (NoSuchMethodException olderLoader) {
                side = environment.getField("dist").get(null);
            }
            return side instanceof Enum<?> dist && dist.name().equals("DEDICATED_SERVER");
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            System.err.println("[Allium Discord] Cannot identify NeoForge distribution, skipping Discord startup.");
            return false;
        }
    }

    // Keep server-only Allium classes out of the entry point when a client also has the JAR.
    private static final class Server {
        static void register() {
            String game = ModList.get().getModContainerById("minecraft").orElseThrow()
                    .getModInfo().getVersion().toString();
            NativeChatBridge.register((root, host) -> DiscordService.open(root.resolve("addons/Discord"), host,
                    message -> System.out.println("[Allium Discord] " + message), game));
        }
    }
}
