package codes.castled.allium.command.explosion;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.explosion.ExplosionSettings;
import codes.castled.allium.explosion.MeteorService;
import codes.castled.allium.explosion.MeteorType;
import codes.castled.allium.explosion.RegenerationService;
import codes.castled.allium.message.LanguageManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MeteorMenuTest {
    private final Player player = mock(Player.class);
    private final Inventory inventory = mock(Inventory.class);
    private final ItemStack[] contents = new ItemStack[45];
    private final MeteorService meteors = mock(MeteorService.class);
    private final TaskScheduler scheduler = mock(TaskScheduler.class);
    private final TaskHandle animation = mock(TaskHandle.class);
    private final TaskHandle launch = mock(TaskHandle.class);
    private final ArgumentCaptor<BooleanSupplier> frame = ArgumentCaptor.forClass(BooleanSupplier.class);
    private final ArgumentCaptor<Runnable> nextTick = ArgumentCaptor.forClass(Runnable.class);
    private final MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
    private MeteorMenu menu;

    @AfterEach
    void resetBukkit() {
        bukkit.close();
    }

    @BeforeEach
    void open() {
        PluginStart plugin = mock(PluginStart.class);
        Server server = mock(Server.class);
        PluginManager plugins = mock(PluginManager.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(plugins);
        LanguageManager language = mock(LanguageManager.class);
        when(language.get(any(Messages.class))).thenAnswer(i -> i.<Messages>getArgument(0).getDefault());
        when(plugin.getMessageManager()).thenReturn(new MessageManager(plugin, language));
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(scheduler.repeatOn(any(), frame.capture(), eq(150L), eq(150L))).thenReturn(animation);
        when(scheduler.runOnServer(nextTick.capture())).thenReturn(launch);

        YamlConfiguration config = new YamlConfiguration();
        config.set("meteor.border-ticks", 3);
        config.set("meteor.default-power", 2);
        config.set("meteor.radii", List.of(2, 4, 6, 8, 10));
        RegenerationService regeneration = mock(RegenerationService.class);
        when(regeneration.settings()).thenReturn(ExplosionSettings.read(config, message -> fail(message)));
        MeteorCommand command = new MeteorCommand(plugin, regeneration, meteors);
        command.enable();
        var listener = ArgumentCaptor.forClass(MeteorMenu.class);
        verify(plugins).registerEvents(listener.capture(), eq(plugin));
        menu = listener.getValue();

        var holder = ArgumentCaptor.forClass(InventoryHolder.class);
        when(server.createInventory(holder.capture(), eq(45), eq("§8Meteor Strike"))).thenReturn(inventory);
        when(inventory.getHolder()).thenAnswer(i -> holder.getValue());
        doAnswer(i -> contents[i.<Integer>getArgument(0)] = i.getArgument(1)).when(inventory).setItem(anyInt(), any());
        InventoryView view = mock(InventoryView.class);
        when(view.getTopInventory()).thenReturn(inventory);
        when(player.getOpenInventory()).thenReturn(view);
        when(player.openInventory(inventory)).thenReturn(view);
        when(player.isOnline()).thenReturn(true);
        doAnswer(i -> {
            InventoryCloseEvent close = mock(InventoryCloseEvent.class);
            when(close.getInventory()).thenReturn(inventory);
            menu.onClose(close);
            return null;
        }).when(player).closeInventory();

        ItemFactory factory = mock(ItemFactory.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(factory);
        when(factory.getItemMeta(any())).thenAnswer(i -> {
            ItemMeta meta = mock(ItemMeta.class);
            when(meta.clone()).thenReturn(meta);
            return meta;
        });
        when(factory.isApplicable(any(ItemMeta.class), any(Material.class))).thenReturn(true);
        when(factory.asMetaFor(any(ItemMeta.class), any(Material.class))).thenAnswer(i -> i.getArgument(0));
        when(factory.updateMaterial(any(), any())).thenAnswer(i -> i.getArgument(1));
        command.execute(new BukkitCommandContext(plugin, command.spec(), player, "meteor", new String[0]));
        verify(player).openInventory(inventory);
    }

    @Test
    void movingOppositeTrailsRecolorInPlaceWithoutTouchingTheControls() {
        assertEquals(Material.FIRE_CHARGE, contents[11].getType());
        assertEquals(Material.BLUE_ICE, contents[13].getType());
        assertEquals(Material.ENDER_EYE, contents[15].getType());
        assertEquals(Material.NETHER_STAR, contents[31].getType());
        verify(contents[21].getItemMeta()).setLore(argThat(lines -> lines.toString().contains("Selected")));
        verify(contents[24].getItemMeta()).setLore(argThat(lines -> lines.toString().contains("10 blocks")));
        ItemStack star = contents[31];
        for (int slot : new int[]{3, 4, 5, 6, 7, 8, 17, 26, 35, 44, 43, 42, 41}) {
            assertEquals(Material.YELLOW_STAINED_GLASS_PANE, contents[slot].getType());
            assertEquals(Material.YELLOW_STAINED_GLASS_PANE, contents[44 - slot].getType());
            assertTrue(frame.getValue().getAsBoolean());
            assertSame(star, contents[31]);
        }
        click(13, ClickType.LEFT);
        assertEquals(Material.WHITE_STAINED_GLASS_PANE, contents[4].getType());
        for (int index = 0; index < 5; index++) {
            assertEquals(Material.SNOWBALL, contents[20 + index].getType());
            assertEquals(index + 1, contents[20 + index].getAmount());
        }
        click(15, ClickType.RIGHT);
        assertEquals(Material.PINK_STAINED_GLASS_PANE, contents[4].getType());
        assertEquals(Material.ENDER_PEARL, contents[22].getType());
        verifyNoInteractions(meteors);
    }

    @Test
    void onlyAPlainLaunchClickCommitsOnceOnTheNextTick() {
        InventoryDragEvent drag = mock(InventoryDragEvent.class);
        when(drag.getInventory()).thenReturn(inventory);
        menu.onDrag(drag);
        verify(drag).setCancelled(true);
        click(31, ClickType.NUMBER_KEY);
        click(31, ClickType.DOUBLE_CLICK);
        click(31, ClickType.SHIFT_LEFT);
        click(76, ClickType.LEFT);
        InventoryClickEvent foreign = mock(InventoryClickEvent.class);
        when(foreign.getInventory()).thenReturn(inventory);
        when(foreign.getWhoClicked()).thenReturn(mock(Player.class));
        when(foreign.getRawSlot()).thenReturn(31);
        when(foreign.getClick()).thenReturn(ClickType.LEFT);
        menu.onClick(foreign);
        verify(foreign).setCancelled(true);
        verify(scheduler, never()).runOnServer(any());
        click(15, ClickType.LEFT);
        click(24, ClickType.LEFT);
        click(31, ClickType.LEFT);
        click(31, ClickType.LEFT);
        click(11, ClickType.LEFT);
        verifyNoInteractions(meteors);
        verify(scheduler).runOnServer(any());
        nextTick.getValue().run();
        verify(player).closeInventory();
        verify(animation).cancel();
        verify(meteors).launch(player, MeteorType.VOID, 5);
    }

    @Test
    void changingTypeKeepsTheSelectedPowerAndUpdatesTheLaunchSummary() {
        click(20, ClickType.LEFT);
        click(13, ClickType.LEFT);
        verify(contents[31].getItemMeta()).setLore(argThat(lines ->
                lines.get(0).contains("Ice") && lines.get(0).endsWith("1")));
        click(31, ClickType.RIGHT);
        nextTick.getValue().run();
        verify(meteors).launch(player, MeteorType.ICE, 1);
    }

    @Test
    void closingDuringTheClickAbortsTheStrike() {
        click(31, ClickType.LEFT);
        player.closeInventory();
        verify(animation).cancel();
        verify(launch).cancel();
        nextTick.getValue().run();
        verifyNoInteractions(meteors);
    }

    @Test
    void quittingCancelsTheAnimationAndAnyLaunch() {
        click(31, ClickType.LEFT);
        PlayerQuitEvent quit = mock(PlayerQuitEvent.class);
        when(quit.getPlayer()).thenReturn(player);
        menu.onQuit(quit);
        verify(animation).cancel();
        verify(launch).cancel();
        nextTick.getValue().run();
        verifyNoInteractions(meteors);
    }

    @Test
    void disablingClosesTheWindowAndInvalidatesPendingWork() {
        click(31, ClickType.LEFT);
        menu.disable();
        verify(player).closeInventory();
        verify(animation).cancel();
        verify(launch).cancel();
        nextTick.getValue().run();
        verifyNoInteractions(meteors);
    }

    private void click(int slot, ClickType button) {
        InventoryClickEvent event = mock(InventoryClickEvent.class);
        when(event.getInventory()).thenReturn(inventory);
        when(event.getWhoClicked()).thenReturn(player);
        when(event.getRawSlot()).thenReturn(slot);
        when(event.getClick()).thenReturn(button);
        menu.onClick(event);
        verify(event).setCancelled(true);
    }
}
