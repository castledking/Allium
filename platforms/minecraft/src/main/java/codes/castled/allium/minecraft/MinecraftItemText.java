package codes.castled.allium.minecraft;

import com.mojang.serialization.Codec;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerPlayer;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.List;

/** Item names and lore from 1.20.5: the custom_name and lore data components. */
public final class MinecraftItemText implements MinecraftNativePlatform.ItemText {
    @Override
    public Component customName(ItemStack stack) {
        return stack.get(DataComponents.CUSTOM_NAME);
    }

    @Override
    public void setCustomName(ItemStack stack, Component name) {
        if (name == null) stack.remove(DataComponents.CUSTOM_NAME);
        else stack.set(DataComponents.CUSTOM_NAME, name);
    }

    @Override
    public List<Component> lore(ItemStack stack) {
        ItemLore lore = stack.get(DataComponents.LORE);
        return lore == null ? new ArrayList<>() : new ArrayList<>(lore.lines());
    }

    @Override
    public void setLore(ItemStack stack, List<Component> lines) {
        if (lines.isEmpty()) stack.remove(DataComponents.LORE);
        else stack.set(DataComponents.LORE, new ItemLore(lines));
    }

    /** The item's changed components in /give syntax, such as {@code [minecraft:enchantments={...}]}. */
    @Override
    public String rawData(ItemStack stack, ServerPlayer holder) {
        DataComponentPatch patch = stack.getComponentsPatch();
        if (patch.isEmpty()) return "";
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, holder.level().registryAccess());
        List<String> parts = new ArrayList<>();
        for (Map.Entry<DataComponentType<?>, Optional<?>> entry : patch.entrySet()) {
            String key = String.valueOf(BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(entry.getKey()));
            if (entry.getValue().isEmpty()) {
                parts.add("!" + key);
                continue;
            }
            @SuppressWarnings("unchecked")
            Codec<Object> codec = (Codec<Object>) entry.getKey().codec();
            if (codec == null) continue; // kept only in memory, never saved
            codec.encodeStart(ops, entry.getValue().get()).result().ifPresent(tag -> parts.add(key + "=" + tag));
        }
        return parts.isEmpty() ? "" : "[" + String.join(",", parts) + "]";
    }
}
