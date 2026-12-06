package codes.castled.allium.preference;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.PlayerToggles.Outcome;
import codes.castled.allium.api.PlayerToggles.Result;
import codes.castled.allium.command.CommandManager;
import codes.castled.allium.command.spec.CommandFamilyPolicy;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.module.EssentialsModule;
import codes.castled.allium.module.PreferencesModule;
import codes.castled.allium.player.FlightRestoration;
import codes.castled.allium.player.TimedFlight;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BukkitToggleRegistryFlightTest {

    private final UUID id = UUID.randomUUID();
    private final Set<String> grants = new HashSet<>();
    private final AtomicBoolean allowFlight = new AtomicBoolean();
    private final AtomicReference<GameMode> mode = new AtomicReference<>(GameMode.SURVIVAL);
    private Player player;
    private CommandFamilyPolicy families;
    private TimedFlight timed;
    private FlightRestoration flights;
    private BukkitToggleRegistry registry;

    @BeforeEach
    void setUp() {
        PluginStart plugin = mock(PluginStart.class);
        Server server = mock(Server.class);
        CommandManager commands = mock(CommandManager.class);
        families = mock(CommandFamilyPolicy.class);
        ModuleManager modules = mock(ModuleManager.class);
        EssentialsModule essentials = mock(EssentialsModule.class);
        PreferencesModule preferences = mock(PreferencesModule.class);
        PreferenceSessions sessions = mock(PreferenceSessions.class);
        MessageManager messages = mock(MessageManager.class);
        timed = mock(TimedFlight.class);
        flights = mock(FlightRestoration.class);

        when(plugin.getServer()).thenReturn(server);
        when(plugin.getCommandManager()).thenReturn(commands);
        when(plugin.getModuleManager()).thenReturn(modules);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(plugin.getScheduler()).thenReturn(mock(TaskScheduler.class));
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        when(commands.getFamilyPolicy()).thenReturn(families);
        when(server.getPluginCommand(anyString())).thenReturn(mock(PluginCommand.class));
        when(modules.getModule("essentials")).thenReturn(essentials);
        when(modules.getModule("preferences")).thenReturn(preferences);
        when(essentials.isEnabled()).thenReturn(true);
        when(essentials.timedFlight()).thenReturn(timed);
        when(essentials.flights()).thenReturn(flights);
        when(preferences.isEnabled()).thenReturn(true);
        when(preferences.sessions()).thenReturn(sessions);
        when(sessions.confirmed(id)).thenReturn(Optional.of(StoredPreferences.empty(id)));
        when(messages.resolve(any(codes.castled.allium.message.Messages.class))).thenAnswer(call -> call.getArgument(0).toString());

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Steve");
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(anyString())).thenAnswer(call -> grants.contains(call.<String>getArgument(0)));
        when(player.getGameMode()).thenAnswer(call -> mode.get());
        when(player.getAllowFlight()).thenAnswer(call -> allowFlight.get());
        doAnswer(call -> {
            allowFlight.set(call.getArgument(0));
            return null;
        }).when(player).setAllowFlight(org.mockito.ArgumentMatchers.anyBoolean());

        grants.add("allium.toggles");
        registry = new BukkitToggleRegistry(plugin);
    }

    private Result set(Boolean requested) {
        return registry.set(player, "flight", requested).toCompletableFuture().join();
    }

    private boolean listed() {
        return registry.list(player).stream().anyMatch(view -> view.id().equals(BukkitToggleRegistry.FLIGHT));
    }

    @Test
    void unlimitedFlightTurnsOnAndOffLikeFlyAndProtectsTheLanding() {
        grants.add(BukkitToggleRegistry.FLIGHT_PERMISSION);
        grants.add("allium.fly");
        assertTrue(listed());
        assertEquals(Optional.of(false), registry.value(player, "flight"));

        Result on = set(null);
        assertEquals(Outcome.APPLIED, on.outcome());
        assertEquals(Boolean.TRUE, on.enabled());
        assertTrue(allowFlight.get());
        verify(player).setFlying(true);
        verify(flights).changed(player);
        assertEquals(Optional.of(true), registry.value(player, "flight"));
        assertEquals(Outcome.UNCHANGED, set(true).outcome());

        Result off = set(false);
        assertEquals(Outcome.APPLIED, off.outcome());
        assertEquals(Boolean.FALSE, off.enabled());
        assertFalse(allowFlight.get());
        verify(timed, never()).toggle(any());
    }

    @Test
    void managingFlightNeverGrantsItAndCreativeOrADisabledFlyHidesIt() {
        grants.add("allium.fly");
        assertFalse(listed(), "flying needs allium.toggle.flight to be managed here");
        assertEquals(Outcome.DENIED, set(true).outcome());

        grants.remove("allium.fly");
        grants.add(BukkitToggleRegistry.FLIGHT_PERMISSION);
        assertFalse(listed(), "the control alone does not grant flight");
        assertEquals(Outcome.DENIED, set(true).outcome());
        assertFalse(allowFlight.get());

        grants.add("allium.fly");
        mode.set(GameMode.CREATIVE);
        assertFalse(listed(), "creative flies anyway");
        mode.set(GameMode.SURVIVAL);
        when(families.isDisabled("fly")).thenReturn(true);
        assertFalse(listed(), "a disabled /fly hides it");
        assertTrue(registry.value(player, "flight").isEmpty());
    }

    @Test
    void timedFlightSpendsBankedTimeThroughTheSameToggle() {
        grants.add(BukkitToggleRegistry.FLIGHT_PERMISSION);
        assertFalse(listed(), "no banked time, no control");
        when(timed.seconds(id)).thenReturn(120L);
        assertTrue(listed());

        when(timed.toggle(player)).thenReturn(TimedFlight.Toggle.ON);
        assertEquals(new Result(Outcome.APPLIED, true), set(true));
        when(timed.active(id)).thenReturn(true);
        assertEquals(Optional.of(true), registry.value(player, "flight"));
        assertEquals(Outcome.UNCHANGED, set(true).outcome());

        when(timed.toggle(player)).thenReturn(TimedFlight.Toggle.LOADING);
        assertEquals(Outcome.UNAVAILABLE, set(false).outcome());
        when(timed.toggle(player)).thenReturn(TimedFlight.Toggle.OFF);
        assertEquals(new Result(Outcome.APPLIED, false), set(false));
        verify(player, never()).setFlying(true);
    }
}
