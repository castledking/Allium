package codes.castled.allium.fabric.v1201;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.UtilityMessages;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.Set;

public final class FabricAdapter implements DedicatedServerModInitializer {
    @Override
    public void onInitializeServer() {
        MinecraftNativePlatform.useItemText(new NbtItemText());
        MinecraftNativePlatform.usePlayerClock(new DayTimeClock());
        MinecraftNativePlatform.useRespawns(FabricAdapter::respawn);
        MinecraftNativePlatform.useCrafting(FabricAdapter::craft);
        MinecraftNativePlatform.useEnchanting(new Enchanting());
        MinecraftNativePlatform.useFireworks(new Fireworks());
        FabricUtilityCommands.initialize(source -> source.hasPermission(2),
                FabricAdapter::latencyOf,
                player -> {
                    var pos = player.blockPosition();
                    return UtilityMessages.coordinates(player.getScoreboardName(), pos.getX(), pos.getY(), pos.getZ(),
                            levelOf(player).dimension().location().toString());
                },
                FabricAdapter::levelOf,
                level -> level.dimension().location().toString(),
                FabricAdapter::spawnPos,
                FabricAdapter::teleport,
                FabricAdapter::clickable);
    }

    /**
     * Beds and respawn anchors before respawn points became a {@code RespawnConfig}: the game's static
     * lookup, told to keep the anchor's charge, facing the block as a respawn does.
     */
    /** The server's own recipe for a full size-by-size grid of {@code item}, for /condense. */
    private static ItemStack craft(ServerPlayer player, ItemStack item, int size) {
        ServerLevel level = player.serverLevel();
        net.minecraft.core.NonNullList<ItemStack> grid = net.minecraft.core.NonNullList.withSize(size * size, ItemStack.EMPTY);
        for (int cell = 0; cell < size * size; cell++) grid.set(cell, item.copyWithCount(1));
        net.minecraft.world.inventory.TransientCraftingContainer input =
                new net.minecraft.world.inventory.TransientCraftingContainer(null, size, size, grid);
        java.util.Optional<net.minecraft.world.item.crafting.CraftingRecipe> found = level.getServer().getRecipeManager()
                .getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING, input, level);
        if (!found.isPresent()) return ItemStack.EMPTY;
        net.minecraft.world.item.crafting.CraftingRecipe recipe = found.get();
        for (ItemStack left : recipe.getRemainingItems(input)) if (!left.isEmpty()) return ItemStack.EMPTY;
        return recipe.assemble(input, level.registryAccess());
    }

    private static MinecraftNativePlatform.Respawn respawn(ServerPlayer player) {
        BlockPos pos = player.getRespawnPosition();
        if (pos == null || player.getServer() == null) return null;
        ServerLevel level = player.getServer().getLevel(player.getRespawnDimension());
        if (level == null) return null;
        var found = net.minecraft.world.entity.player.Player.findRespawnPositionAndUseSpawnBlock(level, pos,
                player.getRespawnAngle(), player.isRespawnForced(), true);
        if (found.isEmpty()) return null;
        net.minecraft.world.phys.Vec3 at = found.get();
        float yaw = player.getRespawnAngle();
        var state = level.getBlockState(pos);
        if (state.is(net.minecraft.tags.BlockTags.BEDS) || state.is(net.minecraft.world.level.block.Blocks.RESPAWN_ANCHOR)) {
            net.minecraft.world.phys.Vec3 look = net.minecraft.world.phys.Vec3.atBottomCenterOf(pos).subtract(at).normalize();
            yaw = (float) net.minecraft.util.Mth.wrapDegrees(net.minecraft.util.Mth.atan2(look.z, look.x) * (180 / Math.PI) - 90.0);
        }
        return new MinecraftNativePlatform.Respawn(level, at.x, at.y, at.z, yaw, 0);
    }

    /** Item names and lore before 1.20.5: the display compound of the item's NBT, lore as JSON text. */
    private static final class NbtItemText implements MinecraftNativePlatform.ItemText {
        @Override
        public String powerTool(ItemStack stack) {
            CompoundTag tag = stack.getTag();
            return tag != null && tag.contains(TOOL_KEY) ? tag.getString(TOOL_KEY) : null;
        }

        @Override
        public void powerTool(ItemStack stack, String data) {
            if (data == null) stack.removeTagKey(TOOL_KEY);
            else stack.getOrCreateTag().putString(TOOL_KEY, data);
        }

        @Override
        public boolean hasSkullOwner(ItemStack stack) {
            return stack.hasTag() && stack.getTag().contains("SkullOwner");
        }

        @Override
        public void setSkullOwner(ItemStack stack, String name) {
            stack.getOrCreateTag().putString("SkullOwner", name);
        }

        @Override
        public Component customName(ItemStack stack) {
            return stack.hasCustomHoverName() ? stack.getHoverName() : null;
        }

        @Override
        public void setCustomName(ItemStack stack, Component name) {
            if (name == null) stack.resetHoverName();
            else stack.setHoverName(name);
        }

        @Override
        public List<Component> lore(ItemStack stack) {
            List<Component> lines = new ArrayList<>();
            CompoundTag display = stack.getTagElement("display");
            if (display == null || !display.contains("Lore", Tag.TAG_LIST)) return lines;
            ListTag lore = display.getList("Lore", Tag.TAG_STRING);
            for (int i = 0; i < lore.size(); i++) {
                Component line = Component.Serializer.fromJson(lore.getString(i));
                lines.add(line == null ? Component.empty() : line);
            }
            return lines;
        }

        @Override
        public void setLore(ItemStack stack, List<Component> lines) {
            if (lines.isEmpty()) {
                CompoundTag display = stack.getTagElement("display");
                if (display != null) display.remove("Lore");
                return;
            }
            ListTag lore = new ListTag();
            for (Component line : lines) lore.add(StringTag.valueOf(Component.Serializer.toJson(line)));
            stack.getOrCreateTagElement("display").put("Lore", lore);
        }

        @Override
        public String rawData(ItemStack stack, ServerPlayer holder) {
            CompoundTag tag = stack.getTag();
            return tag == null || tag.isEmpty() ? "" : tag.toString();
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

    /** Clickable text for 1.20.1, where click and hover events take an action. */
    private static MutableComponent clickable(MutableComponent text, String command, boolean run, Component hover) {
        ClickEvent click = command == null ? null
                : new ClickEvent(run ? ClickEvent.Action.RUN_COMMAND : ClickEvent.Action.SUGGEST_COMMAND, command);
        HoverEvent show = hover == null ? null : new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover);
        return text.withStyle(style -> style.withClickEvent(click).withHoverEvent(show));
    }

    private static int latencyOf(ServerPlayer player) {
        try {
            return player.latency;
        } catch (LinkageError ignored) {
        }
        try {
            Object conn = player.connection;
            for (String name : new String[]{"method_52396", "latency"}) {
                try {
                    Method m = conn.getClass().getMethod(name);
                    Object v = m.invoke(conn);
                    if (v instanceof Integer) return (Integer) v;
                } catch (NoSuchMethodException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static ServerLevel levelOf(ServerPlayer player) {
        try {
            return player.serverLevel();
        } catch (LinkageError ignored) {
            return (ServerLevel) player.level();
        }
    }

    private static BlockPos spawnPos(ServerLevel level) {
        try {
            return level.getSharedSpawnPos();
        } catch (LinkageError ignored) {
        }
        try {
            for (Method m : level.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && ("method_68077".equals(m.getName()) || "getRespawnData".equals(m.getName()))) {
                    Object data = m.invoke(level);
                    if (data != null) {
                        for (Method dm : data.getClass().getMethods()) {
                            if (dm.getParameterCount() == 0 && BlockPos.class.isAssignableFrom(dm.getReturnType())) {
                                return (BlockPos) dm.invoke(data);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return BlockPos.ZERO;
    }

    private static boolean teleport(ServerPlayer player, ServerLevel level, Homes.Position point) {
        try {
            return player.teleportTo(level, point.x, point.y, point.z,
                    Collections.emptySet(), point.yaw, point.pitch);
        } catch (LinkageError ignored) {
        }
        try {
            for (Method m : player.getClass().getMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 8 && p[0] == ServerLevel.class
                        && p[1] == double.class && p[2] == double.class && p[3] == double.class
                        && p[4] == Set.class && p[5] == float.class && p[6] == float.class && p[7] == boolean.class) {
                    Object res = m.invoke(player, level, point.x, point.y, point.z,
                            Collections.emptySet(), point.yaw, point.pitch, true);
                    return !(res instanceof Boolean) || (Boolean) res;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Registry enchantments before 1.20.5: the enchantment's own category, compatibility and maximum
     * level decide what is safe. Enchanted books keep theirs under {@code StoredEnchantments}, which
     * {@code EnchantmentHelper.setEnchantments} only adds to, so books are written directly.
     */
    static final class Enchanting implements MinecraftNativePlatform.Enchanting {
        @Override
        public List<String> ids(net.minecraft.server.MinecraftServer server) {
            List<String> ids = new ArrayList<String>();
            for (net.minecraft.resources.ResourceLocation key : net.minecraft.core.registries.BuiltInRegistries.ENCHANTMENT.keySet()) ids.add(key.toString());
            return ids;
        }

        @Override
        public codes.castled.allium.brigadier.NativeEnchanting.Outcome apply(ServerPlayer player, ItemStack held, String id, int level, boolean unsafe) {
            net.minecraft.resources.ResourceLocation key = net.minecraft.resources.ResourceLocation.tryParse(id);
            net.minecraft.world.item.enchantment.Enchantment chosen = key == null ? null
                    : net.minecraft.core.registries.BuiltInRegistries.ENCHANTMENT.get(key);
            if (chosen == null) return codes.castled.allium.brigadier.NativeEnchanting.Outcome.of(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.UNKNOWN, id, null);
            boolean book = held.is(net.minecraft.world.item.Items.ENCHANTED_BOOK);
            java.util.Map<net.minecraft.world.item.enchantment.Enchantment, Integer> current =
                    net.minecraft.world.item.enchantment.EnchantmentHelper.getEnchantments(held);
            if (level == 0) {
                current.remove(chosen);
                write(held, book, current);
                return codes.castled.allium.brigadier.NativeEnchanting.Outcome.of(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.REMOVED, id, null);
            }
            int applied = level;
            boolean capped = false;
            if (!unsafe) {
                if (!book && !chosen.canEnchant(held)) {
                    return codes.castled.allium.brigadier.NativeEnchanting.Outcome.of(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.NOT_APPLICABLE, id, null);
                }
                for (net.minecraft.world.item.enchantment.Enchantment other : current.keySet()) {
                    if (other != chosen && !chosen.isCompatibleWith(other)) {
                        return new codes.castled.allium.brigadier.NativeEnchanting.Outcome(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.CONFLICT,
                                0, false, id, null, String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ENCHANTMENT.getKey(other)));
                    }
                }
                if (applied > chosen.getMaxLevel()) {
                    applied = chosen.getMaxLevel();
                    capped = true;
                }
            }
            current.put(chosen, applied);
            write(held, book, current);
            return new codes.castled.allium.brigadier.NativeEnchanting.Outcome(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.APPLIED, applied, capped, id, null, null);
        }

        private static void write(ItemStack held, boolean book, java.util.Map<net.minecraft.world.item.enchantment.Enchantment, Integer> enchantments) {
            if (!book) {
                net.minecraft.world.item.enchantment.EnchantmentHelper.setEnchantments(enchantments, held);
                return;
            }
            ListTag stored = new ListTag();
            for (java.util.Map.Entry<net.minecraft.world.item.enchantment.Enchantment, Integer> entry : enchantments.entrySet()) {
                stored.add(net.minecraft.world.item.enchantment.EnchantmentHelper.storeEnchantment(
                        net.minecraft.core.registries.BuiltInRegistries.ENCHANTMENT.getKey(entry.getKey()), entry.getValue()));
            }
            if (stored.isEmpty()) held.removeTagKey("StoredEnchantments");
            else held.addTagElement("StoredEnchantments", stored);
        }
    }

    /**
     * Firework rockets before 1.20.5: the {@code Fireworks} tag, with {@code Flight} and {@code Explosions}
     * whose {@code Type} numbers the shapes small ball, large ball, star, creeper and burst.
     */
    static final class Fireworks implements MinecraftNativePlatform.Fireworks {
        private static final List<String> SHAPES = java.util.Arrays.asList("small_ball", "large_ball", "star", "creeper", "burst");

        @Override
        public int explosions(ItemStack rocket) {
            CompoundTag fireworks = rocket.getTagElement("Fireworks");
            return fireworks == null ? 0 : fireworks.getList("Explosions", Tag.TAG_COMPOUND).size();
        }

        @Override
        public int power(ItemStack rocket) {
            CompoundTag fireworks = rocket.getTagElement("Fireworks");
            return fireworks == null ? 1 : fireworks.getByte("Flight");
        }

        @Override
        public void edit(ItemStack rocket, boolean clear, Integer power, List<codes.castled.allium.brigadier.NativeFireworks.Explosion> add) {
            CompoundTag fireworks = rocket.getOrCreateTagElement("Fireworks");
            if (power != null) fireworks.putByte("Flight", power.byteValue());
            ListTag explosions = clear ? new ListTag() : fireworks.getList("Explosions", Tag.TAG_COMPOUND);
            for (codes.castled.allium.brigadier.NativeFireworks.Explosion explosion : add) {
                CompoundTag tag = new CompoundTag();
                tag.putByte("Type", (byte) SHAPES.indexOf(explosion.shape));
                tag.putIntArray("Colors", explosion.colors);
                tag.putIntArray("FadeColors", explosion.fades);
                tag.putBoolean("Trail", explosion.trail);
                tag.putBoolean("Flicker", explosion.twinkle);
                explosions.add(tag);
            }
            fireworks.put("Explosions", explosions);
        }
    }
}
