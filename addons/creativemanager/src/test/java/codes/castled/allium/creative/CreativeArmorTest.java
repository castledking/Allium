package codes.castled.allium.creative;

import codes.castled.allium.PluginStart;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.TaskScheduler;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CreativeArmorTest {

    @ParameterizedTest
    @ValueSource(strings = {"own-armor", "bypass", "*"})
    void anExemptPlayerAlreadyWearingIssuedArmorCanRemoveIt(String exemption) {
        var plugin = mock(PluginStart.class);
        when(plugin.getName()).thenReturn("Allium");
        var config = new YamlConfiguration();
        config.set("creative-manager.message-cooldown-seconds", 0);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        var scheduler = mock(TaskScheduler.class);
        when(plugin.getScheduler()).thenReturn(scheduler);
        var messages = mock(MessageManager.class);
        when(plugin.getMessageManager()).thenReturn(messages);

        var manager = new CreativeManager(plugin);
        var player = mock(Player.class);
        when(player.getGameMode()).thenReturn(GameMode.CREATIVE);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getLocation()).thenReturn(new Location(null, 0, 0, 0));
        when(player.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        when(player.isOnline()).thenReturn(true);
        when(player.isOp()).thenReturn(exemption.equals("*"));
        when(player.hasPermission(anyString())).thenAnswer(call -> {
            String node = call.getArgument(0);
            return exemption.equals("*") || node.equals(CreativeManager.PERMISSION_PREFIX + exemption)
                    || node.equals(CreativeManager.PERMISSION_PREFIX + "use");
        });
        var inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        var helmet = mock(ItemStack.class);
        when(helmet.getType()).thenReturn(Material.LEATHER_HELMET);
        var meta = mock(ItemMeta.class);
        when(helmet.getItemMeta()).thenReturn(meta);
        var tags = mock(PersistentDataContainer.class);
        when(meta.getPersistentDataContainer()).thenReturn(tags);
        when(tags.has(new NamespacedKey(plugin, "creative_armor"), PersistentDataType.BYTE)).thenReturn(true);
        var contents = new ItemStack[41];
        contents[39] = helmet;
        when(inventory.getContents()).thenReturn(contents);
        var event = mock(InventoryCreativeEvent.class);
        when(event.getWhoClicked()).thenReturn(player);
        when(event.getSlotType()).thenReturn(InventoryType.SlotType.ARMOR);
        when(event.getCurrentItem()).thenReturn(helmet);

        manager.onCreativeMenu(event);
        verify(messages, never()).send(eq(player), eq(Messages.CREATIVE_RESTRICTED), any(String[].class));
        verify(event).setCancelled(true);
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runOnServer(task.capture());
        task.getValue().run();
        verify(inventory).setContents(contents);
        assertNull(contents[39], "the issued helmet should disappear after the client click is reconciled");
    }
}
