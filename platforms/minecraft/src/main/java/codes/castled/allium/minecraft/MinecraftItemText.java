package codes.castled.allium.minecraft;

import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerPlayer;
import java.util.Optional;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** Item names and lore from 1.20.5: the custom_name and lore data components. */
public final class MinecraftItemText implements MinecraftNativePlatform.ItemText {
    @Override
    public String powerTool(ItemStack stack) {
        var data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? null : data.copyTag().getString(TOOL_KEY).orElse(null);
    }

    @Override
    public void powerTool(ItemStack stack, String data) {
        net.minecraft.world.item.component.CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            if (data == null) tag.remove(TOOL_KEY);
            else tag.putString(TOOL_KEY, data);
        });
    }

    @Override
    public boolean hasSkullOwner(ItemStack stack) {
        return stack.get(DataComponents.PROFILE) != null;
    }

    @Override
    public void setSkullOwner(ItemStack stack, String name) {
        stack.set(DataComponents.PROFILE, ResolvableProfile.createUnresolved(name));
    }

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
        // The patch's own codec writes {"minecraft:lore": [...], "!minecraft:food": {}}: one key per
        // changed component, removed ones marked with '!'. It reads the same on every version.
        RegistryOps<Tag> ops = holder.level().registryAccess().createSerializationContext(NbtOps.INSTANCE);
        Optional<Tag> encoded = DataComponentPatch.CODEC.encodeStart(ops, patch).result();
        if (!encoded.isPresent() || !(encoded.get() instanceof CompoundTag)) return "";
        CompoundTag components = (CompoundTag) encoded.get();
        List<String> parts = new ArrayList<>();
        for (String key : new TreeSet<>(components.keySet())) {
            if (key.startsWith("!")) parts.add(key);
            else parts.add(key + "=" + components.get(key));
        }
        return parts.isEmpty() ? "" : "[" + String.join(",", parts) + "]";
    }
}
