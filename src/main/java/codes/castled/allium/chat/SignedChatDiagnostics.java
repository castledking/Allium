package codes.castled.allium.chat;

import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Tells the console why a chat line cannot be deleted in place ({@code chat.signed-chat}), once per
 * cause. {@code /delmsg} then clears and re-sends chat instead, which looks the same as before signed
 * chat existed, so without this an operator cannot tell what is in the way.
 *
 * <p>Only a signed line can be deleted in place: the client removes a line by its signature. A line
 * the server receives unsigned reaches every client as a plain server message.
 */
final class SignedChatDiagnostics {

    /** Plugins that remove chat signatures, so no line can be deleted in place. */
    static final List<String> SIGNATURE_STRIPPERS = List.of("FreedomChat", "AntiPopup", "NoChatReports", "NoEncryption");

    /** Leaf (from Mirai): {@code network.chat-message-signature: false} drops every signature. */
    static final String LEAF_SETTING = "org.dreeam.leaf.config.modules.network.ChatMessageSignature";

    /**
     * InteractiveChat's {@code Settings.ForceUnsignedChatPackets}: when true it cancels each signed chat
     * packet and re-sends the text unsigned, so every line reaches Allium without a signature.
     */
    static final String INTERACTIVE_CHAT = "com.loohp.interactivechat.InteractiveChat";

    private static final int MAX_PLAYERS_TOLD = 256;

    private final Consumer<String> info;
    private final Consumer<String> warning;
    private final Set<UUID> told = ConcurrentHashMap.newKeySet();
    /** A server-wide cause was logged, which already explains every unsigned line. */
    private volatile boolean explained;

    SignedChatDiagnostics(Consumer<String> info, Consumer<String> warning) {
        this.info = info;
        this.warning = warning;
    }

    /** What stops in-place deletion on the whole server; empty when nothing does. */
    static List<String> serverCauses(boolean signedApi, boolean folia, boolean configured,
                                     Boolean leafSignatures, boolean interactiveChatUnsigned,
                                     Collection<String> strippers) {
        var causes = new ArrayList<String>();
        if (!configured) {
            causes.add("chat.signed-chat is false in Allium's config.yml, so /delmsg clears and re-sends chat. "
                    + "Set it to true to delete just the line.");
            return causes;
        }
        if (folia) {
            causes.add("On Folia, /delmsg clears and re-sends chat. Deleting just the line needs Paper.");
            return causes;
        }
        if (!signedApi) {
            causes.add("This server's chat event has no signed message, so /delmsg clears and re-sends chat. "
                    + "Deleting just the line needs Paper 1.19.3 or newer.");
            return causes;
        }
        if (Boolean.FALSE.equals(leafSignatures)) {
            causes.add("Leaf's network.chat-message-signature is false (config/leaf-global.yml), so every chat "
                    + "line arrives unsigned and /delmsg clears and re-sends chat. Set it to true and restart "
                    + "to delete just the line.");
        }
        if (interactiveChatUnsigned) {
            causes.add("InteractiveChat's Settings.ForceUnsignedChatPackets is true (plugins/InteractiveChat/config.yml), "
                    + "so it re-sends every chat line unsigned and /delmsg clears and re-sends chat. Set it and "
                    + "HideServerUnsignedStatus to false and restart to delete just the line.");
        }
        for (String plugin : strippers) {
            causes.add(plugin + " removes chat signatures, so /delmsg clears and re-sends chat. "
                    + "Remove it to delete just the line.");
        }
        return causes;
    }

    /**
     * Why one player's line arrived unsigned, as far as the server can tell.
     *
     * @param clientProtocol the player's protocol as ViaVersion reports it, or null without ViaVersion
     * @param serverProtocol the server's protocol, or null without ViaVersion
     */
    static String playerCause(String name, boolean bedrock, Integer clientProtocol, Integer serverProtocol) {
        String start = "Chat from " + name + " arrived unsigned, so /delmsg clears and re-sends chat to delete it";
        if (bedrock) return start + ". " + name + " plays on Bedrock through Geyser, whose chat is never signed.";
        if (clientProtocol != null && serverProtocol != null && !clientProtocol.equals(serverProtocol)) {
            return start + ". ViaVersion translates " + name + "'s client (protocol " + clientProtocol
                    + ") to the server's (protocol " + serverProtocol + "), and the translated line carried no signature.";
        }
        return start + ". Their client did not sign it (offline mode or a mod such as No Chat Reports), or "
                + "something between them and Allium removed the signature: a proxy, a plugin, or a server "
                + "setting such as Leaf's network.chat-message-signature.";
    }

    /** Logs every server-wide cause. */
    void server(boolean signedApi, boolean folia, boolean configured, Server server) {
        List<String> causes = serverCauses(signedApi, folia, configured, leafSignatures(server),
                interactiveChatUnsigned(server), strippers(server));
        explained = !causes.isEmpty();
        causes.forEach(warning);
    }

    /** Logs why {@code player}'s line arrived unsigned, once per player for this run. */
    void unsigned(Player player) {
        if (explained || told.size() >= MAX_PLAYERS_TOLD || !told.add(player.getUniqueId())) return;
        Integer[] protocols = viaProtocols(player);
        info.accept(playerCause(player.getName(), bedrock(player), protocols[0], protocols[1]));
    }

    /** Leaf's setting, or null on a server without it. */
    static Boolean leafSignatures(Server server) {
        try {
            Class<?> type = Class.forName(LEAF_SETTING, false, server.getClass().getClassLoader());
            return type.getField("enabled").getBoolean(null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException absent) {
            return null;
        }
    }

    /** Whether an enabled InteractiveChat re-sends chat unsigned; false without it or when it cannot tell. */
    static boolean interactiveChatUnsigned(Server server) {
        Plugin plugin = server.getPluginManager().getPlugin("InteractiveChat");
        if (plugin == null || !plugin.isEnabled()) return false;
        try {
            Class<?> type = Class.forName(INTERACTIVE_CHAT, false, plugin.getClass().getClassLoader());
            return type.getField("forceUnsignedChatPackets").getBoolean(null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unknown) {
            return false;
        }
    }

    static List<String> strippers(Server server) {
        var found = new ArrayList<String>();
        for (String name : SIGNATURE_STRIPPERS) {
            Plugin plugin = server.getPluginManager().getPlugin(name);
            if (plugin != null && plugin.isEnabled()) found.add(plugin.getName());
        }
        return found;
    }

    private static boolean bedrock(Player player) {
        Plugin floodgate = player.getServer().getPluginManager().getPlugin("floodgate");
        if (floodgate != null) {
            try {
                Class<?> api = Class.forName("org.geysermc.floodgate.api.FloodgateApi", false, floodgate.getClass().getClassLoader());
                Object instance = api.getMethod("getInstance").invoke(null);
                return (Boolean) api.getMethod("isFloodgatePlayer", UUID.class).invoke(instance, player.getUniqueId());
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                // Floodgate's own UUIDs start with 32 zero bits.
            }
        }
        return player.getUniqueId().getMostSignificantBits() >>> 32 == 0;
    }

    /** {client, server} protocol numbers from ViaVersion, or nulls without it. */
    private static Integer[] viaProtocols(Player player) {
        Plugin via = player.getServer().getPluginManager().getPlugin("ViaVersion");
        if (via == null || !via.isEnabled()) return new Integer[2];
        try {
            // Through the API interfaces: the implementations behind them need not be public.
            ClassLoader loader = via.getClass().getClassLoader();
            Class<?> entry = Class.forName("com.viaversion.viaversion.api.Via", false, loader);
            Class<?> apiType = Class.forName("com.viaversion.viaversion.api.ViaAPI", false, loader);
            Class<?> serverType = Class.forName("com.viaversion.viaversion.api.protocol.version.ServerProtocolVersion", false, loader);
            Object api = entry.getMethod("getAPI").invoke(null);
            Object client = apiType.getMethod("getPlayerVersion", UUID.class).invoke(api, player.getUniqueId());
            Object version = apiType.getMethod("getServerVersion").invoke(api);
            Object server = serverType.getMethod("highestSupportedVersion").invoke(version);
            return new Integer[]{(Integer) client, (Integer) server};
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return new Integer[2];
        }
    }
}
