package codes.castled.allium.moderation;

import codes.castled.allium.PluginStart;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerLoginEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** /lockdown and /maintenance: who is kept out, what they see, and that it lasts across restarts. */
class ServerAccessTest {

    @TempDir
    Path folder;

    private PluginStart plugin;
    private Server server;
    private YamlConfiguration config;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(PluginStart.class);
        server = mock(Server.class);
        config = new YamlConfiguration();
        try (var in = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream("modules/moderation.yml"))) {
            config.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
    }

    private static Player player(String name, String... permissions) {
        Player player = mock(Player.class);
        when(player.getName()).thenReturn(name);
        when(player.getUniqueId()).thenReturn(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)));
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(anyString())).thenAnswer(inv -> List.of(permissions).contains(inv.<String>getArgument(0)));
        return player;
    }

    private static PlayerLoginEvent login(ServerAccess access, Player player) throws Exception {
        PlayerLoginEvent event = new PlayerLoginEvent(player, "localhost", InetAddress.getLoopbackAddress());
        access.onLogin(event);
        return event;
    }

    @Test
    void theShippedTexts() {
        ServerAccess access = new ServerAccess(plugin);
        var lockdown = access.settings(ServerAccess.Mode.LOCKDOWN);
        assertEquals("Server is on lockdown. Please try again later.", lockdown.defaultReason());
        assertFalse(lockdown.kickOnline());
        var maintenance = access.settings(ServerAccess.Mode.MAINTENANCE);
        assertEquals("Server is undergoing maintenance. Please try again later.", maintenance.defaultReason());
        assertTrue(maintenance.kickOnline());
        assertEquals("&cServer is undergoing maintenance. Please try again later.", access.text(ServerAccess.Mode.MAINTENANCE));
        assertEquals("allium.maintenance.bypass", ServerAccess.Mode.MAINTENANCE.bypassPermission());
    }

    @Test
    void lockdownKeepsOutNewPlayersButNotThoseWhoMayBypassIt() throws Exception {
        config.set("moderation.lockdown.allowed", List.of("Builder", "0f0f0f0f-0000-0000-0000-000000000001"));
        ServerAccess access = new ServerAccess(plugin);
        assertEquals(PlayerLoginEvent.Result.ALLOWED, login(access, player("Steve")).getResult(), "off by default");

        assertEquals(0, access.turnOn(ServerAccess.Mode.LOCKDOWN, null, "Console"), "lockdown leaves online players be");
        PlayerLoginEvent steve = login(access, player("Steve"));
        assertEquals(PlayerLoginEvent.Result.KICK_OTHER, steve.getResult());
        assertTrue(steve.getKickMessage().contains("Server is on lockdown. Please try again later."), steve.getKickMessage());
        assertEquals(PlayerLoginEvent.Result.ALLOWED, login(access, player("Mod", "allium.lockdown.bypass")).getResult());
        assertEquals(PlayerLoginEvent.Result.ALLOWED, login(access, player("builder")).getResult(), "names match in any case");
        Player byId = player("Renamed");
        when(byId.getUniqueId()).thenReturn(UUID.fromString("0f0f0f0f-0000-0000-0000-000000000001"));
        assertEquals(PlayerLoginEvent.Result.ALLOWED, login(access, byId).getResult(), "or by UUID");
        assertEquals(PlayerLoginEvent.Result.KICK_OTHER, login(access, player("Maint", "allium.maintenance.bypass")).getResult(),
                "the other mode's bypass does not count");

        assertTrue(access.turnOff(ServerAccess.Mode.LOCKDOWN));
        assertFalse(access.turnOff(ServerAccess.Mode.LOCKDOWN));
        assertEquals(PlayerLoginEvent.Result.ALLOWED, login(access, player("Steve")).getResult());
    }

    @Test
    void maintenanceDisconnectsWhoCannotStayAndAReasonReplacesTheDefault() throws Exception {
        Player steve = player("Steve"), admin = player("Admin", "allium.maintenance.bypass");
        doReturn(List.of(steve, admin)).when(server).getOnlinePlayers();
        ServerAccess access = new ServerAccess(plugin);

        assertEquals(1, access.turnOn(ServerAccess.Mode.MAINTENANCE, "Back at 5pm", "Admin"));
        verify(steve).kickPlayer(contains("Back at 5pm"));
        verify(admin, never()).kickPlayer(anyString());
        assertEquals("&cBack at 5pm", access.text(ServerAccess.Mode.MAINTENANCE));
        assertTrue(login(access, player("Alex")).getKickMessage().contains("Back at 5pm"));

        // Both on: the maintenance text is the one shown.
        access.turnOn(ServerAccess.Mode.LOCKDOWN, null, "Admin");
        assertTrue(login(access, player("Alex")).getKickMessage().contains("Back at 5pm"));
        PlayerLoginEvent bypassOne = login(access, player("Half", "allium.maintenance.bypass"));
        assertTrue(bypassOne.getKickMessage().contains("on lockdown"), "bypassing maintenance alone still meets the lockdown");
    }

    @Test
    void theStateLastsAcrossRestarts() throws Exception {
        ServerAccess access = new ServerAccess(plugin);
        access.turnOn(ServerAccess.Mode.LOCKDOWN, "Bots", "Admin");
        assertTrue(Files.readString(folder.resolve(ServerAccess.STATE_FILE)).contains("Bots"));

        ServerAccess restarted = new ServerAccess(plugin);
        restarted.load();
        ServerAccess.Active on = restarted.active(ServerAccess.Mode.LOCKDOWN);
        assertNotNull(on);
        assertEquals("Bots", on.reason());
        assertEquals("Admin", on.by());
        assertNull(restarted.active(ServerAccess.Mode.MAINTENANCE));

        restarted.turnOff(ServerAccess.Mode.LOCKDOWN);
        ServerAccess again = new ServerAccess(plugin);
        again.load();
        assertNull(again.active(ServerAccess.Mode.LOCKDOWN));

        Files.writeString(folder.resolve(ServerAccess.STATE_FILE), "lockdown: [\n");
        ServerAccess broken = new ServerAccess(plugin);
        broken.load();
        assertNull(broken.active(ServerAccess.Mode.LOCKDOWN), "an unreadable file starts with both off");
    }
}
