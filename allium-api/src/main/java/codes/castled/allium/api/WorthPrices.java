package codes.castled.allium.api;

import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Bukkit service with Allium's sell prices from {@code worth.yml}, for shops and storage plugins that
 * sell items for players: {@code Bukkit.getServicesManager().load(WorthPrices.class)}. Callable from
 * any thread. Added in API 1.10.
 */
public interface WorthPrices {
    /**
     * What one of {@code item} sells for, as {@code /sell} pays it: its {@code worth.yml} price (a custom
     * item's owner sets its own), times the seller's {@code allium.sell.multiplier.<name>} multiplier
     * while they are online; an offline or absent seller gets the {@code default} multiplier. Empty
     * when the item may not be sold (no price, renamed, made in creative mode, a filled container)
     * or the worth module is off.
     */
    Optional<BigDecimal> sellPrice(@Nullable OfflinePlayer seller, ItemStack item);
}
