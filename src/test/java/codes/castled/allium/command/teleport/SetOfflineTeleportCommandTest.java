package codes.castled.allium.command.teleport;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandRenderer;
import codes.castled.allium.command.spec.CommandFamilyPolicy;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.naming.PlayerNameRepository;
import codes.castled.allium.naming.PlayerNameService;
import codes.castled.allium.teleport.TeleportService;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SetOfflineTeleportCommandTest {
    private final PluginStart plugin = mock(PluginStart.class);
    private final TeleportService teleports = mock(TeleportService.class);
    private final CommandFamilyPolicy policy = new CommandFamilyPolicy();
    private final Command command = mock(Command.class);
    private final Player staff = mock(Player.class);
    private final BukkitCommandRenderer renderer;

    SetOfflineTeleportCommandTest() {
        policy.registerSpecs(CoreCommandSpecs.TELEPORT_SPECS);
        policy.initializeStartup(List.of());
        var spec = policy.findSpec("allium:setotp").orElseThrow();
        renderer = new BukkitCommandRenderer(plugin, policy, new TeleportCommand(plugin, teleports, spec));
        when(plugin.getMessageManager()).thenReturn(mock(MessageManager.class));
    }

    @Test
    void requiresAPlayerWithTheSetPermissionAndCanBeDisabledSeparatelyFromOtp() {
        assertEquals("settpoffline", renderer.spec().canonicalName());
        assertEquals("/settpoffline <player>", renderer.spec().selfUsage());
        String[] args = {"Alex"};
        when(staff.hasPermission("allium.tp.offline")).thenReturn(true);
        renderer.onCommand(staff, command, "setotp", args);
        var console = mock(ConsoleCommandSender.class);
        when(console.hasPermission("allium.tp.offline.set")).thenReturn(true);
        renderer.onCommand(console, command, "settpoffline", args);
        verify(plugin.getMessageManager()).send(console, Messages.PLAYER_ONLY);
        verifyNoInteractions(teleports);

        when(staff.hasPermission("allium.tp.offline.set")).thenReturn(true);
        renderer.onCommand(staff, command, "allium:setotp", args);
        verify(teleports).setOffline(staff, "Alex");
        policy.applyReload(List.of("setotp"));
        renderer.onCommand(staff, command, "settpoffline", args);
        verifyNoMoreInteractions(teleports);
        assertFalse(policy.isDisabled("otp"));
    }

    @Test
    void completesOnlyOfflineNamesFromMemoryAndSuppressesRenamedAndReusedAccounts() {
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        var storage = mock(PlayerNameRepository.class);
        var io = mock(Executor.class);
        var names = new PlayerNameService(plugin, storage, 100, io);
        when(plugin.getPlayerNames()).thenReturn(names);
        when(staff.getName()).thenReturn("Alex");
        when(staff.getUniqueId()).thenReturn(UUID.randomUUID());
        doReturn(List.of(staff)).when(server).getOnlinePlayers();
        names.cache().put(staff.getUniqueId(), "AlexBefore", 3);
        names.cache().put(UUID.randomUUID(), "ALEX", 2);
        names.cache().put(UUID.randomUUID(), ".AlexOffline", 1);

        assertEquals(List.of(), renderer.onTabComplete(staff, command, "setotp", new String[]{""}));
        when(staff.hasPermission("allium.tp.offline.set")).thenReturn(true);
        assertEquals(List.of(".AlexOffline"), renderer.onTabComplete(staff, command, "setotp", new String[]{""}));
        assertEquals(List.of(".AlexOffline"), renderer.onTabComplete(staff, command, "settpoffline", new String[]{".al"}));
        assertEquals(List.of(), renderer.onTabComplete(staff, command, "setotp", new String[]{"Alex", ""}));
        verifyNoInteractions(storage, io);
        verify(server, never()).getOfflinePlayers();
    }
}
