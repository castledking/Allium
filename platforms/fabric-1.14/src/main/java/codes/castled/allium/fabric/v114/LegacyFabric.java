package codes.castled.allium.fabric.v114;

import codes.castled.allium.brigadier.NativeChatCommands;
import codes.castled.allium.brigadier.NativeCommandTree;
import codes.castled.allium.brigadier.NativeAutoRestart;
import codes.castled.allium.brigadier.NativeCommands;
import codes.castled.allium.brigadier.NativeHide;
import codes.castled.allium.brigadier.NativePlatform;
import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.TeleportRequests;
import codes.castled.allium.portable.UtilityMessages;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.event.server.ServerTickCallback;
import net.fabricmc.fabric.api.registry.CommandRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.command.arguments.EntityArgumentType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.item.ItemStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.registry.Registry;
import net.minecraft.world.GameMode;
import net.minecraft.world.dimension.DimensionType;
import net.minecraft.world.level.LevelProperties;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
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
        String version = loader.getModContainer("allium").get().getMetadata().getVersion().getFriendlyString();
        Path dataDir = loader.getGameDirectory().toPath().resolve("plugins").resolve("Allium").toAbsolutePath().normalize();
        final Fabric114Platform platform = new Fabric114Platform(dataDir, UtilityMessages.version(version, "Fabric", "1.14"));
        // Fabric API for 1.14 has no join or quit event: compare the player list every tick instead.
        ServerTickCallback.EVENT.register(server -> {
            watchConnections(platform, server);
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
            playerUtility(dispatcher, "ping", player -> UtilityMessages.ping(player.getEntityName(), player.field_13967), "pong");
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

        Fabric114Platform(Path dataDirectory, String about) {
            this.dataDirectory = dataDirectory;
            this.about = about;
            this.config = new NativeConfig(dataDirectory);
            UtilityMessages.useLang(this.config);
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
            player.networkHandler.disconnect(new TextComponent(reason));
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
            source.sendFeedback(new TextComponent(message), false);
        }

        @Override
        public void send(ServerPlayerEntity player, String message) {
            player.sendMessage(new TextComponent(message));
        }

        @Override
        public void broadcast(ServerCommandSource source, String message) {
            source.getMinecraftServer().getPlayerManager().sendToAll(new TextComponent(message));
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
                Component piece = new TextComponent(part.text);
                if (part.interactive()) {
                    Style style = new Style();
                    if (part.command != null) {
                        style.setClickEvent(new ClickEvent(part.run ? ClickEvent.Action.RUN_COMMAND
                                : ClickEvent.Action.SUGGEST_COMMAND, part.command));
                    }
                    if (part.hover != null) {
                        style.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new TextComponent(part.hover)));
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
}
