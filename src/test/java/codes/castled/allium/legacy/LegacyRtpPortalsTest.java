package codes.castled.allium.legacy;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LegacyRtpPortalsTest {
    @TempDir Path folder;

    @Test
    void walkingInSearchesOnTheNextTickAndTeleportsToTheNamedWorld() throws Exception {
        Files.writeString(folder.resolve("rtp.yml"), """
                default-location: wild
                locations:
                  wild:
                    world: wilderness
                    center: {x: 50, z: 50}
                    max-range: 20
                portals:
                  west.gate:
                    world: lobby
                    from: {x: 2, y: 5, z: 2}
                    to: {x: 0, y: 4, z: 0}
                """);
        JavaPlugin plugin = mock(JavaPlugin.class);
        Server server = mock(Server.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        LegacyBukkitRuntime runtime = mock(LegacyBukkitRuntime.class);
        Player player = mock(Player.class);
        World lobby = mock(World.class);
        World wilderness = mock(World.class);
        WorldBorder border = mock(WorldBorder.class);
        Block ground = mock(Block.class);
        Block air = mock(Block.class);
        Location outside = new Location(lobby, 3, 4, 1);
        Location inside = new Location(lobby, 2, 4, 1);
        UUID playerId = UUID.randomUUID();
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        when(plugin.getServer()).thenReturn(server);
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getWorld("wilderness")).thenReturn(wilderness);
        when(lobby.getName()).thenReturn("lobby");
        when(wilderness.getWorldBorder()).thenReturn(border);
        when(wilderness.getMaxHeight()).thenReturn(256);
        when(wilderness.getHighestBlockYAt(anyInt(), anyInt())).thenReturn(4);
        when(wilderness.getBlockAt(anyInt(), anyInt(), anyInt()))
                .thenAnswer(call -> call.getArgument(1, Integer.class) == 3 ? ground : air);
        when(ground.getType()).thenReturn(Material.STONE);
        when(air.getType()).thenReturn(Material.AIR);
        when(border.getCenter()).thenReturn(new Location(wilderness, 0, 0, 0));
        when(border.getSize()).thenReturn(1000.0);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(LegacyRtpPortals.USE)).thenReturn(true);
        when(runtime.canUseRtpPortal(player)).thenReturn(true);

        LegacyRtpPortals portals = new LegacyRtpPortals(plugin, runtime, world -> null);
        portals.reload();
        portals.onMove(new PlayerTeleportEvent(player, outside, inside, PlayerTeleportEvent.TeleportCause.COMMAND));
        portals.onMove(new PlayerMoveEvent(player, inside, new Location(lobby, 1, 4, 1)));
        verifyNoInteractions(scheduler);

        when(player.getLocation()).thenReturn(inside);
        portals.onMove(new PlayerMoveEvent(player, outside, inside));
        ArgumentCaptor<Runnable> tick = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTask(eq(plugin), tick.capture());
        verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        tick.getValue().run();

        ArgumentCaptor<Location> landing = ArgumentCaptor.forClass(Location.class);
        verify(player).teleport(landing.capture(), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        assertSame(wilderness, landing.getValue().getWorld());
        assertEquals(4, landing.getValue().getBlockY());
        assertTrue(Math.abs(landing.getValue().getX() - 50) <= 20);
        assertTrue(Math.abs(landing.getValue().getZ() - 50) <= 20);

        portals.onMove(new PlayerMoveEvent(player, outside, inside));
        verifyNoMoreInteractions(scheduler);
    }
}
