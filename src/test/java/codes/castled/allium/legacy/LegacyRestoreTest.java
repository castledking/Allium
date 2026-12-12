package codes.castled.allium.legacy;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.UnsafeValues;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Legacy /restore: snapshots on disk, newest first, pruning, restoring parts and the offline queue. */
class LegacyRestoreTest {
    @TempDir
    Path dir;

    private Server previousBukkitServer;
    JavaPlugin plugin;
    Server server;
    LegacyMessageManager messages;
    YamlConfiguration config;
    LegacyRestore restore;
    final Map<UUID, Player> online = new HashMap<>();

    /** Items as "TYPE x AMOUNT", so the tests need no item serialization from a real server. */
    static final LegacyRestore.ItemCodec CODEC = new LegacyRestore.ItemCodec() {
        @Override public void write(ConfigurationSection section, String key, ItemStack item) {
            section.set(key, item.getType().name() + " x " + item.getAmount());
        }

        @Override public ItemStack read(ConfigurationSection section, String key) {
            String[] parts = section.getString(key).split(" x ");
            return new ItemStack(Material.valueOf(parts[0]), Integer.parseInt(parts[1]));
        }
    };

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(JavaPlugin.class);
        server = mock(Server.class);
        ItemFactory itemFactory = mock(ItemFactory.class);
        UnsafeValues unsafe = mock(UnsafeValues.class);
        when(itemFactory.getItemMeta(any(Material.class))).thenAnswer(i -> mock(ItemMeta.class));
        when(itemFactory.isApplicable(any(ItemMeta.class), any(Material.class))).thenReturn(true);
        when(itemFactory.asMetaFor(any(ItemMeta.class), any(Material.class))).thenAnswer(i -> i.getArgument(0));
        when(unsafe.getDataVersion()).thenReturn(1343);
        when(server.getItemFactory()).thenReturn(itemFactory);
        when(server.getUnsafe()).thenReturn(unsafe);
        previousBukkitServer = Bukkit.getServer();
        setBukkitServer(server);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("LegacyRestoreTest"));
        when(plugin.getServer()).thenReturn(server);
        when(server.getPlayer(any(UUID.class))).thenAnswer(i -> online.get(i.<UUID>getArgument(0)));
        doReturn(new ArrayList<>(online.values())).when(server).getOnlinePlayers();
        messages = mock(LegacyMessageManager.class);
        config = new YamlConfiguration();
        restore = new LegacyRestore(plugin, messages, () -> config, (sender, name) -> null, (sender, player) -> true);
        restore.codec = CODEC;
        restore.reload();
    }

    @AfterEach
    void restoreBukkitServer() throws Exception {
        setBukkitServer(previousBukkitServer);
    }

    private static void setBukkitServer(Server server) throws Exception {
        var field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, server);
    }

    /** A player holding 5 stone in hotbar slot 0, 2 dirt in slot 9, a helmet, an apple in the ender chest. */
    Player player(String name) {
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getItem(anyInt())).thenAnswer(i -> {
            int slot = i.getArgument(0);
            return slot == 0 ? new ItemStack(Material.STONE, 5) : slot == 9 ? new ItemStack(Material.DIRT, 2) : null;
        });
        when(inventory.getArmorContents()).thenReturn(new ItemStack[]{null, null, null, new ItemStack(Material.DIAMOND_HELMET, 1)});
        when(inventory.getItemInOffHand()).thenReturn(new ItemStack(Material.AIR));
        when(inventory.getHeldItemSlot()).thenReturn(3);
        when(player.getInventory()).thenReturn(inventory);
        Inventory ender = mock(Inventory.class);
        ItemStack[] chest = new ItemStack[27];
        chest[0] = new ItemStack(Material.APPLE, 4);
        when(ender.getContents()).thenReturn(chest);
        when(ender.getSize()).thenReturn(27);
        when(player.getEnderChest()).thenReturn(ender);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, 1.5, 64, -2.5, 90F, 10F));
        when(player.getLevel()).thenReturn(5);
        when(player.getExp()).thenReturn(0.5F);
        when(player.getTotalExperience()).thenReturn(60);
        return player;
    }

    @Test
    void snapshotsRoundTripTheInventoryExperienceAndPlace() throws Exception {
        Player alex = player("Alex");
        restore.snapshot(alex, LegacyRestore.Reason.DEATH);
        List<String> history = restore.history(alex.getUniqueId());
        assertEquals(1, history.size());
        assertTrue(history.get(0).endsWith("-DEATH"), history.toString());

        LegacyRestore.Snapshot snapshot = restore.load(alex.getUniqueId(), history.get(0));
        assertEquals("Alex", snapshot.name);
        assertEquals(Material.STONE, snapshot.storage[0].getType());
        assertEquals(5, snapshot.storage[0].getAmount());
        assertEquals(Material.DIRT, snapshot.storage[9].getType());
        assertNull(snapshot.storage[1]);
        assertEquals(Material.DIAMOND_HELMET, snapshot.armor[3].getType());
        assertNull(snapshot.offhand, "air is not kept");
        assertEquals(Material.APPLE, snapshot.ender[0].getType());
        assertEquals(5, snapshot.level);
        assertEquals(0.5F, snapshot.exp);
        assertEquals(60, snapshot.total);
        assertEquals(3, snapshot.heldSlot);
        assertEquals("world", snapshot.world);
        assertEquals(-2.5, snapshot.z);
        assertEquals(90F, snapshot.yaw);
    }

    @Test
    void historyIsNewestFirstAndPrunedToTheCapAndRetention() throws Exception {
        config.set("restore.max-snapshots-per-player", 3);
        restore.reload();
        Player alex = player("Alex");
        for (LegacyRestore.Reason reason : new LegacyRestore.Reason[]{LegacyRestore.Reason.LOGIN, LegacyRestore.Reason.AUTOSAVE,
                LegacyRestore.Reason.WORLD_CHANGE, LegacyRestore.Reason.GAMEMODE_CHANGE, LegacyRestore.Reason.LOGOUT}) {
            restore.snapshot(alex, reason);
        }
        List<String> history = restore.history(alex.getUniqueId());
        assertEquals(3, history.size(), history.toString());
        assertTrue(history.get(0).endsWith("-LOGOUT"));
        assertTrue(history.get(2).endsWith("-WORLD_CHANGE"));

        // An old snapshot past retention-days goes on the next prune.
        File old = new File(restore.folder(alex.getUniqueId()), "0000000000001-DEATH.yml");
        assertTrue(old.createNewFile());
        restore.prune(alex.getUniqueId(), System.currentTimeMillis());
        assertFalse(old.exists());
    }

    @Test
    void triggersFollowSnapshotOnAndTheModuleSwitch() {
        config.set("restore.snapshot-on", List.of("death"));
        restore.reload();
        Player alex = player("Alex");
        restore.onQuit(new org.bukkit.event.player.PlayerQuitEvent(alex, "bye"));
        assertTrue(restore.history(alex.getUniqueId()).isEmpty(), "logout is not a trigger");

        config.set("modules.restore", false);
        config.set("restore.snapshot-on", List.of("death", "logout"));
        restore.reload();
        restore.onQuit(new org.bukkit.event.player.PlayerQuitEvent(alex, "bye"));
        assertTrue(restore.history(alex.getUniqueId()).isEmpty(), "the module is off");
    }

    @Test
    void restoringAPartReplacesOnlyThatPart() throws Exception {
        Player alex = player("Alex");
        restore.snapshot(alex, LegacyRestore.Reason.DEATH);
        LegacyRestore.Snapshot snapshot = restore.load(alex.getUniqueId(), restore.history(alex.getUniqueId()).get(0));
        PlayerInventory inventory = alex.getInventory();

        restore.apply(alex, snapshot, LegacyRestore.Part.ARMOR);
        verify(inventory).setArmorContents(any());
        verify(inventory).setItemInOffHand(isNull());
        verify(inventory, never()).setItem(anyInt(), any());
        verify(alex, never()).setLevel(anyInt());

        restore.apply(alex, snapshot, LegacyRestore.Part.INVENTORY);
        ArgumentCaptor<ItemStack> items = ArgumentCaptor.forClass(ItemStack.class);
        verify(inventory, times(36)).setItem(anyInt(), items.capture());
        assertEquals(Material.STONE, items.getAllValues().get(0).getType());
        verify(inventory).setHeldItemSlot(3);

        restore.apply(alex, snapshot, LegacyRestore.Part.XP);
        verify(alex).setLevel(5);
        verify(alex).setTotalExperience(60);
        verify(alex.getEnderChest(), never()).setContents(any());

        restore.apply(alex, snapshot, LegacyRestore.Part.ENDER);
        ArgumentCaptor<ItemStack[]> chest = ArgumentCaptor.forClass(ItemStack[].class);
        verify(alex.getEnderChest()).setContents(chest.capture());
        assertEquals(Material.APPLE, chest.getValue()[0].getType());
    }

    @Test
    void anOfflineOwnersRestoreWaitsForTheirNextJoinAndAppliesOnce() throws Exception {
        Player alex = player("Alex");
        restore.snapshot(alex, LegacyRestore.Reason.DEATH);
        LegacyRestore.Snapshot snapshot = restore.load(alex.getUniqueId(), restore.history(alex.getUniqueId()).get(0));
        Player staff = player("Staff");

        restore.restore(staff, snapshot, LegacyRestore.Part.XP);
        assertTrue(restore.pendingFile(alex.getUniqueId()).exists());
        verify(messages).send(eq(staff), eq("restore.queued"), anyString(), eq("{player}"), eq("Alex"), eq("{parts}"), eq("experience"));
        verify(alex, never()).setLevel(anyInt());

        restore.applyPending(alex);
        verify(alex).setLevel(5);
        assertFalse(restore.pendingFile(alex.getUniqueId()).exists(), "applied once");
        verify(messages).send(eq(alex), eq("restore.pending-applied"), anyString(), eq("{parts}"), eq("experience"));
        restore.applyPending(alex);
        verify(alex, times(1)).setLevel(anyInt());
    }

    @Test
    void anOnlineOwnerIsRestoredAtOnceAndBothAreTold() throws Exception {
        Player alex = player("Alex");
        online.put(alex.getUniqueId(), alex);
        restore.snapshot(alex, LegacyRestore.Reason.DEATH);
        LegacyRestore.Snapshot snapshot = restore.load(alex.getUniqueId(), restore.history(alex.getUniqueId()).get(0));
        Player staff = player("Staff");

        restore.restore(staff, snapshot, LegacyRestore.Part.ALL);
        verify(alex).closeInventory();
        verify(alex).setLevel(5);
        verify(alex.getInventory()).setArmorContents(any());
        verify(messages).send(eq(alex), eq("restore.applied"), anyString(), eq("{parts}"), eq(LegacyRestore.Part.ALL.label),
                eq("{reason}"), eq("death"), eq("{time}"), anyString());
        verify(messages).send(eq(staff), eq("restore.applied-other"), anyString(), eq("{player}"), eq("Alex"),
                eq("{parts}"), eq(LegacyRestore.Part.ALL.label));
    }

    @Test
    void titlesFitThe32CharacterLimitOfOldClients() {
        assertEquals("Restore: Alex", LegacyRestore.title("Restore: Alex"));
        assertEquals(32, LegacyRestore.title("gamemode change: SomeVeryLongName_1").length());
    }
}
