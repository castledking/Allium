package codes.castled.allium.fabric.v114;

import codes.castled.allium.brigadier.NativeAutoRestart;
import codes.castled.allium.brigadier.NativeChatCommands;
import codes.castled.allium.brigadier.NativeCommandTree;
import codes.castled.allium.brigadier.NativeCommands;
import codes.castled.allium.brigadier.NativeHide;
import codes.castled.allium.brigadier.NativePlatform;
import codes.castled.allium.brigadier.NativeTextCommands;
import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeBan;
import codes.castled.allium.portable.NativeCommandFeedback;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRequestLanding;
import codes.castled.allium.portable.NativeRtp;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.TeleportRequests;
import codes.castled.allium.portable.UtilityMessages;
import codes.castled.allium.xp.Experience;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.event.server.ServerTickCallback;
import net.fabricmc.fabric.api.registry.CommandRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.command.arguments.EntityArgumentType;
import net.minecraft.client.network.packet.TitleS2CPacket;
import net.minecraft.container.Container;
import net.minecraft.container.ContainerProvider;
import net.minecraft.container.ContainerType;
import net.minecraft.container.GenericContainer;
import net.minecraft.container.NameableContainerProvider;
import net.minecraft.container.Slot;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.BasicInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.server.BannedIpEntry;
import net.minecraft.server.BannedIpList;
import net.minecraft.server.BannedPlayerEntry;
import net.minecraft.server.BannedPlayerList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.CommandOutput;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.network.packet.ChatMessageC2SPacket;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.registry.Registry;
import net.minecraft.world.GameMode;
import net.minecraft.world.RayTraceContext;
import net.minecraft.world.dimension.DimensionType;
import net.minecraft.world.level.LevelProperties;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

public final class LegacyFabric implements DedicatedServerModInitializer {
    private static final TeleportRequests TELEPORTS = new TeleportRequests();
    private static final DirectMessages MESSAGES = new DirectMessages();
    private static final NativeEconomy.PendingConfirmations PAY_CONFIRMATIONS = new NativeEconomy.PendingConfirmations();
    private static final NativePlayerInfo.SessionState PLAYER_SESSIONS = new NativePlayerInfo.SessionState();
    private static final NativeTextPages.BroadcastState BROADCASTS = new NativeTextPages.BroadcastState();
    private static final NativeModeration.SessionState MOD_STATE = new NativeModeration.SessionState();
    private static final NativeDiscordRelay DISCORD = new NativeDiscordRelay();
    private static final NativeHide HIDE = new NativeHide();

    @Override
    public void onInitializeServer() {
        FabricLoader loader = FabricLoader.getInstance();
        net.fabricmc.loader.api.ModContainer mod = loader.getModContainer("allium").get();
        String version = mod.getMetadata().getVersion().getFriendlyString();
        Path dataDir = loader.getGameDirectory().toPath().resolve("plugins").resolve("Allium").toAbsolutePath().normalize();
        Path origin = mod.getOrigin().getKind() == net.fabricmc.loader.api.metadata.ModOrigin.Kind.PATH
                && mod.getOrigin().getPaths().size() == 1 ? mod.getOrigin().getPaths().get(0) : null;
        final Fabric114Platform platform = new Fabric114Platform(dataDir, UtilityMessages.version(version, "Fabric", "1.14"),
                new codes.castled.allium.brigadier.NativeUpdates<>(dataDir, loader.getGameDirectory().toPath().resolve("mods"),
                        origin, version, codes.castled.allium.portable.update.UpdatePlatform.FABRIC));
        // Fabric API for 1.14 has no join or quit event: compare the player list every tick instead.
        ServerTickCallback.EVENT.register(server -> {
            platform.updates().tick(platform, server.getCommandSource());
            watchConnections(platform, server);
            NativeTextCommands.tick(platform, server.getCommandSource(), BROADCASTS, PLAYER_SESSIONS, MOD_STATE);
            codes.castled.allium.brigadier.NativeAfk.tick(platform, server.getCommandSource(), PLAYER_SESSIONS, MOD_STATE);
            try {
                HIDE.tick(platform, server.getCommandSource());
            } catch (RuntimeException failure) {
                System.err.println("[Allium] Command hiding tick failed: " + failure);
            }
            try {
                NativeAutoRestart.shared().tick(platform, server.getCommandSource());
            } catch (RuntimeException failure) {
                System.err.println("[Allium] Autorestart tick failed: " + failure);
            }
        });
        CommandRegistry.INSTANCE.register(true, dispatcher -> {
            NativeCommands.register(dispatcher, platform, TELEPORTS, MESSAGES,
                    PAY_CONFIRMATIONS, PLAYER_SESSIONS, BROADCASTS, MOD_STATE, DISCORD, new NativeRtpRuntime(), HIDE);
            playerUtility(dispatcher, "coords", player -> {
                BlockPos position = player.getBlockPos();
                return UtilityMessages.coordinates(player.getEntityName(), position.getX(), position.getY(), position.getZ(),
                        DimensionType.getId(player.dimension).toString());
            }, "getpos", "whereami", "getloc", "getlocation", "position");
        });
    }

    private static final Map<UUID, ServerPlayerEntity> ONLINE = new HashMap<UUID, ServerPlayerEntity>();

    /** Runs Allium's join handler (MOTD, mail, jail, Discord) for new players and its quit handler for gone ones. */
    private static void watchConnections(Fabric114Platform platform, MinecraftServer server) {
        List<ServerPlayerEntity> players = server.getPlayerManager().getPlayerList();
        if (players.isEmpty() && ONLINE.isEmpty()) return;
        ServerCommandSource console = server.getCommandSource();
        Map<UUID, ServerPlayerEntity> now = new HashMap<UUID, ServerPlayerEntity>();
        for (ServerPlayerEntity player : players) now.put(player.getUuid(), player);
        for (Iterator<Map.Entry<UUID, ServerPlayerEntity>> it = ONLINE.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, ServerPlayerEntity> known = it.next();
            ServerPlayerEntity current = now.get(known.getKey());
            if (current == known.getValue()) continue;
            it.remove();
            HIDE.forget(known.getKey());
            run(() -> NativeChatCommands.handleQuit(platform, console, known.getValue(), PLAYER_SESSIONS, MOD_STATE, DISCORD));
        }
        for (ServerPlayerEntity player : players) {
            if (ONLINE.containsKey(player.getUuid())) continue;
            ONLINE.put(player.getUuid(), player);
            run(() -> NativeChatCommands.handleJoin(platform, console, player, PLAYER_SESSIONS, MOD_STATE, DISCORD));
            run(() -> platform.updates().join(platform, player.getCommandSource(), player));
        }
    }

    private static void run(Runnable hook) {
        try {
            hook.run();
        } catch (RuntimeException failure) {
            System.err.println("[Allium] Join or quit handling failed: " + failure);
        }
    }

    private static final class Fabric114Platform implements NativePlatform<ServerCommandSource, ServerPlayerEntity> {
        private final Path dataDirectory;
        private final NativeConfig config;
        private final String about;
        private final codes.castled.allium.brigadier.NativeUpdates<ServerCommandSource, ServerPlayerEntity> updates;

        Fabric114Platform(Path dataDirectory, String about,
                          codes.castled.allium.brigadier.NativeUpdates<ServerCommandSource, ServerPlayerEntity> updates) {
            this.dataDirectory = dataDirectory;
            this.about = about;
            this.updates = updates;
            this.config = new NativeConfig(dataDirectory);
            updates.configure(config);
            UtilityMessages.useLang(this.config);
        }

        @Override
        public codes.castled.allium.brigadier.NativeUpdates<ServerCommandSource, ServerPlayerEntity> updates() {
            return updates;
        }

        @Override
        public Path dataDirectory(ServerCommandSource source) {
            return dataDirectory;
        }

        @Override
        public NativeConfig config(ServerCommandSource source) {
            return config;
        }

        @Override
        public void reloadConfig(ServerCommandSource source) {
            config.reload();
        }

        @Override
        public boolean isGamemaster(ServerCommandSource source) {
            return source.hasPermissionLevel(2);
        }

        @Override
        public boolean isGamemasterPlayer(ServerPlayerEntity player) {
            return player.getCommandSource().hasPermissionLevel(2);
        }

        @Override
        public void kick(ServerPlayerEntity player, String reason) {
            player.networkHandler.disconnect(new TextComponent(NativeConfig.withoutRgb(reason)));
        }

        @Override
        public ServerPlayerEntity playerOrNull(ServerCommandSource source) {
            return source.getEntity() instanceof ServerPlayerEntity ? (ServerPlayerEntity) source.getEntity() : null;
        }

        @Override
        public UUID id(ServerPlayerEntity player) {
            return player.getUuid();
        }

        @Override
        public String name(ServerPlayerEntity player) {
            return player.getEntityName();
        }

        @Override
        public Collection<ServerPlayerEntity> onlinePlayers(ServerCommandSource source) {
            return source.getMinecraftServer().getPlayerManager().getPlayerList();
        }

        @Override
        public Homes.Position positionOf(ServerPlayerEntity player) {
            return new Homes.Position(DimensionType.getId(player.dimension).toString(),
                    player.x, player.y, player.z, player.yaw, player.pitch);
        }

        @Override
        public Homes.Position requestLanding(ServerPlayerEntity mover, ServerPlayerEntity anchor) {
            net.minecraft.world.border.WorldBorder border = anchor.world.getWorldBorder();
            return NativeRequestLanding.find(positionOf(anchor), 0.6, 1.8, 0, 255,
                    border.getCenterX(), border.getCenterZ(), border.getSize(), (x, y, z, footprint) -> {
                        BlockPos pos = new BlockPos(x, y, z);
                        net.minecraft.block.BlockState state = anchor.world.getBlockState(pos);
                        if (state.isAir()) return 0;
                        if (state.getBlock() == net.minecraft.block.Blocks.WATER && state.getFluidState().isStill()) return NativeRequestLanding.WATER;
                        if (!state.getFluidState().isEmpty()
                                || NativeRequestLanding.hazardous(Registry.BLOCK.getId(state.getBlock()).toString())) {
                            return Double.NaN;
                        }
                        net.minecraft.util.shape.VoxelShape shape = state.getCollisionShape(anchor.world, pos);
                        if (shape.isEmpty()) return 0;
                        double top = 0;
                        for (net.minecraft.util.math.BoundingBox box : shape.getBoundingBoxes()) {
                            top = Math.max(top, footprint.support(x, z, box.minX, box.minZ, box.maxX, box.maxZ, box.maxY));
                        }
                        return top > 0 ? top : Double.NaN;
                    });
        }

        @Override
        public void resetRequestFall(ServerPlayerEntity mover) {
            mover.fallDistance = 0;
            mover.setVelocity(0, 0, 0);
            mover.networkHandler.sendPacket(new net.minecraft.client.network.packet.EntityVelocityUpdateS2CPacket(mover));
        }

        @Override
        public Homes.Position defaultSpawn(ServerCommandSource source) {
            ServerWorld overworld = source.getMinecraftServer().getWorld(DimensionType.OVERWORLD);
            if (overworld == null) return null;
            LevelProperties props = overworld.getLevelProperties();
            return new Homes.Position(DimensionType.getId(DimensionType.OVERWORLD).toString(),
                    props.getSpawnX() + 0.5, props.getSpawnY(), props.getSpawnZ() + 0.5, 0.0F, 0.0F);
        }

        @Override
        public boolean teleport(ServerCommandSource source, ServerPlayerEntity player, Homes.Position destination) {
            DimensionType type = DimensionType.byId(new Identifier(destination.world));
            ServerWorld world = type == null ? null : source.getMinecraftServer().getWorld(type);
            if (world == null) return false;
            player.teleport(world, destination.x, destination.y, destination.z, destination.yaw, destination.pitch);
            return true;
        }

        @Override
        public void reply(ServerCommandSource source, String message) {
            source.sendFeedback(new TextComponent(NativeConfig.withoutRgb(message)), false);
        }

        @Override
        public int runWithCommandFeedback(Command<ServerCommandSource> command, CommandContext<ServerCommandSource> context)
                throws CommandSyntaxException {
            ServerCommandSource source = context.getSource();
            CommandOutput output = new CommandOutput() {
                @Override
                public void sendMessage(Component message) {
                    source.sendFeedback(commandFeedback(source, message), true);
                }

                @Override public boolean sendCommandFeedback() { return true; }
                @Override public boolean shouldTrackOutput() { return true; }
                @Override public boolean shouldBroadcastConsoleToOps() { return false; }
            };
            int level = 4;
            while (level > 0 && !source.hasPermissionLevel(level)) level--;
            ServerCommandSource forwarding = new ServerCommandSource(output, source.getPosition(), source.getRotation(),
                    source.getWorld(), level, source.getName(), source.getDisplayName(), source.getMinecraftServer(),
                    source.getEntity()).withEntityAnchor(source.getEntityAnchor());
            return command.run(context.copyFor(forwarding));
        }

        private Component commandFeedback(ServerCommandSource source, Component message) {
            if (!(message instanceof TranslatableComponent)) return message;
            TranslatableComponent component = (TranslatableComponent) message;
            String key = component.getKey();
            Object[] input = component.getParams();
            String[] args = new String[input.length];
            for (int index = 0; index < input.length; index++) {
                args[index] = input[index] instanceof Component ? ((Component) input[index]).getString() : String.valueOf(input[index]);
            }
            DimensionType dimension = key.startsWith("commands.weather.") ? DimensionType.OVERWORLD
                    : source.getWorld().getDimension().getType();
            String actor = source.getEntity() == null ? null : source.getDisplayName().getString();
            String localized = NativeCommandFeedback.format(config, key, args, actor,
                    NativeRtp.label(DimensionType.getId(dimension).toString()), java.util.function.UnaryOperator.identity());
            return localized == null ? message : new TextComponent(NativeConfig.withoutRgb(localized));
        }

        @Override
        public ServerCommandSource consoleSource(ServerCommandSource source) {
            return source.getMinecraftServer().getCommandSource();
        }

        @Override
        public void send(ServerPlayerEntity player, String message) {
            player.sendMessage(new TextComponent(NativeConfig.withoutRgb(message)));
        }

        @Override
        public void sendActionBar(ServerPlayerEntity player, String message) {
            player.networkHandler.sendPacket(new TitleS2CPacket(TitleS2CPacket.Action.ACTIONBAR,
                    new TextComponent(NativeConfig.withoutRgb(message))));
        }

        @Override
        public void broadcast(ServerCommandSource source, String message) {
            source.getMinecraftServer().getPlayerManager().sendToAll(new TextComponent(NativeConfig.withoutRgb(message)));
        }

        @Override
        public void heal(ServerPlayerEntity player) {
            player.setHealth(player.getHealthMaximum());
            player.getHungerManager().setFoodLevel(20);
            player.getHungerManager().add(20, 1.0F);
            player.extinguish();
        }

        @Override
        public void feed(ServerPlayerEntity player) {
            player.getHungerManager().setFoodLevel(20);
            player.getHungerManager().add(20, 1.0F);
        }

        @Override
        public boolean toggleFly(ServerPlayerEntity player) {
            boolean next = !player.abilities.allowFlying;
            player.abilities.allowFlying = next;
            if (!next) {
                player.abilities.flying = false;
            }
            player.sendAbilitiesUpdate();
            return next;
        }

        @Override
        public long lastActionStamp(ServerPlayerEntity player) {
            return player.getLastActionTime();
        }

        @Override
        public String gameMode(ServerPlayerEntity player) {
            return player.interactionManager.getGameMode().getName();
        }

        @Override
        public boolean setGameMode(ServerPlayerEntity player, String mode) {
            GameMode target;
            switch (mode.toLowerCase(Locale.ROOT)) {
                case "survival": target = GameMode.SURVIVAL; break;
                case "creative": target = GameMode.CREATIVE; break;
                case "adventure": target = GameMode.ADVENTURE; break;
                case "spectator": target = GameMode.SPECTATOR; break;
                default: return false;
            }
            player.setGameMode(target);
            return true;
        }

        @Override
        public int seaLevel(ServerPlayerEntity player) {
            return player.world.getSeaLevel();
        }

        @Override
        public int ping(ServerPlayerEntity player) {
            return Math.max(0, player.field_13967);
        }

        @Override
        public Long worldDayTime(ServerPlayerEntity player) {
            return player.world.getTimeOfDay();
        }

        /** 1.14's inventory uses the original 0–40 slot ordering, including armor and offhand. */
        @Override
        public ChatShare chatShare(ServerPlayerEntity player, String type) {
            MinecraftServer server = player.getServer();
            if (server == null || !server.isOnThread()) return null;
            boolean ender = "ender".equals(type);
            int first, last;
            switch (type) {
                case "item": first = last = player.getMainHandStack().isEmpty() ? 40 : player.inventory.selectedSlot; break;
                case "offhand": first = last = 40; break;
                case "inv": first = 0; last = 40; break;
                case "armor": first = 36; last = 39; break;
                case "ender": first = 0; last = 26; break;
                default: return null;
            }
            List<ChatShare.Item> items = new ArrayList<>();
            for (int slot = first; slot <= last; slot++) {
                ItemStack stack = ender ? player.getEnderChestInventory().getInvStack(slot) : player.inventory.getInvStack(slot);
                if (stack.isEmpty()) continue;
                items.add(new ChatShare.Item(slot, Registry.ITEM.getId(stack.getItem()).toString(),
                        stack.getDisplayName().getStringTruncated(100), stack.getAmount(),
                        stack.getDamage(), stack.getDurability(), stack.hasEnchantments()));
            }
            return new ChatShare(name(player), type, items);
        }

        @Override
        public Integer runAsServer(ServerCommandSource source, String command) {
            return source.getMinecraftServer().getCommandManager().execute(
                    source.getMinecraftServer().getCommandSource().withSilent(), command);
        }

        @Override
        public boolean setTime(ServerCommandSource source, long ticks) {
            source.getMinecraftServer().getCommandManager().execute(source.withSilent(), "time set " + ticks);
            return true;
        }

        @Override
        public boolean setWeather(ServerCommandSource source, String mode) {
            String clean;
            switch (mode.toLowerCase(Locale.ROOT)) {
                case "clear": clean = "clear"; break;
                case "rain": clean = "rain"; break;
                case "thunder": clean = "thunder"; break;
                default: return false;
            }
            source.getMinecraftServer().getCommandManager().execute(source.withSilent(), "weather " + clean);
            return true;
        }

        @Override
        public void clearInventory(ServerPlayerEntity player) {
            player.inventory.clear();
        }

        @Override
        public String heldItemId(ServerPlayerEntity player) {
            ItemStack stack = player.getMainHandStack();
            if (stack.isEmpty()) return null;
            return Registry.ITEM.getId(stack.getItem()).toString();
        }

        @Override
        public Boolean heldSkullHasOwner(ServerPlayerEntity player) {
            if (!"minecraft:player_head".equals(heldItemId(player))) return null;
            ItemStack stack = player.getMainHandStack();
            return stack.hasTag() && stack.getTag().containsKey("SkullOwner");
        }

        @Override
        public boolean setHeldSkullOwner(ServerPlayerEntity player, String owner) {
            if (!"minecraft:player_head".equals(heldItemId(player))) return false;
            player.getMainHandStack().getOrCreateTag().putString("SkullOwner", owner);
            return true;
        }

        @Override
        public int heldItemCount(ServerPlayerEntity player) {
            ItemStack stack = player.getMainHandStack();
            return stack.isEmpty() ? 0 : stack.getAmount();
        }

        @Override
        public int consumeHeldItem(ServerPlayerEntity player) {
            ItemStack stack = player.getMainHandStack();
            if (stack.isEmpty()) return 0;
            int count = stack.getAmount();
            player.setStackInHand(Hand.MAIN_HAND, ItemStack.EMPTY);
            return count;
        }

        @Override
        public Map<String, Integer> consumeSellableItems(ServerPlayerEntity player, Predicate<String> sellable) {
            int limit = Math.min(36, player.inventory.getInvSize());
            Map<String, Integer> sold = new LinkedHashMap<String, Integer>();
            for (int i = 0; i < limit; i++) {
                ItemStack stack = player.inventory.getInvStack(i);
                if (stack.isEmpty()) continue;
                String id = Registry.ITEM.getId(stack.getItem()).toString();
                if (!sellable.test(id)) continue;
                int count = stack.getAmount();
                player.inventory.setInvStack(i, ItemStack.EMPTY);
                Integer prev = sold.get(id);
                sold.put(id, prev == null ? count : prev + count);
            }
            return sold;
        }

        @Override
        public Object serverHandle(ServerCommandSource source) {
            return source.getMinecraftServer();
        }

        // -- Staff tools (/exp, /more, /break, /spawnmob, /invsee) --

        @Override
        public Experience.State experience(ServerPlayerEntity player) {
            return Experience.fromBar(player.experienceLevel, player.experienceProgress);
        }

        @Override
        public boolean setExperience(ServerPlayerEntity player, Experience.State state) {
            player.experienceProgress = state.progress();
            player.totalExperience = (int) Math.min(Integer.MAX_VALUE, state.total());
            player.setExperienceLevel(state.level()); // also marks the bar to be sent again
            return true;
        }

        @Override
        public int[] heldStack(ServerPlayerEntity player) {
            ItemStack held = player.getMainHandStack();
            return held.isEmpty() ? new int[]{0, 0} : new int[]{held.getAmount(), held.getMaxAmount()};
        }

        @Override
        public boolean setHeldCount(ServerPlayerEntity player, int count) {
            ItemStack held = player.getMainHandStack();
            if (held.isEmpty() || count < 1 || count > held.getMaxAmount()) return false;
            held.setAmount(count);
            player.container.sendContentUpdates();
            return true;
        }

        @Override
        public Boolean breakBlock(ServerPlayerEntity player, int x, int y, int z) {
            return player.interactionManager.tryBreakBlock(new BlockPos(x, y, z));
        }

        @Override
        public int[] targetBlock(ServerPlayerEntity player, int range) {
            Vec3d eye = player.getCameraPosVec(1.0F);
            Vec3d look = player.getRotationVec(1.0F);
            Vec3d end = eye.add(look.x * range, look.y * range, look.z * range);
            BlockHitResult hit = player.world.rayTrace(new RayTraceContext(eye, end, RayTraceContext.ShapeType.OUTLINE,
                    RayTraceContext.FluidHandling.NONE, player));
            if (hit == null || hit.getType() != HitResult.Type.BLOCK) return null;
            BlockPos pos = hit.getBlockPos();
            return new int[]{pos.getX(), pos.getY(), pos.getZ()};
        }

        @Override
        public Integer runAt(ServerCommandSource source, String worldId, double x, double y, double z, String command) {
            MinecraftServer server = source.getMinecraftServer();
            DimensionType type = DimensionType.byId(new Identifier(worldId));
            ServerWorld world = type == null ? null : server.getWorld(type);
            if (world == null) throw new IllegalArgumentException("unknown world " + worldId);
            ServerCommandSource at = server.getCommandSource().withWorld(world).withPosition(new Vec3d(x, y, z)).withSilent();
            try {
                return server.getCommandManager().getDispatcher().execute(command, at);
            } catch (CommandSyntaxException refused) {
                throw new IllegalArgumentException(refused.getMessage(), refused);
            }
        }

        @Override
        public boolean openMenu(ServerPlayerEntity viewer, String kind, final ServerPlayerEntity owner) {
            final String title;
            final ContainerProvider menu;
            if ("invsee".equals(kind)) {
                title = owner.getEntityName() + "'s Inventory";
                menu = (syncId, inventory, player) -> invseeMenu(syncId, inventory, owner);
            } else if ("enderchest".equals(kind)) {
                title = owner == viewer ? "Ender Chest" : owner.getEntityName() + "'s Ender Chest";
                menu = (syncId, inventory, player) -> GenericContainer.createGeneric9x3(syncId, inventory, owner.getEnderChestInventory());
            } else {
                return false;
            }
            viewer.openContainer(new NameableContainerProvider() {
                @Override
                public Component getDisplayName() {
                    return new TextComponent(title);
                }

                @Override
                public Container createMenu(int syncId, PlayerInventory inventory, PlayerEntity player) {
                    return menu.createMenu(syncId, inventory, player);
                }
            });
            return true;
        }

        // -- Acting as a player (/sudo): the same paths as a typed command or chat line --

        @Override
        public boolean runAs(ServerPlayerEntity player, String command) {
            player.getServer().getCommandManager().execute(player.getCommandSource(), "/" + command);
            return true;
        }

        @Override
        public boolean chatAs(ServerPlayerEntity player, String message) {
            player.networkHandler.onChatMessage(new ChatMessageC2SPacket(message));
            return true;
        }

        // -- Bans, on the server's own lists so the login check, /pardon and /banlist see them --

        @Override
        public boolean supportsBans() {
            return true;
        }

        @Override
        public boolean ban(ServerCommandSource source, UUID player, String name, long expiresAtMillis, String reason, String actor) {
            try {
                source.getMinecraftServer().getPlayerManager().getUserBanList().add(new BannedPlayerEntry(new GameProfile(player, name),
                        new Date(), actor, expiresAtMillis > 0L ? new Date(expiresAtMillis) : null, reason));
                return true;
            } catch (RuntimeException failure) {
                return false;
            }
        }

        @Override
        public int pardon(ServerCommandSource source, String name) {
            BannedPlayerList bans = source.getMinecraftServer().getPlayerManager().getUserBanList();
            int removed = 0;
            for (BannedPlayerEntry entry : new ArrayList<BannedPlayerEntry>(bans.values())) {
                if (!name.equalsIgnoreCase(entry.asTextComponent().getString())) continue;
                bans.removeEntry(entry);
                removed++;
            }
            return removed;
        }

        @Override
        public boolean banIp(ServerCommandSource source, String address, long expiresAtMillis, String reason, String actor) {
            try {
                source.getMinecraftServer().getPlayerManager().getIpBanList().add(new BannedIpEntry(address, new Date(), actor,
                        expiresAtMillis > 0L ? new Date(expiresAtMillis) : null, reason));
                return true;
            } catch (RuntimeException failure) {
                return false;
            }
        }

        @Override
        public int pardonIp(ServerCommandSource source, String address) {
            BannedIpList bans = source.getMinecraftServer().getPlayerManager().getIpBanList();
            if (!bans.isBanned(address)) return 0;
            bans.remove(address);
            return 1;
        }

        @Override
        public List<NativeBan> bans(ServerCommandSource source) {
            long now = System.currentTimeMillis();
            List<NativeBan> out = new ArrayList<NativeBan>();
            for (BannedPlayerEntry entry : source.getMinecraftServer().getPlayerManager().getUserBanList().values()) {
                NativeBan ban = new NativeBan(entry.asTextComponent().getString(), false, entry.getReason(), entry.getSource(),
                        entry.getExpiryDate() == null ? 0L : entry.getExpiryDate().getTime());
                if (!ban.isExpired(now)) out.add(ban);
            }
            for (BannedIpEntry entry : source.getMinecraftServer().getPlayerManager().getIpBanList().values()) {
                NativeBan ban = new NativeBan(entry.asTextComponent().getString(), true, entry.getReason(), entry.getSource(),
                        entry.getExpiryDate() == null ? 0L : entry.getExpiryDate().getTime());
                if (!ban.isExpired(now)) out.add(ban);
            }
            return out;
        }

        @Override
        public String addressOf(ServerPlayerEntity player) {
            SocketAddress address = player.networkHandler.client.getAddress();
            if (address instanceof InetSocketAddress && ((InetSocketAddress) address).getAddress() != null) {
                return ((InetSocketAddress) address).getAddress().getHostAddress();
            }
            return address == null ? null : address.toString();
        }

        // -- Gameplay that 1.14 can do (menus, speeds and random teleport need newer adapters) --

        @Override
        public Boolean god(ServerPlayerEntity player) {
            return player.abilities.invulnerable;
        }

        @Override
        public boolean setGod(ServerPlayerEntity player, boolean on) {
            player.abilities.invulnerable = on;
            player.sendAbilitiesUpdate();
            return true;
        }

        @Override
        public boolean isFlying(ServerPlayerEntity player) {
            return player.abilities.flying;
        }

        @Override
        public boolean extinguish(ServerPlayerEntity player) {
            player.extinguish();
            return true;
        }

        @Override
        public boolean ignite(ServerPlayerEntity player, int seconds) {
            player.setOnFireFor(seconds);
            return true;
        }

        @Override
        public String wearHeldItem(ServerPlayerEntity player) {
            ItemStack hand = player.getMainHandStack();
            if (hand.isEmpty()) return "";
            ItemStack helmet = player.getEquippedStack(EquipmentSlot.HEAD);
            player.setEquippedStack(EquipmentSlot.HEAD, hand.copy());
            player.setStackInHand(Hand.MAIN_HAND, helmet.isEmpty() ? ItemStack.EMPTY : helmet.copy());
            return Registry.ITEM.getId(hand.getItem()).toString();
        }

        @Override
        public List<String> repair(ServerPlayerEntity player, boolean all) {
            List<String> repaired = new ArrayList<String>();
            if (all) {
                for (int slot = 0; slot < player.inventory.getInvSize(); slot++) {
                    ItemStack stack = player.inventory.getInvStack(slot);
                    if (repairOne(stack)) repaired.add(Registry.ITEM.getId(stack.getItem()).toString());
                }
            } else if (repairOne(player.getMainHandStack())) {
                repaired.add(Registry.ITEM.getId(player.getMainHandStack().getItem()).toString());
            }
            return repaired;
        }

        private boolean repairOne(ItemStack stack) {
            if (stack.isEmpty() || !stack.isDamaged()) return false;
            stack.setDamage(0);
            return true;
        }

        @Override
        public Boolean nightVision(ServerPlayerEntity player) {
            for (StatusEffectInstance effect : player.getStatusEffects()) {
                if ("effect.minecraft.night_vision".equals(effect.getTranslationKey())) return true;
            }
            return false;
        }

        @Override
        public boolean setNightVision(ServerPlayerEntity player, boolean on) {
            String name = player.getEntityName();
            if (!name.matches("[A-Za-z0-9_.+-]{1,32}")) return false;
            MinecraftServer server = player.getServer();
            server.getCommandManager().execute(server.getCommandSource().withSilent(), on
                    ? "effect give " + name + " minecraft:night_vision 1000000 0 true"
                    : "effect clear " + name + " minecraft:night_vision");
            return true;
        }

        @Override
        public void playSound(ServerPlayerEntity player, String sound, float volume, float pitch) {
            String name = player.getEntityName();
            if (sound == null || !sound.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || !name.matches("[A-Za-z0-9_.+-]{1,32}")) return;
            try {
                MinecraftServer server = player.getServer();
                String command = String.format(Locale.ROOT, "playsound %s master %s %.2f %.2f %.2f %.3f %.3f", sound,
                        name, player.x, player.y, player.z, volume, pitch);
                // The console stands in the overworld, and /playsound plays in its source's world.
                String dimension = DimensionType.getId(player.dimension).toString();
                if (dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) command = "execute in " + dimension + " run " + command;
                server.getCommandManager().execute(server.getCommandSource().withSilent(), command);
            } catch (RuntimeException | LinkageError ignored) {
                // A message sound is decoration; never fail the message for it.
            }
        }

        @Override
        public int maxPlayers(ServerCommandSource source) {
            return source.getMinecraftServer().getMaxPlayerCount();
        }

        @Override
        public String serverName(ServerCommandSource source) {
            return source.getMinecraftServer().getServerModName();
        }

        @Override
        public String versionLine(ServerCommandSource source) {
            return about;
        }

        @Override
        public void send(ServerPlayerEntity player, NativeText line) {
            Component out = new TextComponent("");
            for (NativeText.Part part : line.parts()) {
                Component piece = new TextComponent(NativeConfig.withoutRgb(part.text));
                if (part.interactive()) {
                    Style style = new Style();
                    if (part.command != null) {
                        style.setClickEvent(new ClickEvent(part.run ? ClickEvent.Action.RUN_COMMAND
                                : ClickEvent.Action.SUGGEST_COMMAND, part.command));
                    }
                    if (part.hover != null) {
                        style.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new TextComponent(NativeConfig.withoutRgb(part.hover))));
                    }
                    piece.setStyle(style);
                }
                out.append(piece);
            }
            player.sendMessage(out);
        }

        @Override
        public CommandDispatcher<ServerCommandSource> commandDispatcher(ServerCommandSource source) {
            return source.getMinecraftServer().getCommandManager().getDispatcher();
        }

        @Override
        public void refreshCommands(ServerPlayerEntity player) {
            player.server.getCommandManager().sendCommandTree(player);
        }

        @Override
        public ServerCommandSource sourceOf(ServerPlayerEntity player) {
            return player.getCommandSource();
        }
    }

    private static void playerUtility(CommandDispatcher<ServerCommandSource> dispatcher, String name,
                                      Function<ServerPlayerEntity, String> output, String... aliases) {
        String[] labels = new String[aliases.length + 1];
        labels[0] = name;
        System.arraycopy(aliases, 0, labels, 1, aliases.length);
        register(dispatcher, CommandManager.literal("allium:" + name)
                .executes(ctx -> reply(ctx.getSource(), output.apply(ctx.getSource().getPlayer())))
                .then(CommandManager.argument("player", EntityArgumentType.player())
                        .requires(source -> source.hasPermissionLevel(2))
                        .executes(ctx -> reply(ctx.getSource(), output.apply(EntityArgumentType.getPlayer(ctx, "player"))))), labels);
    }

    private static void register(CommandDispatcher<ServerCommandSource> dispatcher,
                                 LiteralArgumentBuilder<ServerCommandSource> command, String... labels) {
        NativeCommandTree.register(dispatcher, command, labels);
    }

    private static int reply(ServerCommandSource source, String text) {
        source.sendFeedback(new TextComponent(text), false);
        return 1;
    }

    /** /invsee's cells: 0-35 storage, 36-39 helmet to boots, 40 off-hand, 41-44 locked. */
    static final int INVSEE_LOCKED = 41;
    static final int INVSEE_SIZE = 45;

    static int invseeSlot(int cell) {
        if (cell >= 0 && cell < 36) return cell;
        switch (cell) {
            case 36: return 39;
            case 37: return 38;
            case 38: return 37;
            case 39: return 36;
            case 40: return 40;
            default: return -1;
        }
    }

    /** Five rows over the owner's inventory; the four cells after the off-hand take nothing and give nothing. */
    private static GenericContainer invseeMenu(int syncId, PlayerInventory viewerInventory, final ServerPlayerEntity owner) {
        final PlayerInventory storage = owner.inventory;
        final BasicInventory view = new BasicInventory(INVSEE_SIZE) {
            @Override
            public ItemStack getInvStack(int cell) {
                int slot = invseeSlot(cell);
                return slot < 0 ? ItemStack.EMPTY : storage.getInvStack(slot);
            }

            @Override
            public void setInvStack(int cell, ItemStack stack) {
                int slot = invseeSlot(cell);
                if (slot >= 0) storage.setInvStack(slot, stack);
            }

            @Override
            public ItemStack takeInvStack(int cell, int amount) {
                int slot = invseeSlot(cell);
                return slot < 0 ? ItemStack.EMPTY : storage.takeInvStack(slot, amount);
            }

            @Override
            public ItemStack removeInvStack(int cell) {
                int slot = invseeSlot(cell);
                return slot < 0 ? ItemStack.EMPTY : storage.removeInvStack(slot);
            }

            @Override
            public boolean isInvEmpty() {
                return storage.isInvEmpty();
            }

            @Override
            public void markDirty() {
                storage.markDirty();
            }

            @Override
            public boolean canPlayerUseInv(PlayerEntity player) {
                return true;
            }

            @Override
            public void clear() {
                // Never clears the owner's inventory.
            }
        };
        GenericContainer menu = new GenericContainer(ContainerType.GENERIC_9X5, syncId, viewerInventory, view, 5) {
            @Override
            public boolean canUse(PlayerEntity player) {
                return !owner.removed;
            }

            @Override
            public boolean canInsertIntoSlot(Slot slot) {
                return slot.inventory != view || invseeSlot(slot.id) >= 0; // the view's slots come first, so id is the cell
            }

            @Override
            public ItemStack transferSlot(PlayerEntity player, int index) {
                if (index < INVSEE_SIZE) return invseeSlot(index) < 0 ? ItemStack.EMPTY : super.transferSlot(player, index);
                Slot from = this.slotList.get(index);
                if (from == null || !from.hasStack()) return ItemStack.EMPTY;
                ItemStack moving = from.getStack();
                ItemStack before = moving.copy();
                if (!this.insertItem(moving, 0, 36, false)) return ItemStack.EMPTY;
                if (moving.isEmpty()) from.setStack(ItemStack.EMPTY);
                else from.markDirty();
                return before;
            }
        };
        for (int cell = INVSEE_LOCKED; cell < INVSEE_SIZE; cell++) {
            Slot shown = menu.slotList.get(cell);
            Slot locked = new Slot(view, cell, shown.xPosition, shown.yPosition) {
                @Override
                public boolean canInsert(ItemStack stack) {
                    return false;
                }

                @Override
                public boolean canTakeItems(PlayerEntity player) {
                    return false;
                }
            };
            locked.id = cell;
            menu.slotList.set(cell, locked);
        }
        return menu;
    }
}
