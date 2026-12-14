package codes.castled.allium.minecraft;

import codes.castled.allium.brigadier.NativeEnchanting.Outcome;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import java.util.ArrayList;
import java.util.List;

/**
 * Enchantments once they are data-driven and the registry is looked up with {@code lookupOrThrow}
 * (1.21.2+): the game's own supported items, exclusive sets and maximum levels decide what is safe.
 * Holders are matched by {@code getRegisteredName}, which reads the same on 1.21.x and 26.x, and the
 * held item is compared by {@code getItem()}, because 26.x's {@code ItemStack.is} overloads differ.
 */
public final class MinecraftEnchanting implements MinecraftNativePlatform.Enchanting {
    public static final MinecraftEnchanting INSTANCE = new MinecraftEnchanting();

    private MinecraftEnchanting() {}

    @Override
    public List<String> ids(MinecraftServer server) {
        List<String> ids = new ArrayList<String>();
        registry(server).listElements().forEach(holder -> ids.add(holder.getRegisteredName()));
        return ids;
    }

    @Override
    public Outcome apply(ServerPlayer player, ItemStack held, String id, int level, boolean unsafe) {
        Holder<Enchantment> holder = null;
        for (Holder.Reference<Enchantment> candidate : (Iterable<Holder.Reference<Enchantment>>) registry(player.level().getServer()).listElements()::iterator) {
            if (candidate.getRegisteredName().equals(id)) holder = candidate;
        }
        if (holder == null) return Outcome.of(Outcome.Kind.UNKNOWN, id, null);
        final Holder<Enchantment> chosen = holder;
        if (level == 0) {
            EnchantmentHelper.updateEnchantments(held, change -> change.set(chosen, 0));
            return Outcome.of(Outcome.Kind.REMOVED, id, null);
        }
        int applied = level;
        boolean capped = false;
        if (!unsafe) {
            if (held.getItem() != Items.ENCHANTED_BOOK && !chosen.value().canEnchant(held)) return Outcome.of(Outcome.Kind.NOT_APPLICABLE, id, null);
            ItemEnchantments current = EnchantmentHelper.getEnchantmentsForCrafting(held);
            for (Holder<Enchantment> other : current.keySet()) {
                if (!other.equals(chosen) && !Enchantment.areCompatible(chosen, other)) {
                    return new Outcome(Outcome.Kind.CONFLICT, 0, false, id, null, other.getRegisteredName());
                }
            }
            int max = chosen.value().getMaxLevel();
            if (applied > max) {
                applied = max;
                capped = true;
            }
        }
        final int finalLevel = applied;
        EnchantmentHelper.updateEnchantments(held, change -> change.set(chosen, finalLevel));
        return new Outcome(Outcome.Kind.APPLIED, finalLevel, capped, id, null, null);
    }

    private static HolderLookup.RegistryLookup<Enchantment> registry(MinecraftServer server) {
        return server.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
    }
}
