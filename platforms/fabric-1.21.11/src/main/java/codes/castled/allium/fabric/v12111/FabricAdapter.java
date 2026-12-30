package codes.castled.allium.fabric.v12111;

import codes.castled.allium.portable.UtilityMessages;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.minecraft.commands.Commands;
import net.minecraft.core.component.DataComponents;
import java.util.Optional;
import java.util.Map;
import net.minecraft.resources.RegistryOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponentPatch;
import com.mojang.serialization.Codec;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class FabricAdapter implements DedicatedServerModInitializer {
    @Override
    public void onInitializeServer() {
        MinecraftNativePlatform.useItemText(new ComponentItemText());
        MinecraftNativePlatform.usePlayerClock(new DayTimeClock());
        MinecraftNativePlatform.useRespawns(FabricAdapter::respawn);
        MinecraftNativePlatform.useCrafting(FabricAdapter::craft);
        MinecraftNativePlatform.useEnchanting(Enchanting.INSTANCE);
        MinecraftNativePlatform.useClientLanguage(player -> player.clientInformation().language());
        MinecraftNativePlatform.useFireworks(Fireworks.INSTANCE);
        MinecraftNativePlatform.useUpdateDialog(MinecraftUpdateDialog::show);
        FabricUtilityCommands.initialize(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS),
                player -> player.connection.latency(), player -> {
                    var pos = player.blockPosition();
                    return UtilityMessages.coordinates(player.getScoreboardName(), pos.getX(), pos.getY(), pos.getZ(),
                            player.level().dimension().identifier().toString());
                }, ServerPlayer::level, level -> level.dimension().identifier().toString(),
                level -> level.getRespawnData().pos(),
                (player, level, point) -> player.teleportTo(level, point.x, point.y, point.z,
                        Collections.emptySet(), point.yaw, point.pitch, true),
                FabricAdapter::clickable);
    }

    /**
     * Data-driven enchantments (1.21.2+): the game's supported items, exclusive sets and maximum levels
     * decide what is safe, as in the 26.x JAR's MinecraftEnchanting.
     */
    static final class Enchanting implements MinecraftNativePlatform.Enchanting {
        static final Enchanting INSTANCE = new Enchanting();

        private Enchanting() {}

        @Override
        public List<String> ids(net.minecraft.server.MinecraftServer server) {
            List<String> ids = new ArrayList<String>();
            registry(server).listElements().forEach(holder -> ids.add(holder.getRegisteredName()));
            return ids;
        }

        @Override
        public codes.castled.allium.brigadier.NativeEnchanting.Outcome apply(ServerPlayer player, ItemStack held, String id, int level, boolean unsafe) {
            net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> holder = null;
            for (net.minecraft.core.Holder.Reference<net.minecraft.world.item.enchantment.Enchantment> candidate : (Iterable<net.minecraft.core.Holder.Reference<net.minecraft.world.item.enchantment.Enchantment>>) registry(player.level().getServer()).listElements()::iterator) {
                if (candidate.getRegisteredName().equals(id)) holder = candidate;
            }
            if (holder == null) return codes.castled.allium.brigadier.NativeEnchanting.Outcome.of(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.UNKNOWN, id, null);
            final net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> chosen = holder;
            if (level == 0) {
                net.minecraft.world.item.enchantment.EnchantmentHelper.updateEnchantments(held, change -> change.set(chosen, 0));
                return codes.castled.allium.brigadier.NativeEnchanting.Outcome.of(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.REMOVED, id, null);
            }
            int applied = level;
            boolean capped = false;
            if (!unsafe) {
                if (held.getItem() != net.minecraft.world.item.Items.ENCHANTED_BOOK && !chosen.value().canEnchant(held)) return codes.castled.allium.brigadier.NativeEnchanting.Outcome.of(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.NOT_APPLICABLE, id, null);
                net.minecraft.world.item.enchantment.ItemEnchantments current = net.minecraft.world.item.enchantment.EnchantmentHelper.getEnchantmentsForCrafting(held);
                for (net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> other : current.keySet()) {
                    if (!other.equals(chosen) && !net.minecraft.world.item.enchantment.Enchantment.areCompatible(chosen, other)) {
                        return new codes.castled.allium.brigadier.NativeEnchanting.Outcome(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.CONFLICT, 0, false, id, null, other.getRegisteredName());
                    }
                }
                int max = chosen.value().getMaxLevel();
                if (applied > max) {
                    applied = max;
                    capped = true;
                }
            }
            final int finalLevel = applied;
            net.minecraft.world.item.enchantment.EnchantmentHelper.updateEnchantments(held, change -> change.set(chosen, finalLevel));
            return new codes.castled.allium.brigadier.NativeEnchanting.Outcome(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.APPLIED, finalLevel, capped, id, null, null);
        }

        private static net.minecraft.core.HolderLookup.RegistryLookup<net.minecraft.world.item.enchantment.Enchantment> registry(net.minecraft.server.MinecraftServer server) {
            return server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
        }
    }

    /** Firework rockets: the {@code minecraft:fireworks} data component, as in the 26.x JAR's MinecraftFireworks. */
    static final class Fireworks implements MinecraftNativePlatform.Fireworks {
        static final Fireworks INSTANCE = new Fireworks();

        private Fireworks() {}

        @Override
        public int explosions(ItemStack rocket) {
            return current(rocket).explosions().size();
        }

        @Override
        public int power(ItemStack rocket) {
            return current(rocket).flightDuration();
        }

        @Override
        public void edit(ItemStack rocket, boolean clear, Integer power, List<codes.castled.allium.brigadier.NativeFireworks.Explosion> add) {
            net.minecraft.world.item.component.Fireworks current = current(rocket);
            List<net.minecraft.world.item.component.FireworkExplosion> explosions = clear ? new ArrayList<net.minecraft.world.item.component.FireworkExplosion>() : new ArrayList<net.minecraft.world.item.component.FireworkExplosion>(current.explosions());
            for (codes.castled.allium.brigadier.NativeFireworks.Explosion explosion : add) {
                explosions.add(new net.minecraft.world.item.component.FireworkExplosion(net.minecraft.world.item.component.FireworkExplosion.Shape.valueOf(explosion.shape.toUpperCase(java.util.Locale.ROOT)),
                        it.unimi.dsi.fastutil.ints.IntArrayList.wrap(explosion.colors.clone()), it.unimi.dsi.fastutil.ints.IntArrayList.wrap(explosion.fades.clone()), explosion.trail, explosion.twinkle));
            }
            rocket.set(net.minecraft.core.component.DataComponents.FIREWORKS, new net.minecraft.world.item.component.Fireworks(power == null ? current.flightDuration() : power, explosions));
        }

        private static net.minecraft.world.item.component.Fireworks current(ItemStack rocket) {
            net.minecraft.world.item.component.Fireworks current = rocket.get(net.minecraft.core.component.DataComponents.FIREWORKS);
            return current == null ? new net.minecraft.world.item.component.Fireworks(1, new ArrayList<net.minecraft.world.item.component.FireworkExplosion>()) : current;
        }
    }

    /** Beds and respawn anchors: the game's own respawn lookup, told not to use up an anchor charge. */
    /** The server's own recipe for a full size-by-size grid of {@code item}, for /condense. */
    private static ItemStack craft(ServerPlayer player, ItemStack item, int size) {
        ServerLevel level = (ServerLevel) player.level();
        List<ItemStack> grid = new ArrayList<ItemStack>();
        for (int cell = 0; cell < size * size; cell++) grid.add(item.copyWithCount(1));
        net.minecraft.world.item.crafting.CraftingInput input = net.minecraft.world.item.crafting.CraftingInput.of(size, size, grid);
        Optional<net.minecraft.world.item.crafting.RecipeHolder<net.minecraft.world.item.crafting.CraftingRecipe>> found =
                level.recipeAccess().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING, input, level);
        if (!found.isPresent()) return ItemStack.EMPTY;
        net.minecraft.world.item.crafting.CraftingRecipe recipe = found.get().value();
        for (ItemStack left : recipe.getRemainingItems(input)) if (!left.isEmpty()) return ItemStack.EMPTY;
        return recipe.assemble(input, level.registryAccess());
    }

    private static MinecraftNativePlatform.Respawn respawn(ServerPlayer player) {
        ServerPlayer.RespawnConfig config = player.getRespawnConfig();
        if (config == null) return null;
        var found = player.findRespawnPositionAndUseSpawnBlock(false,
                net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING);
        if (found == null || found.missingRespawnBlock()) return null;
        // Without its world the game falls back to world spawn, which is not a bed.
        if (!found.newLevel().dimension().equals(config.respawnData().dimension())) return null;
        return new MinecraftNativePlatform.Respawn(found.newLevel(), found.position().x, found.position().y,
                found.position().z, found.yRot(), found.xRot());
    }

    /** Item names and lore from 1.20.5: the custom_name and lore data components. */
    static final class ComponentItemText implements MinecraftNativePlatform.ItemText {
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

    /** Day time before world clocks (to 1.21.11): one number per world, frozen when the packet says so. */
    static final class DayTimeClock implements MinecraftNativePlatform.PlayerClock {
        @Override
        public long dayTime(ServerLevel level) {
            return level.dimensionType().hasFixedTime() ? -1L : level.getDayTime();
        }

        @Override
        public Packet<?> time(ServerLevel level, long dayTime, boolean moving) {
            return new ClientboundSetTimePacket(level.getGameTime(), dayTime, moving);
        }

        @Override
        public Packet<?> worldTime(ServerLevel level) {
            return null; // the game sends every world's time each second
        }
    }

    /** Clickable text for 1.21.5 and newer, where click and hover events are records. */
    private static MutableComponent clickable(MutableComponent text, String command, boolean run, Component hover) {
        ClickEvent click = command == null ? null : run ? new ClickEvent.RunCommand(command) : new ClickEvent.SuggestCommand(command);
        HoverEvent show = hover == null ? null : new HoverEvent.ShowText(hover);
        return text.withStyle(style -> style.withClickEvent(click).withHoverEvent(show));
    }
}
