package codes.castled.servermanager;

import codes.castled.allium.api.PluginReload;
import org.bukkit.Server;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static codes.castled.servermanager.PluginOperations.Result.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PluginOperationsTest {
    @TempDir Path temp;
    private final Server server = mock(Server.class);
    private final PluginManager manager = mock(PluginManager.class);
    private final ServicesManager services = mock(ServicesManager.class);
    private final ConsoleCommandSender console = mock(ConsoleCommandSender.class);
    private final Plugin target = plugin("Example");
    private final Plugin other = plugin("Other");
    private final PluginCommand command = mock(PluginCommand.class);
    private final PluginOperations ops = new PluginOperations(server, mock(Logger.class));
    private ReloadCommands settings;

    private static Plugin plugin(String name) {
        Plugin plugin = mock(Plugin.class);
        when(plugin.getName()).thenReturn(name);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getDescription()).thenReturn(mock(PluginDescriptionFile.class));
        return plugin;
    }

    @BeforeEach
    void setup() throws Exception {
        when(server.getPluginManager()).thenReturn(manager);
        when(server.getServicesManager()).thenReturn(services);
        when(server.getConsoleSender()).thenReturn(console);
        when(manager.getPlugins()).thenReturn(new Plugin[]{target, other});
        when(server.getPluginCommand("example:foo")).thenReturn(command);
        when(command.getPlugin()).thenReturn(target);
        when(command.isRegistered()).thenReturn(true);
        when(command.testPermissionSilent(console)).thenReturn(true);
        settings = read("  ExAmPle: '/example:foo reload config'");
    }

    private ReloadCommands read(String mapping) throws Exception {
        return ReloadCommands.read(Files.writeString(temp.resolve("reloads.yml"), "reload-commands:\n" + mapping + "\n"));
    }

    @Test
    void onlyCanonicalNameResolvesAndDependencyAliasesAreReported() {
        when(target.getDescription().getProvides()).thenReturn(List.of("OldName"));
        when(other.getDescription().getDepend()).thenReturn(List.of("OldName"));
        assertSame(target, ops.find("eXAMple"));
        assertNull(ops.find("OldName"));
        assertNull(ops.find("Example.jar"));
        assertNull(ops.find("Ex"));
        assertEquals(List.of("Other"), ops.dependents(target, false));
        assertEquals(List.of(), ops.dependents(target, true));
    }

    @Test
    void runsExactlyTheBoundCommandAndReportsOnlyThatItWasHandled() {
        when(command.execute(console, "foo", new String[]{"reload", "config"})).thenReturn(true, false);
        assertEquals(REQUESTED, ops.reload(target, settings));
        assertEquals(REJECTED, ops.reload(target, settings));
        verify(server, never()).dispatchCommand(any(), anyString());
        verify(manager, never()).disablePlugin(any());
        verify(manager, never()).enablePlugin(any());
    }

    @Test
    void wrongOwnerMissingPermissionAndStaleCommandCannotRun() {
        when(command.getPlugin()).thenReturn(other);
        assertEquals(UNAVAILABLE, ops.reload(target, settings));
        when(command.getPlugin()).thenReturn(target);
        when(command.testPermissionSilent(console)).thenReturn(false);
        assertEquals(REJECTED, ops.reload(target, settings));
        when(command.isRegistered()).thenReturn(false);
        assertEquals(UNAVAILABLE, ops.reload(target, settings));
        verify(command, never()).execute(any(), anyString(), any());
    }

    @Test
    void unsupportedDisabledAndRetiredInstancesStayUntouched() {
        assertEquals(NO_HANDLER, ops.reload(target, ReloadCommands.EMPTY));
        when(target.isEnabled()).thenReturn(false);
        assertEquals(DISABLED, ops.reload(target, settings));
        Plugin replacement = plugin("Example");
        when(manager.getPlugins()).thenReturn(new Plugin[]{replacement});
        assertEquals(UNAVAILABLE, ops.reload(target, settings));
        verifyNoInteractions(command);
        verify(manager, never()).disablePlugin(any());
        verify(manager, never()).enablePlugin(any());
    }

    @Test
    void selectsServiceByIdentityAndNeverRetriesFailedHandlersAsConsole() throws Exception {
        PluginReload own = mock(PluginReload.class);
        PluginReload foreign = mock(PluginReload.class);
        when(services.getRegistrations(PluginReload.class)).thenReturn(List.of(
                new RegisteredServiceProvider<>(PluginReload.class, foreign, ServicePriority.Highest, other),
                new RegisteredServiceProvider<>(PluginReload.class, own, ServicePriority.Low, target)));
        when(own.reload()).thenReturn(PluginReload.Outcome.APPLIED, PluginReload.Outcome.RESTART_REQUIRED,
                PluginReload.Outcome.REJECTED).thenThrow(new IllegalArgumentException("bad settings"));
        assertEquals(APPLIED, ops.reload(target, settings));
        assertEquals(RESTART_REQUIRED, ops.reload(target, settings));
        assertEquals(REJECTED, ops.reload(target, settings));
        assertEquals(FAILED, ops.reload(target, settings));
        verifyNoInteractions(command, foreign);
    }

    @Test
    void refusesSuccessWhenPluginDisablesItselfOrThrows() {
        when(command.execute(eq(console), anyString(), any())).thenThrow(new IllegalStateException("broken"))
                .thenAnswer(call -> {
                    when(target.isEnabled()).thenReturn(false);
                    return true;
                });
        assertEquals(FAILED, ops.reload(target, settings));
        assertEquals(FAILED, ops.reload(target, settings));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Example: 'other:foo reload'", "Example: 'foo reload; stop'", "Example: 'foo reload {args}'",
            "Example: 'foo reload\\nstop'", "Example: 'op user'", "Example: 'reload'", "Example: [foo, reload]",
            "Example: 'foo reload'\n  EXAMPLE: 'bar reload'"})
    void invalidCommandFailsBeforePublishing(String value) {
        assertThrows(IllegalArgumentException.class, () -> read("  " + value));
        assertEquals("/foo reload config", settings.get("Example").display());
    }
}
