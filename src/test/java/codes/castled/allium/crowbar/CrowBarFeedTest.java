package codes.castled.allium.crowbar;

import codes.castled.allium.PluginStart;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.messaging.Messenger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CrowBarFeedTest {
    @Test
    void sendsFarDisguisedPlayersOnlyToAuthorizedSubscribersAndClearsOnRevocation() {
        var plugin = mock(PluginStart.class);
        var server = mock(Server.class);
        var scheduler = mock(TaskScheduler.class);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(server.getMessenger()).thenReturn(mock(Messenger.class));
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));

        World world = world();
        Player staff = player(world, "Staff", 0);
        Player ordinary = player(world, "Ordinary", 1);
        Player far = player(world, "Disguised", 2000);
        Player vanished = player(world, "Vanished", 6);
        Player hidden = player(world, "Hidden", 5);
        Player elsewhere = player(world(), "Elsewhere", 8);
        Player npc = player(world, "Npc", 9);
        when(npc.hasMetadata("NPC")).thenReturn(true);
        when(far.isSneaking()).thenReturn(true);
        when(far.getInventory().getHelmet()).thenReturn(new ItemStack(Material.CARVED_PUMPKIN));
        when(staff.hasPermission(CrowBarFeed.PERMISSION)).thenReturn(true);
        when(hidden.hasPermission(CrowBarFeed.PERMISSION)).thenReturn(true); // A permission alone does not subscribe the client.
        when(staff.canSee(hidden)).thenReturn(false);
        var vanish = mock(MetadataValue.class);
        when(vanish.asBoolean()).thenReturn(true);
        when(vanished.getMetadata("vanished")).thenReturn(List.of(vanish));
        doReturn(List.of(staff, ordinary, far, vanished, hidden, elsewhere, npc)).when(server).getOnlinePlayers();
        when(staff.getListeningPluginChannels()).thenReturn(Set.of(CrowBarFeed.CHANNEL));

        var tick = ArgumentCaptor.forClass(BooleanSupplier.class);
        var timer = mock(TaskHandle.class);
        when(scheduler.repeatOnServer(tick.capture(), eq(250L), eq(250L))).thenReturn(timer);
        var feed = new CrowBarFeed(plugin, Map.of("disguised", 0x123456));
        feed.start();
        when(ordinary.getListeningPluginChannels()).thenReturn(Set.of(CrowBarFeed.CHANNEL));
        feed.registered(new PlayerRegisterChannelEvent(ordinary, CrowBarFeed.CHANNEL));

        assertTrue(tick.getValue().getAsBoolean());
        var first = snapshot(plugin, staff, 1);
        assertEquals(Set.of("Ordinary", "Disguised"), names(first));
        var entry = first.asList().stream().map(value -> value.getAsJsonObject())
                .filter(value -> value.get("name").getAsString().equals("Disguised")).findFirst().orElseThrow();
        assertEquals(2000, entry.get("x").getAsDouble());
        assertTrue(entry.get("sneaking").getAsBoolean());
        assertTrue(entry.get("wearingPumpkin").getAsBoolean());
        assertEquals(0x123456, entry.get("teamColor").getAsInt());
        verify(ordinary, never()).sendPluginMessage(any(), anyString(), any());
        verify(hidden, never()).sendPluginMessage(any(), anyString(), any());

        when(staff.hasPermission("allium.vanish.see")).thenReturn(true);
        tick.getValue().getAsBoolean();
        assertEquals(Set.of("Ordinary", "Disguised", "Vanished"), names(snapshot(plugin, staff, 2)));
        when(staff.hasPermission(CrowBarFeed.PERMISSION)).thenReturn(false);
        tick.getValue().getAsBoolean();
        assertTrue(snapshot(plugin, staff, 3).isEmpty());
        tick.getValue().getAsBoolean();
        snapshot(plugin, staff, 3);

        feed.close();
        verify(timer).cancel();
        verify(server.getMessenger()).unregisterOutgoingPluginChannel(plugin, CrowBarFeed.CHANNEL);
        assertFalse(tick.getValue().getAsBoolean());
    }

    private static World world() {
        var world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        return world;
    }

    private static Player player(World world, String name, double x) {
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn(name);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, x, 64, 0));
        when(player.isOnline()).thenReturn(true);
        when(player.canSee(any(Player.class))).thenReturn(true);
        when(player.getInventory()).thenReturn(mock(PlayerInventory.class));
        return player;
    }

    private static JsonArray snapshot(PluginStart plugin, Player staff, int packets) {
        var data = ArgumentCaptor.forClass(byte[].class);
        verify(staff, times(packets)).sendPluginMessage(eq(plugin), eq(CrowBarFeed.CHANNEL), data.capture());
        return JsonParser.parseString(new String(data.getValue(), StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("players");
    }

    private static Set<String> names(JsonArray players) {
        return players.asList().stream().map(value -> value.getAsJsonObject().get("name").getAsString())
                .collect(java.util.stream.Collectors.toSet());
    }
}
