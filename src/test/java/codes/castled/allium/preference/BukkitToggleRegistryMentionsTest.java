package codes.castled.allium.preference;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.PlayerToggles.Outcome;
import codes.castled.allium.api.PlayerToggles.Result;
import codes.castled.allium.chat.ChatService;
import codes.castled.allium.chat.ChatSettings;
import codes.castled.allium.command.CommandManager;
import codes.castled.allium.command.spec.CommandFamilyPolicy;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.module.ChatModule;
import codes.castled.allium.module.PreferencesModule;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BukkitToggleRegistryMentionsTest {

    private final UUID id = UUID.randomUUID();
    private final Set<String> grants = new HashSet<>(Set.of("allium.toggles", "allium.toggle.mentions", ChatService.RECEIVE_MENTION));
    private ChatModule chat;
    private ChatSettings settings;
    private PreferenceSessions sessions;
    private Player player;
    private BukkitToggleRegistry registry;

    @BeforeEach
    void setUp() {
        PluginStart plugin = mock(PluginStart.class);
        CommandManager commands = mock(CommandManager.class);
        ModuleManager modules = mock(ModuleManager.class);
        PreferencesModule preferences = mock(PreferencesModule.class);
        MessageManager messages = mock(MessageManager.class);
        sessions = mock(PreferenceSessions.class);
        chat = mock(ChatModule.class);
        ChatService service = mock(ChatService.class);
        settings = mock(ChatSettings.class);

        when(plugin.getServer()).thenReturn(mock(Server.class));
        when(plugin.getCommandManager()).thenReturn(commands);
        when(plugin.getModuleManager()).thenReturn(modules);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(plugin.getScheduler()).thenReturn(mock(TaskScheduler.class));
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        when(commands.getFamilyPolicy()).thenReturn(mock(CommandFamilyPolicy.class));
        when(modules.getModule("preferences")).thenReturn(preferences);
        when(modules.getModule("chat")).thenReturn(chat);
        when(preferences.isEnabled()).thenReturn(true);
        when(preferences.sessions()).thenReturn(sessions);
        when(sessions.confirmed(id)).thenReturn(Optional.of(StoredPreferences.empty(id)));
        when(chat.isEnabled()).thenReturn(true);
        when(chat.chat()).thenReturn(service);
        when(service.settings()).thenReturn(settings);
        when(settings.mentionsEnabled()).thenReturn(true);
        when(messages.resolve(any(codes.castled.allium.message.Messages.class))).thenAnswer(call -> call.getArgument(0).toString());

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(anyString())).thenAnswer(call -> grants.contains(call.<String>getArgument(0)));
        registry = new BukkitToggleRegistry(plugin);
    }

    private boolean listed() {
        return registry.list(player).stream().anyMatch(view -> view.id().equals(BukkitToggleRegistry.MENTIONS));
    }

    @Test
    void mentionsAreOnUntilTheyAreTurnedOffAndTheChoiceIsStored() {
        assertTrue(listed());
        assertEquals(Optional.of(true), registry.value(player, "mentions"));

        when(sessions.setToggle(id, BukkitToggleRegistry.MENTIONS, true, false)).thenReturn(Optional.of(
                new PreferenceSessions.BooleanEdit(1L, CompletableFuture.completedFuture(new PreferenceSessions.BooleanResult(false, true)))));
        when(sessions.isCurrent(id, 1L)).thenReturn(true);
        Result off = registry.set(player, "mentions", false).toCompletableFuture().join();
        assertEquals(Outcome.APPLIED, off.outcome());
        assertEquals(Boolean.FALSE, off.enabled());

        when(sessions.confirmed(id)).thenReturn(Optional.of(new StoredPreferences(id,
                null, null, null, null, null, null, null, null, null, 1L, Map.of(BukkitToggleRegistry.MENTIONS, false))));
        assertEquals(Optional.of(false), registry.value(player, "mentions"));
    }

    @Test
    void theControlShowsOnlyToPlayersWhoCanBeMentioned() {
        grants.remove(ChatService.RECEIVE_MENTION);
        assertFalse(listed(), "a player who cannot be mentioned has nothing to turn off");
        assertEquals(Outcome.DENIED, registry.set(player, "mentions", false).toCompletableFuture().join().outcome());
        grants.add(ChatService.RECEIVE_MENTION);

        when(settings.mentionsEnabled()).thenReturn(false);
        assertFalse(listed(), "mentions are off for the whole server");
        when(settings.mentionsEnabled()).thenReturn(true);

        when(chat.isEnabled()).thenReturn(false);
        assertFalse(listed(), "the chat module is off");
        when(chat.isEnabled()).thenReturn(true);

        grants.remove("allium.toggle.mentions");
        assertFalse(listed());
        verify(sessions, never()).setToggle(any(), anyString(), org.mockito.ArgumentMatchers.anyBoolean(), any());
    }
}
