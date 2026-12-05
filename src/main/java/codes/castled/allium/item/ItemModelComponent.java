package codes.castled.allium.item;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;

/** Access to item_model on 1.21.2+ while building against Spigot 1.20. */
final class ItemModelComponent {
    private static final Method GET = find("getItemModel");
    private static final Method SET = find("setItemModel", NamespacedKey.class);

    private ItemModelComponent() {
    }

    static boolean supported() {
        return GET != null && SET != null;
    }

    @Nullable
    static NamespacedKey get(ItemMeta meta) {
        if (GET == null) return null;
        try {
            return (NamespacedKey) GET.invoke(meta);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not read item_model", e);
        }
    }

    static void set(ItemMeta meta, NamespacedKey model) {
        if (SET == null) return;
        try {
            SET.invoke(meta, model);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not write item_model", e);
        }
    }

    @Nullable
    private static Method find(String name, Class<?>... parameters) {
        try {
            return ItemMeta.class.getMethod(name, parameters);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }
}
