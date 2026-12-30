package codes.castled.allium.creative;

import codes.castled.allium.PluginStart;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.module.EssentialsModule;
import codes.castled.allium.player.PendingGamemodes;
import codes.castled.allium.scheduler.BoundedPools;
import codes.castled.allium.scheduler.TaskScheduler;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CreativeJoinTest {
    private final PluginStart plugin = mock(PluginStart.class);
    private final EssentialsModule essentials = mock(EssentialsModule.class);
    private final Player player = mock(Player.class);
    private final UUID id = UUID.randomUUID();
    private final PersistentDataContainer data = mock(PersistentDataContainer.class);
    private final PlayerInventory inventory = mock(PlayerInventory.class);
    private CreativeManager manager;
    private GameMode current = GameMode.SURVIVAL;

    @BeforeEach
    void setUp() {
        var modules = mock(ModuleManager.class);
        when(modules.getModule("essentials")).thenReturn(essentials);
        when(plugin.getModuleManager()).thenReturn(modules);
        when(plugin.getName()).thenReturn("Allium");
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        var messages = mock(MessageManager.class);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        when(player.getPersistentDataContainer()).thenReturn(data);
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getContents()).thenReturn(new ItemStack[41]);
        when(player.getGameMode()).thenAnswer(call -> current);
        when(player.hasPermission("allium.gamemode.creative")).thenReturn(true);
        when(player.hasPermission("allium.gamemode.creative.own-armor")).thenReturn(true);
        when(player.hasPermission("allium.gamemode.spectator")).thenReturn(true);
        when(data.get(key("last_gamemode"), PersistentDataType.STRING)).thenReturn("CREATIVE");
        when(data.get(key("creative_group"), PersistentDataType.STRING)).thenReturn("creative");
        manager = new CreativeManager(plugin);
    }

    /** Dispatch the same cancellable change that Bukkit fires before committing a player's new mode. */
    private boolean joinAndStillPending(Path dir, GameMode mode) {
        var server = mock(Server.class);
        var plugins = mock(PluginManager.class);
        var scheduler = mock(TaskScheduler.class);
        when(server.getPluginManager()).thenReturn(plugins);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(scheduler.boundedPool(any(), anyInt(), anyInt()))
                .thenAnswer(call -> BoundedPools.create("CreativeJoin", 1, 8));
        doAnswer(call -> {
            var event = new PlayerGameModeChangeEvent(player, call.getArgument(0));
            manager.prepareSwap(event);
            manager.applySwap(event);
            if (!event.isCancelled()) current = event.getNewGameMode();
            return null;
        }).when(player).setGameMode(any());
        try (var pending = PendingGamemodes.start(plugin)) {
            pending.queueIfOffline(id, "Builder", mode, "Staff", false).join();
            when(essentials.hasPendingGamemode(id)).thenAnswer(call -> pending.has(id));
            var join = new PlayerJoinEvent(player, "");
            manager.onJoin(join);
            pending.onJoin(join);
            manager.rememberJoinedMode(join);
            return pending.has(id);
        }
    }

    @ParameterizedTest
    @EnumSource(value = GameMode.class, names = {"CREATIVE", "SPECTATOR"})
    void queuedModeSuppressesStaffRestoreButStillReconcilesForcedSurvival(GameMode last, @TempDir Path dir) {
        when(data.get(key("last_gamemode"), PersistentDataType.STRING)).thenReturn(last.name());
        assertFalse(joinAndStillPending(dir, GameMode.SURVIVAL));

        verify(player, never()).setGameMode(any());
        verify(data).set(key("last_gamemode"), PersistentDataType.STRING, "SURVIVAL");
        verify(inventory).setContents(any(ItemStack[].class));
        verify(data).set(key("creative_group"), PersistentDataType.STRING, "survival");
        verify(data).set(eq(key("creative_stash_creative")), eq(PersistentDataType.BYTE_ARRAY), any(byte[].class));
    }

    @Test
    void normalJoinStillRestoresStaffMode() {
        manager.onJoin(new PlayerJoinEvent(player, ""));
        verify(player).setGameMode(GameMode.CREATIVE);
    }

    @Test
    void leavingCreativeSwapsOnceAndRecordsTheNewModeBeforeQuit(@TempDir Path dir) {
        current = GameMode.CREATIVE;
        assertFalse(joinAndStillPending(dir, GameMode.SURVIVAL));
        assertEquals(GameMode.SURVIVAL, current);
        verify(inventory).setContents(any(ItemStack[].class));
        verify(data).set(eq(key("creative_stash_creative")), eq(PersistentDataType.BYTE_ARRAY), any(byte[].class));
        verify(data).remove(key("creative_stash_survival"));
        verify(data).set(key("creative_group"), PersistentDataType.STRING, "survival");
        verify(data).set(key("last_gamemode"), PersistentDataType.STRING, "SURVIVAL");

        current = GameMode.ADVENTURE;
        manager.onQuit(new PlayerQuitEvent(player, ""));
        verify(data).set(key("last_gamemode"), PersistentDataType.STRING, "ADVENTURE");
    }

    @Test
    void enteringCreativeLoadsOnlyTheCreativeInventory(@TempDir Path dir) {
        when(data.get(key("last_gamemode"), PersistentDataType.STRING)).thenReturn("SURVIVAL");
        when(data.get(key("creative_group"), PersistentDataType.STRING)).thenReturn("survival");
        assertFalse(joinAndStillPending(dir, GameMode.CREATIVE));
        assertEquals(GameMode.CREATIVE, current);
        verify(inventory).setContents(any(ItemStack[].class));
        verify(data).set(eq(key("creative_stash_survival")), eq(PersistentDataType.BYTE_ARRAY), any(byte[].class));
        verify(data).remove(key("creative_stash_creative"));
        verify(data).set(key("creative_group"), PersistentDataType.STRING, "creative");
        verify(data).set(key("last_gamemode"), PersistentDataType.STRING, "CREATIVE");
    }

    @Test
    void damagedIncomingInventoryBlocksTheChangeAndPreservesBothInventories(@TempDir Path dir) {
        current = GameMode.CREATIVE;
        when(data.get(key("creative_stash_survival"), PersistentDataType.BYTE_ARRAY)).thenReturn(new byte[]{1, 2});
        assertTrue(joinAndStillPending(dir, GameMode.SURVIVAL), "failed swaps must leave the assignment pending");
        assertEquals(GameMode.CREATIVE, current);
        verify(data).set(key("last_gamemode"), PersistentDataType.STRING, "CREATIVE");
        verify(inventory, never()).setContents(any(ItemStack[].class));
        verify(data, never()).remove(key("creative_stash_survival"));
        verify(data, never()).set(eq(key("creative_stash_creative")), eq(PersistentDataType.BYTE_ARRAY), any(byte[].class));
    }

    private static NamespacedKey key(String value) {
        return NamespacedKey.fromString("allium:" + value);
    }
}
