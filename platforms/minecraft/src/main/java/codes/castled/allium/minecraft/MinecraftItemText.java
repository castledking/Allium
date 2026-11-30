package codes.castled.allium.minecraft;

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
}
