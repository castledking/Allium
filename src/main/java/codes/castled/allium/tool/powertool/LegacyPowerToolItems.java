package codes.castled.allium.tool.powertool;

import codes.castled.allium.item.ItemService;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Recognizes the pre-recode items backed by current powertool definitions. */
final class LegacyPowerToolItems {
    private static final NamespacedKey HANDCUFFS_MARKER = new NamespacedKey("allium", "handcuffs_item");
    private static final UUID HANDCUFFS_SPEED_MODIFIER = new UUID(0, 0);

    private LegacyPowerToolItems() {
    }

    @Nullable
    static String identify(@Nullable ItemStack stack) {
        if (stack == null || (stack.getType() != Material.FISHING_ROD && stack.getType() != Material.BLAZE_ROD)
                || !stack.hasItemMeta()) return null;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return null;
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc.has(ItemService.KEY_BEHAVIOR_ID, PersistentDataType.STRING)
                || pdc.has(ItemService.KEY_SIGNATURE, PersistentDataType.STRING)) return null;

        String customId = pdc.get(ItemService.KEY_LEGACY_CUSTOM_ITEM_ID, PersistentDataType.STRING);
        if (stack.getType() == Material.BLAZE_ROD) {
            return "spawner_changer".equals(customId) ? customId : null;
        }
        if (stack.getAmount() != 1) return null;

        String nexoId = pdc.get(ItemService.KEY_LEGACY_NEXO_ID, PersistentDataType.STRING);
        String customFamily = cuffsFamily(customId);
        String nexoFamily = cuffsFamily(nexoId);
        if (customId != null) {
            return nexoId == null || (customFamily != null && customFamily.equals(nexoFamily)) ? customFamily : null;
        }
        if (nexoId != null) return nexoFamily;
        Byte marker = pdc.get(HANDCUFFS_MARKER, PersistentDataType.BYTE);
        return marker != null && marker == 1 ? "handcuffs" : null;
    }

    @Nullable
    private static String cuffsFamily(@Nullable String id) {
        if (id == null) return null;
        return switch (id) {
            case "handcuffs", "handcuffs_restrained" -> "handcuffs";
            case "claim_handcuffs", "claim_handcuffs_restrained" -> "claim_handcuffs";
            default -> null;
        };
    }

    @SuppressWarnings("deprecation")
    static void normalizeCuffs(ItemStack stack) {
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return;
        meta.setUnbreakable(true);
        meta.addItemFlags(ItemFlag.HIDE_UNBREAKABLE);
        if (Bukkit.getServer() != null) {
            Attribute speed = Registry.ATTRIBUTE.get(NamespacedKey.minecraft("movement_speed"));
            if (speed == null) speed = Registry.ATTRIBUTE.get(NamespacedKey.minecraft("generic.movement_speed"));
            Collection<AttributeModifier> modifiers = speed == null ? null : meta.getAttributeModifiers(speed);
            if (modifiers != null) {
                for (AttributeModifier modifier : List.copyOf(modifiers)) {
                    if (HANDCUFFS_SPEED_MODIFIER.equals(modifier.getUniqueId())) meta.removeAttributeModifier(speed, modifier);
                }
            }
        }
        stack.setItemMeta(meta);
    }
}
