package codes.castled.allium.chat;

import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SignedChatDiagnosticsTest {

    @Test
    void aSignedReadyServerHasNothingToSay() {
        assertTrue(SignedChatDiagnostics.serverCauses(true, false, true, null, false, List.of()).isEmpty());
        assertTrue(SignedChatDiagnostics.serverCauses(true, false, true, true, false, List.of()).isEmpty(), "Leaf with signatures on");
    }

    @Test
    void namesLeafsSettingWhenItStripsSignatures() {
        List<String> causes = SignedChatDiagnostics.serverCauses(true, false, true, false, false, List.of());
        assertEquals(1, causes.size());
        assertTrue(causes.get(0).contains("network.chat-message-signature is false"), causes.get(0));
        assertTrue(causes.get(0).contains("config/leaf-global.yml"), causes.get(0));
    }

    @Test
    void namesEachPluginThatStripsSignatures() {
        List<String> causes = SignedChatDiagnostics.serverCauses(true, false, true, false, false, List.of("FreedomChat", "AntiPopup"));
        assertEquals(3, causes.size());
        assertTrue(causes.get(1).startsWith("FreedomChat removes chat signatures"), causes.get(1));
        assertTrue(causes.get(2).startsWith("AntiPopup removes chat signatures"), causes.get(2));
    }

    @Test
    void namesInteractiveChatWhenItForcesUnsignedChat() {
        List<String> causes = SignedChatDiagnostics.serverCauses(true, false, true, null, true, List.of());
        assertEquals(1, causes.size());
        assertTrue(causes.get(0).startsWith("InteractiveChat's Settings.ForceUnsignedChatPackets is true"), causes.get(0));
        assertTrue(causes.get(0).contains("HideServerUnsignedStatus to false"), causes.get(0));
    }

    @Test
    void readsInteractiveChatsSettingOnlyWhileItIsEnabled() {
        Server server = mock(Server.class);
        PluginManager plugins = mock(PluginManager.class);
        when(server.getPluginManager()).thenReturn(plugins);
        assertFalse(SignedChatDiagnostics.interactiveChatUnsigned(server), "not installed");

        Plugin chat = mock(Plugin.class);
        when(plugins.getPlugin("InteractiveChat")).thenReturn(chat);
        when(chat.isEnabled()).thenReturn(true);
        try {
            com.loohp.interactivechat.InteractiveChat.forceUnsignedChatPackets = true;
            assertTrue(SignedChatDiagnostics.interactiveChatUnsigned(server));
            var warnings = new ArrayList<String>();
            new SignedChatDiagnostics(line -> { }, warnings::add).server(true, false, true, server);
            assertEquals(1, warnings.size(), warnings.toString());
            assertTrue(warnings.get(0).startsWith("InteractiveChat's"), warnings.get(0));

            when(chat.isEnabled()).thenReturn(false);
            assertFalse(SignedChatDiagnostics.interactiveChatUnsigned(server), "disabled");
            when(chat.isEnabled()).thenReturn(true);
            com.loohp.interactivechat.InteractiveChat.forceUnsignedChatPackets = false;
            assertFalse(SignedChatDiagnostics.interactiveChatUnsigned(server), "signed chat left alone");
        } finally {
            com.loohp.interactivechat.InteractiveChat.forceUnsignedChatPackets = false;
        }
    }

    @Test
    void theSettingFoliaAndOldServersEachExplainThemselves() {
        assertTrue(SignedChatDiagnostics.serverCauses(true, false, false, false, false, List.of("FreedomChat")).get(0)
                .startsWith("chat.signed-chat is false"));
        assertTrue(SignedChatDiagnostics.serverCauses(true, true, true, null, false, List.of()).get(0).startsWith("On Folia"));
        assertTrue(SignedChatDiagnostics.serverCauses(false, false, true, null, false, List.of()).get(0)
                .contains("needs Paper 1.19.3 or newer"));
    }

    @Test
    void aPlayersCauseNamesBedrockOrTranslationWhenTheServerCanTell() {
        assertTrue(SignedChatDiagnostics.playerCause("Steve", true, null, null).contains("Steve plays on Bedrock"));
        String translated = SignedChatDiagnostics.playerCause("Steve", false, 775, 772);
        assertTrue(translated.contains("ViaVersion translates Steve's client (protocol 775) to the server's (protocol 772)"), translated);
        String unknown = SignedChatDiagnostics.playerCause("Steve", false, 772, 772);
        assertTrue(unknown.contains("Their client did not sign it"), unknown);
        assertTrue(SignedChatDiagnostics.playerCause("Steve", false, null, null).contains("Their client did not sign it"));
    }

    @Test
    void readsLeafsSettingFromTheServer() {
        Server server = mock(Server.class);
        PluginManager plugins = mock(PluginManager.class);
        when(server.getPluginManager()).thenReturn(plugins);
        try {
            org.dreeam.leaf.config.modules.network.ChatMessageSignature.enabled = false;
            assertEquals(Boolean.FALSE, SignedChatDiagnostics.leafSignatures(server));
            var warnings = new ArrayList<String>();
            new SignedChatDiagnostics(line -> { }, warnings::add).server(true, false, true, server);
            assertEquals(1, warnings.size(), warnings.toString());
            assertTrue(warnings.get(0).startsWith("Leaf's network.chat-message-signature is false"), warnings.get(0));
        } finally {
            org.dreeam.leaf.config.modules.network.ChatMessageSignature.enabled = true;
        }
        assertEquals(Boolean.TRUE, SignedChatDiagnostics.leafSignatures(server));
    }

    @Test
    void findsOnlyEnabledStrippers() {
        Server server = mock(Server.class);
        PluginManager plugins = mock(PluginManager.class);
        when(server.getPluginManager()).thenReturn(plugins);
        Plugin freedom = mock(Plugin.class);
        when(freedom.isEnabled()).thenReturn(true);
        when(freedom.getName()).thenReturn("FreedomChat");
        Plugin popup = mock(Plugin.class);
        when(popup.isEnabled()).thenReturn(false);
        when(plugins.getPlugin("FreedomChat")).thenReturn(freedom);
        when(plugins.getPlugin("AntiPopup")).thenReturn(popup);

        assertEquals(List.of("FreedomChat"), SignedChatDiagnostics.strippers(server));
    }

    @Test
    void tellsEachPlayersCauseOnceAndNothingOnceTheServerExplainedIt() {
        Server server = mock(Server.class);
        PluginManager plugins = mock(PluginManager.class);
        when(server.getPluginManager()).thenReturn(plugins);
        Player steve = mock(Player.class);
        when(steve.getServer()).thenReturn(server);
        when(steve.getName()).thenReturn("Steve");
        when(steve.getUniqueId()).thenReturn(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"));
        var info = new ArrayList<String>();
        var warnings = new ArrayList<String>();
        var diagnostics = new SignedChatDiagnostics(info::add, warnings::add);

        diagnostics.server(true, false, true, server);
        assertTrue(warnings.isEmpty(), warnings.toString());
        diagnostics.unsigned(steve);
        diagnostics.unsigned(steve);
        assertEquals(1, info.size(), info.toString());
        assertTrue(info.get(0).startsWith("Chat from Steve arrived unsigned"), info.get(0));

        Plugin freedom = mock(Plugin.class);
        when(freedom.isEnabled()).thenReturn(true);
        when(freedom.getName()).thenReturn("FreedomChat");
        when(plugins.getPlugin("FreedomChat")).thenReturn(freedom);
        var explained = new SignedChatDiagnostics(info::add, warnings::add);
        explained.server(true, false, true, server);
        assertEquals(1, warnings.size(), warnings.toString());
        Player alex = mock(Player.class);
        when(alex.getUniqueId()).thenReturn(UUID.fromString("61699b2e-d327-4a01-9f1e-0ea8c3f06bc6"));
        explained.unsigned(alex);
        assertEquals(1, info.size(), "FreedomChat already explains every unsigned line");
    }
}
