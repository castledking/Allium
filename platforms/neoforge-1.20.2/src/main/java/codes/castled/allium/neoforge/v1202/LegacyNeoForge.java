package codes.castled.allium.neoforge.v1202;

import codes.castled.allium.brigadier.NativeCommandTree;
import codes.castled.allium.minecraft.MinecraftNativePlatform;
import codes.castled.allium.neoforge.bootstrap.NeoForgeAdapter;
import codes.castled.allium.portable.UtilityMessages;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.registries.BuiltInRegistries;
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
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.TickEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

public final class LegacyNeoForge implements NeoForgeAdapter {
    @Override
    public void initialize(String version, Path origin) {
        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
            Path dataDir = FMLPaths.GAMEDIR.get().resolve("plugins").resolve("Allium");
            MinecraftNativePlatform.configureUpdater(dataDir, origin, FMLPaths.GAMEDIR.get().resolve("mods"), version,
                    codes.castled.allium.portable.update.UpdatePlatform.NEOFORGE);
            NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> registerCommands(event, version, dataDir));
            NeoForge.EVENT_BUS.addListener((ServerChatEvent event) -> {
                if (MinecraftNativePlatform.handleChat(event.getPlayer(), event.getRawText())) {
                    event.setCanceled(true);
                }
            });
            NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
                if (event.getEntity() instanceof ServerPlayer) {
                    MinecraftNativePlatform.handleJoin((ServerPlayer) event.getEntity());
                }
            });
            NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
                if (event.getEntity() instanceof ServerPlayer) {
                    MinecraftNativePlatform.handleQuit((ServerPlayer) event.getEntity());
                }
            });
            NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingAttackEvent event) -> {
                if (!MinecraftNativePlatform.allowDamage(event.getEntity(), event.getSource())) event.setCanceled(true);
            });
            NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickItem event) -> {
                if (MinecraftNativePlatform.handleUseItem(event.getEntity(), event.getHand())) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.FAIL);
                }
            });
            NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickBlock event) -> {
                if (MinecraftNativePlatform.handleTargetUse(event.getEntity(), event.getHand(), null)) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.FAIL);
                }
            });
            NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.LeftClickBlock event) -> {
                if (event.getAction() == PlayerInteractEvent.LeftClickBlock.Action.START
                        && MinecraftNativePlatform.handleAttack(event.getEntity(), event.getHand(), null)) {
                    event.setCanceled(true);
                }
            });
            NeoForge.EVENT_BUS.addListener((AttackEntityEvent event) -> {
                if (MinecraftNativePlatform.handleAttack(event.getEntity(), InteractionHand.MAIN_HAND, event.getTarget())) {
                    event.setCanceled(true);
                }
            });
            NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.EntityInteract event) -> {
                if (MinecraftNativePlatform.handleTargetUse(event.getEntity(), event.getHand(), event.getTarget())) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.FAIL);
                }
            });
            NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.EntityInteractSpecific event) -> {
                if (MinecraftNativePlatform.handleTargetUse(event.getEntity(), event.getHand(), event.getTarget())) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.FAIL);
                }
            });
            MinecraftNativePlatform.markCompanionHook();
            MinecraftNativePlatform.markPowerToolHooks();
            NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStoppingEvent event) ->
                    MinecraftNativePlatform.handleStopping());
            NeoForge.EVENT_BUS.addListener((TickEvent.ServerTickEvent event) -> {
                if (event.phase == TickEvent.Phase.END) MinecraftNativePlatform.handleTick(event.getServer());
            });
            MinecraftNativePlatform.markTicking();
        }
    }

    private void registerCommands(RegisterCommandsEvent event, String version, Path dataDir) {
        var dispatcher = event.getDispatcher();
        MinecraftNativePlatform.useClickEvents(LegacyNeoForge::clickable);
        MinecraftNativePlatform.useItemText(new NbtItemText());
        MinecraftNativePlatform.usePlayerClock(new DayTimeClock());
        MinecraftNativePlatform.register(dispatcher, UtilityMessages.version(version, "NeoForge", "1.20.2"), dataDir,
                source -> source.hasPermission(2), ServerPlayer::serverLevel,
                level -> level.dimension().location().toString(), ServerLevel::getSharedSpawnPos,
                player -> player.connection.latency(),
                item -> BuiltInRegistries.ITEM.getKey(item).toString(),
                (player, level, point) -> player.teleportTo(level, point.x, point.y, point.z,
                        Collections.emptySet(), point.yaw, point.pitch));
        playerUtility(dispatcher, "coords", player -> {
            var pos = player.blockPosition();
            return UtilityMessages.coordinates(player.getScoreboardName(), pos.getX(), pos.getY(), pos.getZ(),
                    player.level().dimension().location().toString());
        }, "coords", "getpos", "whereami", "getloc", "getlocation", "position");
    }

    private static void playerUtility(CommandDispatcher<CommandSourceStack> dispatcher, String name,
                                      Function<ServerPlayer, String> output, String... labels) {
        register(dispatcher, Commands.literal("allium:" + name)
                .executes(ctx -> reply(ctx.getSource(), output.apply(ctx.getSource().getPlayerOrException())))
                .then(Commands.argument("player", EntityArgument.player())
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> reply(ctx.getSource(), output.apply(EntityArgument.getPlayer(ctx, "player"))))), labels);
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher,
                                 LiteralArgumentBuilder<CommandSourceStack> command, String... labels) {
        NativeCommandTree.register(dispatcher, command, labels);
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

    /** Day time before world clocks: one number per world, frozen when the packet says so. */
    private static final class DayTimeClock implements MinecraftNativePlatform.PlayerClock {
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

    /** Clickable text for 1.20.2, where click and hover events take an action. */
    private static MutableComponent clickable(MutableComponent text, String command, boolean run, Component hover) {
        ClickEvent click = command == null ? null
                : new ClickEvent(run ? ClickEvent.Action.RUN_COMMAND : ClickEvent.Action.SUGGEST_COMMAND, command);
        HoverEvent show = hover == null ? null : new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover);
        return text.withStyle(style -> style.withClickEvent(click).withHoverEvent(show));
    }

    private static int reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
        return 1;
    }
}
