package codes.castled.allium.addon;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.PlayerToggles;
import codes.castled.allium.command.CommandManager;
import codes.castled.allium.command.spec.CommandFamilyPolicy;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.module.EssentialsModule;
import codes.castled.allium.module.PreferencesModule;
import codes.castled.allium.preference.BukkitToggleRegistry;
import codes.castled.allium.preference.PreferenceSessions;
import codes.castled.allium.preference.StoredPreferences;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/** Menus' {@code toggle:<key>} buttons read and gate every control /toggles shows. */
class CoreMenuDataToggleTest {

    private final UUID id = UUID.randomUUID();
    private final Set<String> grants = new HashSet<>();
    private PluginStart plugin;
    private CommandFamilyPolicy families;
    private PreferenceSessions sessions;
    private Player player;
    private BukkitToggleRegistry toggles;
    private CoreMenuData data;

    @BeforeEach
    void setUp() {
        // As on a real server: Bukkit owns Allium's commands through the host plugin.
        JavaPlugin host = mock(JavaPlugin.class);
        plugin = mock(PluginStart.class, withSettings().useConstructor(host));
        Server server = mock(Server.class);
        CommandManager commands = mock(CommandManager.class);
        families = mock(CommandFamilyPolicy.class);
        ModuleManager modules = mock(ModuleManager.class);
        EssentialsModule essentials = mock(EssentialsModule.class);
        PreferencesModule preferences = mock(PreferencesModule.class);
        sessions = mock(PreferenceSessions.class);
        MessageManager messages = mock(MessageManager.class);
        PluginCommand command = mock(PluginCommand.class);

        when(plugin.getServer()).thenReturn(server);
        when(plugin.getCommandManager()).thenReturn(commands);
        when(plugin.getModuleManager()).thenReturn(modules);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(plugin.getScheduler()).thenReturn(mock(TaskScheduler.class));
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        when(commands.getFamilyPolicy()).thenReturn(families);
        when(server.getPluginCommand(anyString())).thenReturn(command);
        when(command.getPlugin()).thenReturn(host);
        when(command.testPermissionSilent(any())).thenReturn(true);
        when(modules.getModule("essentials")).thenReturn(essentials);
        when(modules.getModule("preferences")).thenReturn(preferences);
        when(essentials.isEnabled()).thenReturn(true);
        when(preferences.isEnabled()).thenReturn(true);
        when(preferences.sessions()).thenReturn(sessions);
        when(preferences.broadcastDefault()).thenReturn(true);
        when(sessions.confirmed(id)).thenReturn(Optional.of(stored(Map.of(BukkitToggleRegistry.BROADCAST, false))));
        when(messages.resolve(any(codes.castled.allium.message.Messages.class))).thenAnswer(call -> call.getArgument(0).toString());

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Steve");
        when(player.isOnline()).thenReturn(true);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.hasPermission(anyString())).thenAnswer(call -> grants.contains(call.<String>getArgument(0)));

        grants.add("allium.toggles");
        toggles = new BukkitToggleRegistry(plugin);
        data = new CoreMenuData(plugin, toggles);
    }

    private StoredPreferences stored(Map<String, Boolean> overrides) {
        return new StoredPreferences(id, null, null, null, null, null, null, null, null, null, 0L, overrides);
    }

    @Test
    void broadcastAndFlightButtonsReadTheRegistryAndNeedItsPermissions() {
        assertFalse(data.canToggle(player, "broadcast"), "no allium.toggle.broadcast");
        assertTrue(data.toggle(player, "broadcast").isEmpty());

        grants.add("allium.toggle.broadcast");
        grants.add("allium.broadcasts.receive");
        assertTrue(data.canToggle(player, "broadcast"));
        assertEquals(Optional.of(false), data.toggle(player, "broadcast"), "the saved opt-out");
        assertEquals(Optional.of(false), data.toggle(player, BukkitToggleRegistry.BROADCAST), "by ID as well");

        assertFalse(data.canToggle(player, "flight"), "flight needs allium.toggle.flight and a way to fly");
        grants.add(BukkitToggleRegistry.FLIGHT_PERMISSION);
        grants.add("allium.fly");
        when(player.getAllowFlight()).thenReturn(true);
        assertTrue(data.canToggle(player, "flight"));
        assertEquals(Optional.of(true), data.toggle(player, "flight"), "live flight state");

        when(families.isDisabled("toggle")).thenReturn(true);
        assertFalse(data.canToggle(player, "broadcast"), "a disabled /toggle hides every button");
    }

    @Test
    void theOriginalThreeStillNeedTheirOwnCommandPermission() {
        grants.add("allium.toggle.tpa");
        assertFalse(data.canToggle(player, "tpa"), "allium.tptoggle is still required");
        grants.add("allium.tptoggle");
        assertTrue(data.canToggle(player, "tpa"));
        assertTrue(data.canRun(player, "toggle"), "the button's /toggle is Allium's own");
        assertFalse(data.canToggle(player, "unknown"));
    }

    @Test
    void anAddonsToggleWorksByItsKey() throws Exception {
        Plugin addon = mock(Plugin.class);
        when(addon.getName()).thenReturn("Arena");
        when(addon.isEnabled()).thenReturn(true);
        when(sessions.confirmed(id)).thenReturn(Optional.of(stored(Map.of("arena:pvp", true))));
        AutoCloseable registration = toggles.register(addon, new PlayerToggles.Definition("arena:pvp", "pvp",
                "PvP", "Fight other players.", false, ignored -> true));

        assertFalse(data.canToggle(player, "pvp"));
        grants.add("allium.toggle.pvp");
        assertTrue(data.canToggle(player, "pvp"));
        assertEquals(Optional.of(true), data.toggle(player, "pvp"));

        registration.close();
        assertFalse(data.canToggle(player, "pvp"), "gone once the addon unregisters it");
    }
}
