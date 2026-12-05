package codes.castled.allium.addon;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.WorthPrices;
import codes.castled.allium.module.WorthModule;
import codes.castled.allium.worth.WorthService;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/** {@link WorthPrices} from the worth module, priced per item the way {@code /sell} prices it. */
public record CoreWorthPrices(PluginStart plugin) implements WorthPrices {
    @Override
    public Optional<BigDecimal> sellPrice(@Nullable OfflinePlayer seller, ItemStack item) {
        if (item == null || item.getType().isAir()) return Optional.empty();
        if (!(plugin.getModuleManager().getModule("worth") instanceof WorthModule module) || !module.isEnabled()) return Optional.empty();
        WorthService worth = module.worth();
        if (worth == null || worth.refusal(item) != null) return Optional.empty();
        Player online = seller == null ? null : seller.getPlayer();
        BigDecimal multiplier = online != null ? worth.multiplier(online) : worth.settings().multiplier(permission -> false);
        return worth.price(item).filter(price -> price.signum() > 0)
                .map(price -> price.multiply(multiplier).setScale(2, RoundingMode.HALF_UP));
    }
}
