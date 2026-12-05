package codes.castled.allium.addon;

import codes.castled.allium.PluginStart;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.module.WorthModule;
import codes.castled.allium.worth.SalePlan;
import codes.castled.allium.worth.WorthService;
import codes.castled.allium.worth.WorthSettings;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CoreWorthPricesTest {
    private final PluginStart plugin = mock(PluginStart.class);
    private final WorthModule module = mock(WorthModule.class);
    private final WorthService worth = mock(WorthService.class);
    private final WorthSettings settings = mock(WorthSettings.class);
    private final ItemStack diamond = mock(ItemStack.class);
    private CoreWorthPrices prices;

    @BeforeEach
    void setUp() {
        ModuleManager modules = mock(ModuleManager.class);
        when(plugin.getModuleManager()).thenReturn(modules);
        when(modules.getModule("worth")).thenAnswer(inv -> module);
        when(module.isEnabled()).thenReturn(true);
        when(module.worth()).thenReturn(worth);
        when(worth.settings()).thenReturn(settings);
        when(settings.multiplier(any())).thenReturn(BigDecimal.ONE);
        when(diamond.getType()).thenReturn(Material.DIAMOND);
        when(worth.price(diamond)).thenReturn(Optional.of(new BigDecimal("12.50")));
        prices = new CoreWorthPrices(plugin);
    }

    @Test
    void onlineSellerGetsTheirMultiplier() {
        Player player = mock(Player.class);
        OfflinePlayer seller = mock(OfflinePlayer.class);
        when(seller.getPlayer()).thenReturn(player);
        when(worth.multiplier(player)).thenReturn(new BigDecimal("2.0"));
        assertEquals(Optional.of(new BigDecimal("25.00")), prices.sellPrice(seller, diamond));
    }

    @Test
    void offlineOrAbsentSellerGetsTheDefaultMultiplier() {
        OfflinePlayer offline = mock(OfflinePlayer.class);
        assertEquals(Optional.of(new BigDecimal("12.50")), prices.sellPrice(offline, diamond));
        assertEquals(Optional.of(new BigDecimal("12.50")), prices.sellPrice(null, diamond));
    }

    @Test
    void refusedUnpricedOrMissingItemsDoNotSell() {
        when(worth.refusal(diamond)).thenReturn(SalePlan.Refusal.NAMED);
        assertEquals(Optional.empty(), prices.sellPrice(null, diamond));

        ItemStack stick = mock(ItemStack.class);
        when(stick.getType()).thenReturn(Material.STICK);
        when(worth.price(stick)).thenReturn(Optional.empty());
        assertEquals(Optional.empty(), prices.sellPrice(null, stick));

        ItemStack air = mock(ItemStack.class);
        when(air.getType()).thenReturn(Material.AIR);
        assertEquals(Optional.empty(), prices.sellPrice(null, air));
        assertEquals(Optional.empty(), prices.sellPrice(null, null));
    }

    @Test
    void nothingSellsWhileTheWorthModuleIsOff() {
        when(module.isEnabled()).thenReturn(false);
        assertEquals(Optional.empty(), prices.sellPrice(null, diamond));
    }
}
