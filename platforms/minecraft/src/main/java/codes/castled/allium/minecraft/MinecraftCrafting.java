package codes.castled.allium.minecraft;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The crafting table once recipes take a {@code CraftingInput} (1.21.2+): the server's own recipe for a
 * full grid. {@code assemble} takes a registry lookup on 1.21.x and not on 26.x, so it is found by name,
 * which both NeoForge and unobfuscated 26.x keep.
 */
public final class MinecraftCrafting implements MinecraftNativePlatform.Crafting {
    private final Method assemble;

    private MinecraftCrafting(Method assemble) {
        this.assemble = assemble;
    }

    /** Null on game versions whose recipes have other members. */
    public static MinecraftCrafting forThisVersion() {
        try {
            ServerLevel.class.getMethod("recipeAccess");
            CraftingInput.class.getMethod("of", int.class, int.class, List.class);
            for (Method method : CraftingRecipe.class.getMethods()) {
                if (method.getName().equals("assemble") && method.getParameterTypes().length <= 2) return new MinecraftCrafting(method);
            }
            return null;
        } catch (NoSuchMethodException | LinkageError older) {
            return null;
        }
    }

    @Override
    public ItemStack craft(ServerPlayer player, ItemStack item, int size) {
        ServerLevel level = (ServerLevel) player.level();
        List<ItemStack> grid = new ArrayList<ItemStack>();
        for (int cell = 0; cell < size * size; cell++) grid.add(item.copyWithCount(1));
        CraftingInput input = CraftingInput.of(size, size, grid);
        Optional<RecipeHolder<CraftingRecipe>> found = level.recipeAccess().getRecipeFor(RecipeType.CRAFTING, input, level);
        if (!found.isPresent()) return ItemStack.EMPTY;
        CraftingRecipe recipe = found.get().value();
        for (ItemStack left : recipe.getRemainingItems(input)) if (!left.isEmpty()) return ItemStack.EMPTY;
        try {
            Object made = assemble.getParameterTypes().length == 1 ? assemble.invoke(recipe, input)
                    : assemble.invoke(recipe, input, level.registryAccess());
            return made instanceof ItemStack ? (ItemStack) made : ItemStack.EMPTY;
        } catch (ReflectiveOperationException failed) {
            throw new IllegalStateException("Could not craft " + item, failed);
        }
    }
}
