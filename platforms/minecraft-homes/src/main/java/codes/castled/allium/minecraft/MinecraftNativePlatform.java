package codes.castled.allium.minecraft;

import codes.castled.allium.brigadier.NativeAccessCommands;
import codes.castled.allium.brigadier.NativeChatCommands;
import codes.castled.allium.brigadier.NativeCommands;
import codes.castled.allium.brigadier.NativeHide;
import codes.castled.allium.brigadier.NativePlatform;
import codes.castled.allium.brigadier.NativeRtpCommands;
import codes.castled.allium.brigadier.NativeTextCommands;
import codes.castled.allium.brigadier.NativeUpdates;
import codes.castled.allium.brigadier.NativeVanishLevels;
import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.minecraft.ChunkMapVanishAccess;
import codes.castled.allium.minecraft.TrackedEntityVanishAccess;
import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.NativeBan;
import codes.castled.allium.portable.NativeCommandFeedback;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRequestLanding;
import codes.castled.allium.portable.NativeRtp;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeTickRate;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.TeleportRequests;
import codes.castled.allium.portable.UtilityMessages;
import codes.castled.allium.xp.Experience;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.BanListEntry;
import net.minecraft.server.players.IpBanList;
import net.minecraft.server.players.IpBanListEntry;
import net.minecraft.server.players.UserBanList;
import net.minecraft.server.players.UserBanListEntry;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.CartographyTableMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.inventory.LoomMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.inventory.SmithingMenu;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * Shared Mojang-mapped {@link NativePlatform} implementation for Fabric 1.20.1/1.21.11/26.x
 * and NeoForge 1.20.2/26.x. Stores configuration, language files, text pages, and flatfile data
 * under {@code <serverRoot>/plugins/Allium}.
 */
public final class MinecraftNativePlatform implements NativePlatform<CommandSourceStack, ServerPlayer> {
    private static final TeleportRequests TELEPORTS = new TeleportRequests();
    private static final DirectMessages MESSAGES = new DirectMessages();
    private static final NativeEconomy.PendingConfirmations PAY_CONFIRMATIONS = new NativeEconomy.PendingConfirmations();
    private static final NativePlayerInfo.SessionState PLAYER_SESSIONS = new NativePlayerInfo.SessionState();
    private static final NativeTextPages.BroadcastState BROADCASTS = new NativeTextPages.BroadcastState();
    private static final NativeModeration.SessionState MOD_STATE = new NativeModeration.SessionState();
    private static final NativeDiscordRelay DISCORD = new NativeDiscordRelay();
    private static final NativeRtpRuntime RTP = new NativeRtpRuntime();
    private static final NativeHide HIDE = new NativeHide();
    private static final MinecraftGlow GLOW = new MinecraftGlow();
    private static final codes.castled.allium.brigadier.NativeCommandSpy COMMAND_SPY = new codes.castled.allium.brigadier.NativeCommandSpy();
    private static final AtomicBoolean FABRIC_DAMAGE_HOOKED = new AtomicBoolean(false);
    /** CommandSourceStack's CommandSource: who the output goes to, which /execute as keeps. Null when unreadable. */
    private static final java.lang.reflect.Field OUTPUT = outputField();
    /** How this game version makes text clickable; null sends plain text. */
    private static volatile ClickStyler clickStyler;
    private static final AtomicBoolean FABRIC_LIFECYCLE_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean FABRIC_CONFIGURATION_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean FABRIC_TICK_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean FABRIC_INTERACTIONS_HOOKED = new AtomicBoolean(false);
    private static volatile boolean powerToolHooks;
    private static final AtomicBoolean COMPANION_HOOKED = new AtomicBoolean(false);
    /** Set once the loader ticks Allium every server tick, which random teleport searches and portals need. */
    private static final AtomicBoolean TICKING = new AtomicBoolean(false);
    private static final NativeTickRate TICK_RATE = new NativeTickRate();
    /** TNT lit by /antioch and /nuke, exploded by Allium (breaking no blocks) just before vanilla would. Server thread only. */
    private static final List<PrimedTnt> HARMLESS_TNT = new ArrayList<PrimedTnt>();
    /** Vanish verdicts by viewer/target pair ({@code {hidden, expiryMillis}}), recomputed at most every two seconds: the permission checks are too costly for every tracking update. */
    private static final Map<String, long[]> VANISH_VERDICTS = new ConcurrentHashMap<String, long[]>();
    /** Viewer/target pairs Allium has hidden, so each hide and show transition is sent once. */
    private static final Set<String> VANISH_HIDDEN_PAIRS = ConcurrentHashMap.newKeySet();
    private static int vanishSyncTicks;
    private static volatile MinecraftNativePlatform active;
    static MinecraftNativePlatform current() { return active; }
    private PowerTools<CommandSourceStack, ServerPlayer> powerTools;

    /** Optional server addon supplied by adapters that include Voting. One instance across command rebuilds. */
    public interface Voting {
        void register(CommandDispatcher<CommandSourceStack> dispatcher, MinecraftNativePlatform platform);
        void tick(MinecraftServer server);
        void join(ServerPlayer player);
        void quit(ServerPlayer player);
        void stop();
    }

    private static volatile Voting voting;

    public static void useVoting(Voting addon) {
        voting = addon;
    }

    boolean visible(CommandSourceStack source, ServerPlayer other) {
        ServerPlayer viewer = playerOrNull(source);
        return viewer == null || !vanishHiddenFrom(viewer, other);
    }

    private static NativeUpdates<CommandSourceStack, ServerPlayer> updates;
    private static volatile BiConsumer<ServerPlayer, NativeUpdates.Changelog> updateDialog;

    public static void configureUpdater(Path dataFolder, Path origin, Path mods, String version,
                                        codes.castled.allium.portable.update.UpdatePlatform platform) {
        updates = new NativeUpdates<>(dataFolder, mods, origin, version, platform);
    }

    @Override
    public NativeUpdates<CommandSourceStack, ServerPlayer> updates() {
        return updates;
    }

    public static void useUpdateDialog(BiConsumer<ServerPlayer, NativeUpdates.Changelog> renderer) {
        updateDialog = renderer;
    }

    @Override
    public boolean showUpdateChangelog(ServerPlayer player, NativeUpdates.Changelog changelog) {
        BiConsumer<ServerPlayer, NativeUpdates.Changelog> renderer = updateDialog;
        if (renderer == null) return false;
        try {
            renderer.accept(player, changelog);
            return true;
        } catch (LinkageError unavailable) {
            updateDialog = null;
            return false;
        }
    }

    private final Path dataDirectory;
    private final NativeConfig config;
    private final NativePlayerInfo playerInfo;
    private final Predicate<CommandSourceStack> gamemaster;
    private final Function<ServerPlayer, ServerLevel> levelOf;
    private final Function<ServerLevel, String> worldId;
    private final Function<ServerLevel, BlockPos> spawnPos;
    private final ToIntFunction<ServerPlayer> latencyOf;
    private final Function<Item, String> itemIdOf;
    private final Map<String, Item> registeredItems = new LinkedHashMap<>();
    private final MinecraftHomes.Teleport teleport;
    private final String about;

    /** Gives text a click (running or suggesting {@code command}) and hover; the API differs between game versions. */
    public interface ClickStyler {
        MutableComponent style(MutableComponent text, String command, boolean run, Component hover);
    }

    /** Set once by the loader adapter, before players join. */
    public static void useClickEvents(ClickStyler styler) {
        clickStyler = styler;
    }

    /** Item metadata stored in NBT before 1.20.5 and data components after. */
    public interface ItemText {
        String TOOL_KEY = "allium:powertool";
        String powerTool(ItemStack stack);
        void powerTool(ItemStack stack, String data);

        boolean hasSkullOwner(ItemStack stack);

        void setSkullOwner(ItemStack stack, String name);

        /** The custom name, or null when the item has none. */
        Component customName(ItemStack stack);

        /** Sets the custom name; null removes it. */
        void setCustomName(ItemStack stack, Component name);

        List<Component> lore(ItemStack stack);

        /** Sets the lore lines; an empty list removes the lore. */
        void setLore(ItemStack stack, List<Component> lines);

        /**
         * The item's own data in /give syntax: {@code {...}} NBT before 1.20.5, {@code [...]} changed
         * components after; empty when it has none.
         */
        String rawData(ItemStack stack, ServerPlayer holder);
    }

    /** This game version's crafting table, for {@code /condense}. */
    public interface Crafting {
        /**
         * What a size-by-size grid (1, 2 or 3) holding one of {@code item} in every cell crafts, or an
         * empty stack when nothing does or the recipe would leave items behind (as a honey bottle does).
         */
        ItemStack craft(ServerPlayer player, ItemStack item, int size);
    }

    /** Where this game version would respawn a player at their bed or charged anchor. */
    public interface Respawns {
        /** The spot, without using up an anchor charge; null when there is none or it is blocked. */
        Respawn find(ServerPlayer player);
    }

    /** A respawn spot: its world and where and which way the player stands. */
    public static final class Respawn {
        final ServerLevel level;
        final double x, y, z;
        final float yaw, pitch;

        public Respawn(ServerLevel level, double x, double y, double z, float yaw, float pitch) {
            this.level = level;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    private static volatile Respawns respawns;
    private static volatile Crafting crafting;

    /** A game version's enchantment registry and rules, for {@code /allium:enchant}. */
    public interface Enchanting {
        /** Every enchantment id the server knows, {@code minecraft:sharpness} first-class. */
        List<String> ids(MinecraftServer server);

        /**
         * Sets {@code id} to {@code level} on {@code held} (never empty), storing it on an enchanted book;
         * level 0 removes it. Unless {@code unsafe}: the item must take it, it may not clash with another
         * and the level is lowered to the maximum. The outcome names the enchantment and the clash by id.
         */
        codes.castled.allium.brigadier.NativeEnchanting.Outcome apply(ServerPlayer player, ItemStack held, String id, int level, boolean unsafe);
    }

    private static volatile Enchanting enchanting;

    /** A game version's firework rocket data: data components from 1.20.5, NBT before. */
    public interface Fireworks {
        /** The explosions on a firework rocket stack. */
        int explosions(ItemStack rocket);

        /** The rocket's flight power. */
        int power(ItemStack rocket);

        /** Takes the explosions off ({@code clear}), sets the flight ({@code power}, when given) and adds {@code add}. */
        void edit(ItemStack rocket, boolean clear, Integer power, List<codes.castled.allium.brigadier.NativeFireworks.Explosion> add);
    }

    private static volatile Fireworks fireworks;

    /** Installs this game version's firework data; null leaves {@code /firework} unsupported. */
    public static void useFireworks(Fireworks data) {
        fireworks = data;
    }

    /** Installs this game version's enchantments; null leaves {@code /allium:enchant} unsupported. */
    public static void useEnchanting(Enchanting rules) {
        enchanting = rules;
    }

    private static volatile java.util.function.Function<ServerPlayer, String> clientLanguage;

    /**
     * Installs how to read a player's client language ({@code zh_cn}) for
     * {@code settings.per-player-locale}; 1.20.1 does not keep it, so it leaves this unset and
     * every player reads the server's locale.
     */
    public static void useClientLanguage(java.util.function.Function<ServerPlayer, String> language) {
        clientLanguage = language;
    }

    /** Installs this game version's crafting lookup; null leaves {@code /condense} unsupported. */
    public static void useCrafting(Crafting lookup) {
        crafting = lookup;
    }

    /** Set once by the loader adapter; without it /bed reports an unsupported version. */
    public static void useRespawns(Respawns lookup) {
        respawns = lookup;
    }

    /** How this game version tells one player the time and reads a world's day time (/ptime). */
    public interface PlayerClock {
        /** The world's day time in ticks, or -1 when it has no clock of its own (the Nether). */
        long dayTime(ServerLevel level);

        /** A packet giving one player this day time, moving or frozen; null when the world has no clock. */
        net.minecraft.network.protocol.Packet<?> time(ServerLevel level, long dayTime, boolean moving);

        /** The world's own time for one player, after a reset; null to wait for the game's next sync. */
        net.minecraft.network.protocol.Packet<?> worldTime(ServerLevel level);
    }

    private static volatile PlayerClock playerClock;
    /** Players' own time {ticks, 1 relative or 0 frozen} and weather (true storm), until they leave. */
    private static final Map<UUID, long[]> PLAYER_TIME = new java.util.concurrent.ConcurrentHashMap<UUID, long[]>();
    private static final Map<UUID, Boolean> PLAYER_WEATHER = new java.util.concurrent.ConcurrentHashMap<UUID, Boolean>();

    /** Set once by the loader adapter, before players join. */
    public static void usePlayerClock(PlayerClock clock) {
        playerClock = clock;
    }

    /** How this game version stores item names and lore; null leaves /rename and /lore off. */
    private static volatile ItemText itemText;

    /** Set once by the loader adapter, before players join. */
    public static void useItemText(ItemText text) {
        itemText = text;
    }

    /**
     * Game members that moved after the version these sources are compiled against. The remapped
     * Fabric adapters keep the direct calls below; the 26.x adapters, which one JAR runs on 26.1 to
     * 26.4, replace them with lookups that follow the renames.
     */
    public interface GameCompat {
        /** Called with the dispatcher Allium registers into, each time commands are rebuilt. */
        void registered(CommandDispatcher<CommandSourceStack> dispatcher);

        /** The server's full command tree. */
        CommandDispatcher<CommandSourceStack> dispatcher(MinecraftServer server);

        /** Runs a command line as the source right away and returns its result. */
        default int execute(MinecraftServer server, CommandSourceStack source, String command)
                throws com.mojang.brigadier.exceptions.CommandSyntaxException {
            return dispatcher(server).execute(command, source);
        }

        /** Whether a command line parses completely for the source and ends at a command. */
        default boolean parses(MinecraftServer server, CommandSourceStack source, String command) {
            com.mojang.brigadier.ParseResults<CommandSourceStack> parsed = dispatcher(server).parse(command, source);
            return parsed.getExceptions().isEmpty() && !parsed.getReader().canRead() && parsed.getContext().getCommand() != null;
        }

        /** The lightning bolt entity type. */
        EntityType<?> lightningBolt();

        /** Colours a team by a chat colour name such as {@code dark_aqua}. */
        void teamColor(net.minecraft.world.scores.PlayerTeam team, String colour);
    }

    /** The direct calls, for game versions that have these members under these names. */
    static final class DirectCompat implements GameCompat {
        @Override
        public void registered(CommandDispatcher<CommandSourceStack> dispatcher) {
        }

        @Override
        public CommandDispatcher<CommandSourceStack> dispatcher(MinecraftServer server) {
            return server.getCommands().getDispatcher();
        }

        @Override
        public EntityType<?> lightningBolt() {
            return EntityType.LIGHTNING_BOLT;
        }

        @Override
        public void teamColor(net.minecraft.world.scores.PlayerTeam team, String colour) {
            net.minecraft.ChatFormatting format = net.minecraft.ChatFormatting.getByName(colour);
            if (format != null) team.setColor(format);
        }
    }

    private static volatile GameCompat gameCompat = new DirectCompat();

    /** Set once by the loader adapter, before commands are registered. */
    public static void useGameCompat(GameCompat compat) {
        gameCompat = compat;
    }

    static GameCompat gameCompat() {
        return gameCompat;
    }

    /** Builds the /invsee menu; the 26.x adapters subclass {@link InvseeMenu} to guard its locked cells. */
    public interface InvseeMenus {
        InvseeMenu create(int id, Inventory viewerInventory, SimpleContainer view, ServerPlayer owner);
    }

    private static volatile InvseeMenus invseeMenus = InvseeMenu::new;

    /** Set once by the loader adapter, before players join. */
    public static void useInvseeMenus(InvseeMenus menus) {
        invseeMenus = menus;
    }

    public MinecraftNativePlatform(String about, Path dataDirectory,
                                   Predicate<CommandSourceStack> gamemaster,
                                   Function<ServerPlayer, ServerLevel> levelOf,
                                   Function<ServerLevel, String> worldId,
                                   Function<ServerLevel, BlockPos> spawnPos,
                                   ToIntFunction<ServerPlayer> latencyOf,
                                   Function<Item, String> itemIdOf,
                                   MinecraftHomes.Teleport teleport) {
        this.dataDirectory = (dataDirectory != null ? dataDirectory : Paths.get("plugins", "Allium"))
                .toAbsolutePath().normalize();
        this.config = new NativeConfig(this.dataDirectory);
        this.playerInfo = new NativePlayerInfo(this.dataDirectory);
        UtilityMessages.useLang(this.config);
        this.gamemaster = gamemaster;
        this.levelOf = levelOf;
        this.worldId = worldId;
        this.spawnPos = spawnPos;
        this.latencyOf = latencyOf;
        this.itemIdOf = itemIdOf;
        for (Item item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
            registeredItems.put(itemIdOf.apply(item), item);
        }
        this.teleport = teleport;
        this.about = about;
    }

    /**
     * Registers every native command. {@code about} is the {@code /allium version} line, such as
     * "Allium 1.0.2 on Fabric (Minecraft 1.21.11)".
     */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, String about,
                                Path dataDirectory,
                                Predicate<CommandSourceStack> gamemaster,
                                Function<ServerPlayer, ServerLevel> levelOf,
                                Function<ServerLevel, String> worldId,
                                Function<ServerLevel, BlockPos> spawnPos,
                                ToIntFunction<ServerPlayer> latencyOf,
                                Function<Item, String> itemIdOf,
                                MinecraftHomes.Teleport teleport) {
        gameCompat.registered(dispatcher);
        MinecraftNativePlatform instance = new MinecraftNativePlatform(
                about, dataDirectory, gamemaster, levelOf, worldId, spawnPos, latencyOf, itemIdOf, teleport);
        if (updates != null) updates.configure(instance.config);
        active = instance;
        MinecraftPlaceholders.registerNickname(MinecraftNativePlatform::placeholderNickname);
        NativeCommands.register(dispatcher, instance, TELEPORTS, MESSAGES, PAY_CONFIRMATIONS,
                PLAYER_SESSIONS, BROADCASTS, MOD_STATE, DISCORD, RTP, HIDE);
        registerItemCommands("NativeKitCommands", dispatcher, instance);
        registerItemCommands("NativeGiveCommands", dispatcher, instance);
        registerItemCommands("NativeXpBottleCommands", dispatcher, instance);
        registerItemCommands("NativeChequeCommands", dispatcher, instance);
        registerItemCommands("NativePowerToolCommands", dispatcher, instance);
        if (voting != null) voting.register(dispatcher, instance);
    }

    private static Component placeholderNickname(ServerPlayer player) {
        String nickname = PLAYER_SESSIONS.nicknameForPlaceholder(active.playerInfo, player.getUUID(), player.getScoreboardName());
        return MinecraftLanguageText.component(NativePlayerInfo.translateColorCodes(nickname));
    }

    /** These command groups use allium-core, which the standalone NeoForge 1.20.2 adapter omits. */
    private static void registerItemCommands(String name, CommandDispatcher<CommandSourceStack> dispatcher,
                                             MinecraftNativePlatform instance) {
        try {
            Class<?> commands = Class.forName("codes.castled.allium.brigadier." + name);
            commands.getMethod("register", CommandDispatcher.class, NativePlatform.class, com.mojang.brigadier.suggestion.SuggestionProvider.class)
                    .invoke(null, dispatcher, instance, NativeCommands.onlinePlayers(instance, MOD_STATE));
        } catch (ClassNotFoundException absent) {
            // This adapter lacks the item library.
        } catch (ReflectiveOperationException | LinkageError failed) {
            System.err.println("[Allium] " + name + " unavailable: " + (failed.getCause() == null ? failed : failed.getCause()));
        }
    }

    /** Called by the loader at the end of every server tick. */
    public static void handleTick(MinecraftServer server) {
        MinecraftNativePlatform current = active;
        if (current == null || server == null) return;
        TICK_RATE.tick(System.nanoTime());
        if (codes.castled.allium.chatshare.NativeChatBridge.needsHost())
            codes.castled.allium.chatshare.NativeChatBridge.start(current.dataDirectory, new MinecraftChatHost(server, MOD_STATE));
        if (current.powerTools != null) current.powerTools.tick();
        if (voting != null) voting.tick(server);
        CommandSourceStack console = server.createCommandSourceStack();
        if (updates != null) updates.tick(current, console);
        NativeRtpCommands.tick(current, console, RTP, TELEPORTS, MOD_STATE);
        NativeTextCommands.tick(current, console, BROADCASTS, PLAYER_SESSIONS, MOD_STATE);
        codes.castled.allium.brigadier.NativeAfk.tick(current, console, PLAYER_SESSIONS, MOD_STATE);
        codes.castled.allium.brigadier.NativeActionBarCommands.tick(current, console);
        codes.castled.allium.brigadier.NativeFallProtection.tick(current, console);
        codes.castled.allium.brigadier.NativeUnlimited.tick(current, console);
        codes.castled.allium.brigadier.NativeCompanionCommands.tick(current, console);
        tickHarmlessTnt();
        GLOW.tick(server);
        if (!PLAYER_TIME.isEmpty() || !PLAYER_WEATHER.isEmpty()) current.tickPlayerClocks(server);
        try {
            HIDE.tick(current, console);
        } catch (RuntimeException failure) {
            System.err.println("[Allium] Command hiding tick failed: " + failure);
        }
        try {
            codes.castled.allium.brigadier.NativeAutoRestart.shared().tick(current, console);
        } catch (RuntimeException failure) {
            System.err.println("[Allium] Autorestart tick failed: " + failure);
        }
        if (++vanishSyncTicks % 20 == 0) {
            try {
                current.syncVanishVisibility(server, null);
            } catch (RuntimeException | LinkageError failure) {
                System.err.println("[Allium] Vanish visibility sync failed: " + failure);
            }
        }
        try {
            COMMAND_SPY.tick(current, console);
        } catch (RuntimeException failure) {
            System.err.println("[Allium] Command spy tick failed: " + failure);
        }
    }

    /**
     * Explodes Allium's TNT one tick before its fuse runs out, as vanilla would but breaking no blocks:
     * the loader's tick hook runs after the worlds tick, so a fuse of 1 here would reach 0 next tick.
     */
    private static void tickHarmlessTnt() {
        if (HARMLESS_TNT.isEmpty()) return;
        Iterator<PrimedTnt> pending = HARMLESS_TNT.iterator();
        while (pending.hasNext()) {
            PrimedTnt tnt = pending.next();
            if (tnt.isRemoved()) {
                pending.remove();
                continue;
            }
            if (tnt.getFuse() > 1) continue;
            pending.remove();
            tnt.level().explode(tnt, tnt.getX(), tnt.getY(0.0625D), tnt.getZ(), 4.0F, false, Level.ExplosionInteraction.NONE);
            tnt.discard();
        }
    }

    /** Called by the loader as the server stops: Allium's TNT is removed so it never explodes unguarded after a restart. */
    public static void handleStopping() {
        codes.castled.allium.chatshare.NativeChatBridge.stop();
        if (voting != null) voting.stop();
        BROADCASTS.reset();
        for (PrimedTnt tnt : HARMLESS_TNT) {
            if (!tnt.isRemoved()) tnt.discard();
        }
        HARMLESS_TNT.clear();
    }

    /** The loader calls {@link #handleTick} every server tick from now on. */
    public static void markTicking() {
        TICKING.set(true);
    }

    public static boolean handleChat(ServerPlayer player, String rawMessage) {
        MinecraftNativePlatform current = active;
        if (current == null || player == null) return false;
        MinecraftServer server = levelOf(current, player).getServer();
        if (!server.isSameThread()) {
            // Chat callbacks can run on a network thread. Resolve inventory, moderation and
            // recipients together on the server thread, and only for the same connection.
            server.execute(() -> {
                if (active == current && server.getPlayerList().getPlayer(player.getUUID()) == player) {
                    current.chatAs(player, rawMessage);
                }
            });
            return true;
        }
        return NativeChatCommands.handleChat(current, player.createCommandSourceStack(), player,
                rawMessage, PLAYER_SESSIONS, MOD_STATE, DISCORD);
    }

    public static void handleJoin(ServerPlayer player) {
        MinecraftNativePlatform current = active;
        if (current == null || player == null) return;
        // Loaders without a configuration phase (Fabric 1.20.1) reach /lockdown and /maintenance only here.
        String refused = loginRefusal(levelOf(current, player).getServer(), player.getUUID(), player.getScoreboardName());
        if (refused != null) {
            System.out.println("[Allium] Refused " + player.getScoreboardName() + ": " + refused.replaceAll("\u00a7.", ""));
            current.kick(player, refused);
            return;
        }
        NativeChatCommands.handleJoin(current, player.createCommandSourceStack(), player,
                PLAYER_SESSIONS, MOD_STATE, DISCORD);
        if (updates != null) updates.join(current, player.createCommandSourceStack(), player);
        if (voting != null) voting.join(player);
        GLOW.join(player);
        try {
            current.syncVanishVisibility(levelOf(current, player).getServer(), null);
        } catch (RuntimeException | LinkageError failure) {
            System.err.println("[Allium] Vanish visibility sync failed: " + failure);
        }
        codes.castled.allium.brigadier.NativeActionBarCommands.joined(current, player);
    }

    public static void handleQuit(ServerPlayer player) {
        MinecraftNativePlatform current = active;
        if (current == null || player == null) return;
        NativeChatCommands.handleQuit(current, player.createCommandSourceStack(), player,
                PLAYER_SESSIONS, MOD_STATE, DISCORD);
        NativeRtpCommands.quit(current, player.createCommandSourceStack(), RTP, TELEPORTS, MOD_STATE, player);
        if (voting != null) voting.quit(player);
        HIDE.forget(player.getUUID());
        if (current.powerTools != null) current.powerTools.quit(player.getUUID());
        codes.castled.allium.brigadier.NativeItemCommands.forget(player.getUUID());
        codes.castled.allium.brigadier.NativePreferenceCommands.forget(player.getUUID());
        COMMAND_SPY.forget(player.getUUID());
        PLAYER_TIME.remove(player.getUUID());
        GLOW.quit(player, levelOf(current, player).getServer());
        PLAYER_WEATHER.remove(player.getUUID());
        UUID gone = player.getUUID();
        VANISH_HIDDEN_PAIRS.removeIf(key -> key.startsWith(gone + "/") || key.endsWith("/" + gone));
        VANISH_VERDICTS.keySet().removeIf(key -> key.startsWith(gone + "/") || key.endsWith("/" + gone));
    }

    // -- Vanish visibility: entity tracking (mixin) plus tab-list packets, reconciled here. --

    /**
     * Whether {@code target} is hidden from {@code viewer} by vanish: the target is vanished and
     * the viewer may not see through it ({@code allium.vanish.see} and the layered levels, as in
     * {@code /list}). The tracked-entity mixin asks this on every tracking update, so a hidden
     * player is never spawned for that viewer; verdicts are cached for two seconds because the
     * permission checks behind them are too costly for that hot path.
     */
    public static boolean vanishHiddenFrom(ServerPlayer viewer, ServerPlayer target) {
        MinecraftNativePlatform current = active;
        if (current == null || viewer == null || target == null) return false;
        UUID viewerId = viewer.getUUID();
        UUID targetId = target.getUUID();
        if (viewerId.equals(targetId) || !MOD_STATE.isVanished(targetId)) return false;
        String key = viewerId + "/" + targetId;
        long now = System.currentTimeMillis();
        long[] cached = VANISH_VERDICTS.get(key);
        if (cached != null && cached[1] > now) return cached[0] != 0L;
        boolean hidden;
        try {
            hidden = !NativeVanishLevels.canSeeVanished(current, MOD_STATE, viewer.createCommandSourceStack(), target);
        } catch (RuntimeException | LinkageError failure) {
            hidden = true;
        }
        VANISH_VERDICTS.put(key, new long[]{hidden ? 1L : 0L, now + 2000L});
        return hidden;
    }

    @Override
    public void onVanishChanged(ServerPlayer player) {
        if (player == null) return;
        try {
            VANISH_VERDICTS.keySet().removeIf(key -> key.endsWith("/" + player.getUUID()));
            syncVanishVisibility(levelOf.apply(player).getServer(), player);
            if (MOD_STATE.isVanished(player.getUUID())) clearVanishMobTargets(player);
        } catch (RuntimeException | LinkageError failure) {
            System.err.println("[Allium] Vanish visibility sync failed: " + failure);
        }
    }

    /**
     * Reconciles every viewer/target pair with who may see vanished players: newly hidden pairs
     * get the tab entry and entity removed (and their tracking dropped), newly visible pairs get
     * them back, and still-hidden pairs have the removal re-sent so a join or respawn that
     * re-announced the player cannot undo it. With {@code onlyTarget}, only that player's pairs
     * are reconciled. Server thread only.
     */
    private void syncVanishVisibility(MinecraftServer server, ServerPlayer onlyTarget) {
        if (server == null || server.getPlayerList() == null) return;
        List<ServerPlayer> online = new ArrayList<ServerPlayer>(server.getPlayerList().getPlayers());
        Set<String> desired = new HashSet<String>();
        for (ServerPlayer target : online) {
            if (onlyTarget != null && !onlyTarget.getUUID().equals(target.getUUID())) continue;
            if (!MOD_STATE.isVanished(target.getUUID())) continue;
            for (ServerPlayer viewer : online) {
                if (viewer.getUUID().equals(target.getUUID())) continue;
                if (!vanishHiddenFrom(viewer, target)) continue;
                String key = vanishPairKey(viewer.getUUID(), target.getUUID());
                desired.add(key);
                if (VANISH_HIDDEN_PAIRS.add(key)) hideVanishedFrom(viewer, target);
                else sendVanishedRemoval(viewer, target);
            }
        }
        for (String key : new ArrayList<String>(VANISH_HIDDEN_PAIRS)) {
            if (desired.contains(key)) continue;
            int slash = key.indexOf('/');
            if (slash < 0) continue;
            if (onlyTarget != null && !key.substring(slash + 1).equals(onlyTarget.getUUID().toString())) continue;
            VANISH_HIDDEN_PAIRS.remove(key);
            ServerPlayer viewer = null;
            ServerPlayer target = null;
            for (ServerPlayer player : online) {
                if (player.getUUID().toString().equals(key.substring(0, slash))) viewer = player;
                if (player.getUUID().toString().equals(key.substring(slash + 1))) target = player;
            }
            if (viewer != null && target != null) showVanishedTo(viewer, target);
        }
    }

    private static String vanishPairKey(UUID viewerId, UUID targetId) {
        return viewerId + "/" + targetId;
    }

    private void hideVanishedFrom(ServerPlayer viewer, ServerPlayer target) {
        refreshVanishTracking(viewer, target);
        sendVanishedRemoval(viewer, target);
    }

    private void showVanishedTo(ServerPlayer viewer, ServerPlayer target) {
        try {
            viewer.connection.send(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(
                    Collections.singletonList(target)));
        } catch (RuntimeException | LinkageError ignored) {
        }
        refreshVanishTracking(viewer, target);
    }

    private static void sendVanishedRemoval(ServerPlayer viewer, ServerPlayer target) {
        try {
            viewer.connection.send(new ClientboundPlayerInfoRemovePacket(
                    Collections.singletonList(target.getUUID())));
            viewer.connection.send(new ClientboundRemoveEntitiesPacket(new int[]{target.getId()}));
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    /** Re-runs vanilla's tracking decision for this pair through the mixin, when it is applied. */
    private void refreshVanishTracking(ServerPlayer viewer, ServerPlayer target) {
        try {
            ServerLevel level = levelOf.apply(target);
            if (level == null) return;
            Object chunkMap = ((ServerChunkCache) level.getChunkSource()).chunkMap;
            if (!(chunkMap instanceof ChunkMapVanishAccess)) return;
            Object tracked = ((ChunkMapVanishAccess) chunkMap).allium$entityMap().get(target.getId());
            if (tracked instanceof TrackedEntityVanishAccess) {
                ((TrackedEntityVanishAccess) tracked).allium$updatePlayer(viewer);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // No mixin on this loader: the remove/add packets are all there is.
        }
    }

    /** Nearby mobs stop targeting a player who just vanished, as on Paper. */
    private void clearVanishMobTargets(ServerPlayer player) {
        try {
            ServerLevel level = levelOf.apply(player);
            if (level == null) return;
            for (net.minecraft.world.entity.Entity entity : level.getAllEntities()) {
                if (!(entity instanceof net.minecraft.world.entity.Mob)) continue;
                net.minecraft.world.entity.Mob mob = (net.minecraft.world.entity.Mob) entity;
                if (mob.getTarget() == player && entity.distanceToSqr(player) < 4096.0D) mob.setTarget(null);
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    public static String reloadAndMessage() {
        MinecraftNativePlatform current = active;
        if (current == null) {
            return "Configuration reloaded.";
        }
        current.config.reload();
        String message = current.config.format("core.reload-success", "{prefix} &aConfiguration reloaded.");
        String rtpProblem = RTP.reload(current.dataDirectory, current.config.raw());
        return rtpProblem == null ? message : message + "\n\u00a7c" + rtpProblem;
    }

    /**
     * Called by the loader before a living entity is hurt: false refuses a hit by one player on another
     * when either has turned PvP off ({@code /pvp}); projectiles count as their shooter's.
     */
    public static boolean allowDamage(net.minecraft.world.entity.LivingEntity victim, net.minecraft.world.damagesource.DamageSource damage) {
        MinecraftNativePlatform current = active;
        if (current == null || !(victim instanceof ServerPlayer) || damage == null) return true;
        net.minecraft.world.entity.Entity attacker = damage.getEntity();
        if (!(attacker instanceof ServerPlayer) || attacker == victim) return true;
        ServerPlayer target = (ServerPlayer) victim;
        return !codes.castled.allium.brigadier.NativePreferenceCommands.refusesPvp(current,
                target.createCommandSourceStack(), (ServerPlayer) attacker, target);
    }

    /** True once the loader has registered the full set of supported powertool interactions. */
    public static boolean powerToolHooksReady() {
        return powerToolHooks;
    }

    public static void markPowerToolHooks() {
        powerToolHooks = true;
    }

    /*
     * One physical right-click may send use-at-entity, generic entity use, then use-item,
     * or use-block then use-item. Keep the first result per player and hand so the fallback
     * packets neither run another action nor undo a cancelled use. Server thread only.
     */
    private static final Map<Player, TargetUse[]> TARGET_USES = new java.util.WeakHashMap<>();

    private record TargetUse(int tick, int entityId, boolean cancelled) {}

    public static boolean handleUseItem(Player user, InteractionHand hand) {
        if (!(user instanceof ServerPlayer player) || hand == null) return false;
        TargetUse[] hands = TARGET_USES.get(user);
        TargetUse previous = hands == null ? null : hands[hand.ordinal()];
        boolean fallback = previous != null && previous.tick() == user.tickCount;
        if (fallback && previous.cancelled()) return true;
        if (redeemItem(player, hand)) return true;
        return !fallback && canUsePowerTool(player, hand) && handlePowerTool(player, hand, "right", null);
    }

    /** A redeemed or refused XP bottle or money note always consumes its use event. */
    private static boolean redeemItem(ServerPlayer player, InteractionHand hand) {
        MinecraftNativePlatform current = active;
        ItemText text = itemText;
        if (current == null || text == null) return false;
        final ItemStack stack = player.getItemInHand(hand);
        boolean bottle = stack.getItem() == net.minecraft.world.item.Items.EXPERIENCE_BOTTLE;
        if (stack.isEmpty() || !bottle && stack.getItem() != net.minecraft.world.item.Items.PAPER) return false;
        String raw;
        try {
            raw = text.rawData(stack, player);
        } catch (RuntimeException unreadable) {
            return false;
        }
        Runnable consumeOne = new Runnable() {
            @Override
            public void run() {
                stack.shrink(1);
            }
        };
        return bottle ? codes.castled.allium.brigadier.NativeXpBottles.redeem(current, player.createCommandSourceStack(), player, raw, consumeOne)
                : codes.castled.allium.brigadier.NativeCheques.redeem(current, player.createCommandSourceStack(), player, raw, consumeOne);
    }

    /** The loader delivers right-clicks on entities, so {@code /tppet} and {@code /tpent} can select. */
    public static void markCompanionHook() {
        COMPANION_HOOKED.set(true);
    }

    private static boolean canUsePowerTool(Player user, InteractionHand hand) {
        return powerToolHooks && user instanceof ServerPlayer && hand != null && user.isAlive()
                && !user.isSpectator() && !user.getItemInHand(hand).isEmpty();
    }

    /** A null target here means the first attack on a block, never a mining progress packet. */
    public static boolean handleAttack(Player user, InteractionHand hand, Entity target) {
        return canUsePowerTool(user, hand)
                && handlePowerTool(user, hand, target == null ? "left" : "on-hit", target);
    }

    /** A block use has no entity target. Companion selection still observes main-hand entity clicks. */
    public static boolean handleTargetUse(Player user, InteractionHand hand, Entity target) {
        if (!(user instanceof ServerPlayer player) || hand == null) return false;
        TargetUse[] hands = TARGET_USES.computeIfAbsent(user, key -> new TargetUse[2]);
        TargetUse previous = hands[hand.ordinal()];
        if (target != null && previous != null && previous.tick() == user.tickCount
                && previous.entityId() == target.getId()) return previous.cancelled();
        if (target != null && hand == InteractionHand.MAIN_HAND) selectCompanion(player, target);
        boolean cancel = canUsePowerTool(user, hand)
                && handlePowerTool(user, hand, target == null ? "right" : "on-interact-entity", target);
        hands[hand.ordinal()] = new TargetUse(user.tickCount, target == null ? -1 : target.getId(), cancel);
        return cancel;
    }

    private static void selectCompanion(ServerPlayer player, Entity clicked) {
        MinecraftNativePlatform current = active;
        if (current == null) return;
        java.util.UUID tamedOwner = null;
        if (clicked instanceof net.minecraft.world.entity.TamableAnimal) {
            net.minecraft.world.entity.TamableAnimal pet = (net.minecraft.world.entity.TamableAnimal) clicked;
            if (pet.isTame()) tamedOwner = tamedOwnerOf(pet);
        }
        String type = String.valueOf(net.minecraft.world.entity.EntityType.getKey(clicked.getType()));
        codes.castled.allium.brigadier.NativeCompanionCommands.click(current, player.createCommandSourceStack(), player,
                new codes.castled.allium.brigadier.NativeCompanionCommands.Click(clicked.getUUID(), type,
                        clicked instanceof net.minecraft.world.entity.player.Player, tamedOwner));
    }

    /** The tamer's id: {@code getOwnerUUID()} before 26.x, an {@code EntityReference} from 26.x. */
    private static java.util.UUID tamedOwnerOf(net.minecraft.world.entity.Entity pet) {
        try {
            Object value = pet.getClass().getMethod("getOwnerUUID").invoke(pet);
            if (value instanceof java.util.UUID) return (java.util.UUID) value;
        } catch (ReflectiveOperationException | RuntimeException renamed) {
            // 26.x below.
        }
        try {
            Object reference = pet.getClass().getMethod("getOwnerReference").invoke(pet);
            if (reference != null) {
                Object value = reference.getClass().getMethod("getUUID").invoke(reference);
                if (value instanceof java.util.UUID) return (java.util.UUID) value;
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            // No readable owner on this version: pet selection simply never matches.
        }
        return null;
    }

    @FunctionalInterface
    private interface FabricInteraction {
        boolean cancel(Player user, InteractionHand hand, Entity target);
    }

    /** Fabric interaction events are optional, independently of the command API. */
    public static void tryHookFabricInteractionEvents() {
        if (!FABRIC_INTERACTIONS_HOOKED.compareAndSet(false, true)) return;
        boolean item = fabricInteraction("UseItemCallback", (p, hand, target) -> handleUseItem(p, hand));
        boolean entity = fabricInteraction("UseEntityCallback", MinecraftNativePlatform::handleTargetUse);
        if (entity) markCompanionHook();
        boolean block = fabricInteraction("UseBlockCallback", MinecraftNativePlatform::handleTargetUse);
        boolean hit = fabricInteraction("AttackEntityCallback", MinecraftNativePlatform::handleAttack);
        boolean mine = fabricInteraction("AttackBlockCallback", MinecraftNativePlatform::handleAttack);
        if (item && entity && block && hit && mine) markPowerToolHooks();
    }

    private static boolean fabricInteraction(String name, FabricInteraction interaction) {
        try {
            Class<?> callback = Class.forName("net.fabricmc.fabric.api.event.player." + name);
            Object event = callback.getField("EVENT").get(null);
            for (Method method : callback.getMethods()) {
                if (!java.lang.reflect.Modifier.isAbstract(method.getModifiers())) continue;
                // Validate the callback shape and both return values once at registration.
                Class<?>[] args = method.getParameterTypes();
                if (args.length < 3 || args[0] != Player.class || args[2] != InteractionHand.class
                        || name.endsWith("EntityCallback") && (args.length < 4 || args[3] != Entity.class)) {
                    throw new IllegalStateException("Unexpected " + method);
                }
                useItemResult(method.getReturnType(), true, ItemStack.EMPTY);
                useItemResult(method.getReturnType(), false, ItemStack.EMPTY);
            }
            Object proxy = Proxy.newProxyInstance(callback.getClassLoader(), new Class<?>[]{callback},
                    (listener, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) return objectMethod(listener, method, args);
                        Player user = (Player) args[0];
                        InteractionHand hand = (InteractionHand) args[2];
                        Entity target = args.length > 3 && args[3] instanceof Entity entity ? entity : null;
                        boolean cancel = interaction.cancel(user, hand, target);
                        return useItemResult(method.getReturnType(), cancel, user.getItemInHand(hand));
                    });
            fabricEventRegister().invoke(event, proxy);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            System.err.println("[Allium] Could not register Fabric API's " + name + ": " + unavailable);
            return false;
        }
    }

    /**
     * FAIL or PASS as the callback's return type wants it: the result itself from 1.21.2, else the
     * holder of 1.20.1, found by its types because Fabric renames its members.
     */
    static Object useItemResult(Class<?> type, boolean cancel, ItemStack stack) throws IllegalStateException {
        net.minecraft.world.InteractionResult wanted = cancel ? net.minecraft.world.InteractionResult.FAIL
                : net.minecraft.world.InteractionResult.PASS;
        if (type.isInstance(wanted)) return wanted;
        Method result = null;
        for (Method method : type.getMethods()) {
            if (!java.lang.reflect.Modifier.isStatic(method.getModifiers()) && method.getParameterTypes().length == 0
                    && method.getReturnType() == net.minecraft.world.InteractionResult.class) result = method;
        }
        if (result != null) {
            for (Method factory : type.getMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(factory.getModifiers()) || factory.getReturnType() != type
                        || factory.getParameterTypes().length != 1 || factory.getParameterTypes()[0] != Object.class) continue;
                try {
                    Object holder = factory.invoke(null, stack);
                    if (result.invoke(holder) == wanted) return holder;
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
            }
        }
        throw new IllegalStateException("No " + wanted + " result for " + type.getName());
    }

    /** Reflectively registers Fabric API's {@code ServerLivingEntityEvents.ALLOW_DAMAGE} for {@code /pvp}. */
    public static void tryHookFabricDamageEvents() {
        if (!FABRIC_DAMAGE_HOOKED.compareAndSet(false, true)) return;
        try {
            Class<?> eventsClass = Class.forName("net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents");
            Class<?> allowIface = Class.forName("net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents$AllowDamage");
            Object allowEvent = eventsClass.getField("ALLOW_DAMAGE").get(null);
            Object allowProxy = Proxy.newProxyInstance(allowIface.getClassLoader(), new Class<?>[]{allowIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
                            if (args != null && args.length >= 2 && args[0] instanceof net.minecraft.world.entity.LivingEntity
                                    && args[1] instanceof net.minecraft.world.damagesource.DamageSource) {
                                return allowDamage((net.minecraft.world.entity.LivingEntity) args[0],
                                        (net.minecraft.world.damagesource.DamageSource) args[1]);
                            }
                            return Boolean.TRUE;
                        }
                    });
            fabricEventRegister().invoke(allowEvent, allowProxy);
        } catch (Throwable unavailable) {
            System.err.println("[Allium] Fabric API's entity events are missing, so /pvp off cannot refuse hits: " + unavailable);
        }
    }

    private static java.lang.reflect.Field outputField() {
        try {
            for (java.lang.reflect.Field field : CommandSourceStack.class.getDeclaredFields()) {
                if (field.getType() == net.minecraft.commands.CommandSource.class) {
                    field.setAccessible(true);
                    return field;
                }
            }
        } catch (RuntimeException blocked) {
            return null;
        }
        return null;
    }

    /** Reflectively registers Fabric {@code ServerTickEvents.END_SERVER_TICK} when available. */
    public static void tryHookFabricTickEvents() {
        if (!FABRIC_TICK_HOOKED.compareAndSet(false, true)) return;
        try {
            Class<?> eventsClass = Class.forName("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents");
            Class<?> endIface = Class.forName("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$EndTick");
            Object endEvent = eventsClass.getField("END_SERVER_TICK").get(null);
            Method registerMethod = fabricEventRegister();
            Object endProxy = Proxy.newProxyInstance(endIface.getClassLoader(), new Class<?>[]{endIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
                            if (args != null && args.length == 1 && args[0] instanceof MinecraftServer) {
                                handleTick((MinecraftServer) args[0]);
                                return null;
                            }
                            return objectMethod(proxy, method, args);
                        }
                    });
            registerMethod.invoke(endEvent, endProxy);
            markTicking();
            hookFabricStopping(registerMethod);
        } catch (Throwable unavailable) {
            System.err.println("[Allium] Fabric API's lifecycle events are missing, so /rtp and RTP portals are off: "
                    + unavailable);
        }
    }

    /** Fabric's {@code ServerLifecycleEvents.SERVER_STOPPING}, so Allium's TNT is gone before the worlds save. */
    private static void hookFabricStopping(Method registerMethod) {
        try {
            Class<?> eventsClass = Class.forName("net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents");
            Class<?> stoppingIface = Class.forName("net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents$ServerStopping");
            Object stoppingEvent = eventsClass.getField("SERVER_STOPPING").get(null);
            Object stoppingProxy = Proxy.newProxyInstance(stoppingIface.getClassLoader(), new Class<?>[]{stoppingIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
                            handleStopping();
                            return null;
                        }
                    });
            registerMethod.invoke(stoppingEvent, stoppingProxy);
        } catch (Throwable unavailable) {
            System.err.println("[Allium] Could not watch for the server stopping: " + unavailable);
        }
    }

    /**
     * {@code Event#register} through the public API class: the event objects themselves are instances
     * of Fabric's package-private implementation, whose methods reflection may not call.
     */
    private static Method fabricEventRegister() throws ReflectiveOperationException {
        return Class.forName("net.fabricmc.fabric.api.event.Event").getMethod("register", Object.class);
    }

    private static Object objectMethod(Object proxy, Method method, Object[] args) {
        switch (method.getName()) {
            case "hashCode": return System.identityHashCode(proxy);
            case "equals": return args != null && args.length == 1 && proxy == args[0];
            case "toString": return "Allium listener";
            default: return null;
        }
    }

    /**
     * The disconnect text (legacy colours) for a joining player whom /lockdown or /maintenance keeps
     * out, or null when they may join. Operators bypass both unless LuckPerms denies the bypass.
     */
    public static String loginRefusal(MinecraftServer server, UUID id, String name) {
        MinecraftNativePlatform current = active;
        if (current == null || id == null || name == null) return null;
        boolean operator = false;
        try {
            if (server != null) {
                for (String op : server.getPlayerList().getOpNames()) {
                    if (op.equalsIgnoreCase(name)) operator = true;
                }
            }
        } catch (RuntimeException unreadable) {
            // Treat the player as a non-operator; the bypass permission and allowed list still apply.
        }
        return NativeAccessCommands.refusal(current.dataDirectory, current.config, id, name, operator);
    }

    /**
     * Refuses a connection in the configuration phase, before the player joins the world, when
     * /lockdown or /maintenance keeps them out. {@code listener} is the connection's
     * configuration listener. The profile and disconnect methods are found by type, so this also
     * works where Fabric runs intermediary names. True when the player was disconnected.
     */
    public static boolean gateConfiguration(Object listener, MinecraftServer server) {
        if (listener == null || active == null) return false;
        try {
            Object profile = null;
            Method disconnect = null;
            for (Method method : listener.getClass().getMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (profile == null && parameters.length == 0
                        && com.mojang.authlib.GameProfile.class.isAssignableFrom(method.getReturnType())) {
                    profile = method.invoke(listener);
                } else if (parameters.length == 1 && parameters[0] == Component.class && method.getReturnType() == void.class
                        && (disconnect == null || method.getName().equals("disconnect"))) {
                    disconnect = method;
                }
            }
            if (profile == null || disconnect == null) return false;
            Object id = profileValue(profile, "id", "getId");
            Object name = profileValue(profile, "name", "getName");
            if (!(id instanceof UUID) || !(name instanceof String)) return false;
            String refused = loginRefusal(server, (UUID) id, (String) name);
            if (refused == null) return false;
            System.out.println("[Allium] Refused " + name + ": " + refused.replaceAll("\u00a7.", ""));
            disconnect.invoke(listener, MinecraftLanguageText.component(refused));
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private static Object profileValue(Object profile, String recordName, String getterName) throws ReflectiveOperationException {
        try {
            return profile.getClass().getMethod(recordName).invoke(profile);
        } catch (NoSuchMethodException older) {
            return profile.getClass().getMethod(getterName).invoke(profile);
        }
    }

    /** Reflectively registers Fabric's {@code ServerConfigurationConnectionEvents.CONFIGURE} (1.20.2 and newer) for {@link #gateConfiguration}. */
    public static void tryHookFabricConfigurationEvents() {
        if (!FABRIC_CONFIGURATION_HOOKED.compareAndSet(false, true)) return;
        try {
            Class<?> eventsClass = Class.forName("net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents");
            Class<?> configureIface = Class.forName("net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents$Configure");
            Object configureEvent = eventsClass.getField("CONFIGURE").get(null);
            Object proxy = Proxy.newProxyInstance(configureIface.getClassLoader(), new Class<?>[]{configureIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
                            if (args != null && args.length >= 2 && args[1] instanceof MinecraftServer) {
                                gateConfiguration(args[0], (MinecraftServer) args[1]);
                            }
                            return null;
                        }
                    });
            fabricEventRegister().invoke(configureEvent, proxy);
        } catch (Throwable unavailable) {
            // Fabric 1.20.1 has no configuration phase; handleJoin refuses those players instead.
        }
    }

    /** Reflectively registers Fabric {@code ServerPlayConnectionEvents} join/quit hooks when available. */
    public static void tryHookFabricConnectionEvents() {
        if (!FABRIC_LIFECYCLE_HOOKED.compareAndSet(false, true)) return;
        try {
            Class<?> eventsClass = Class.forName("net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents");
            Class<?> joinIface = Class.forName("net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents$Join");
            Class<?> discIface = Class.forName("net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents$Disconnect");
            Object joinEvent = eventsClass.getField("JOIN").get(null);
            Object discEvent = eventsClass.getField("DISCONNECT").get(null);
            Method registerMethod = fabricEventRegister();

            Object joinProxy = Proxy.newProxyInstance(joinIface.getClassLoader(), new Class<?>[]{joinIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
                            if (args != null && args.length >= 1 && args[0] instanceof ServerGamePacketListenerImpl) {
                                handleJoin(((ServerGamePacketListenerImpl) args[0]).getPlayer());
                            }
                            return null;
                        }
                    });
            Object discProxy = Proxy.newProxyInstance(discIface.getClassLoader(), new Class<?>[]{discIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
                            if (args != null && args.length >= 1 && args[0] instanceof ServerGamePacketListenerImpl) {
                                handleQuit(((ServerGamePacketListenerImpl) args[0]).getPlayer());
                            }
                            return null;
                        }
                    });
            registerMethod.invoke(joinEvent, joinProxy);
            registerMethod.invoke(discEvent, discProxy);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public Path dataDirectory(CommandSourceStack source) {
        return dataDirectory;
    }

    @Override
    public NativeConfig config(CommandSourceStack source) {
        java.util.function.Function<ServerPlayer, String> language = clientLanguage;
        ServerPlayer player = language == null || source == null || !config.perPlayerLocale() ? null : source.getPlayer();
        return player == null ? config : config.forClient(language.apply(player));
    }

    @Override
    public void reloadConfig(CommandSourceStack source) {
        config.reload();
        VANISH_VERDICTS.clear();
    }

    @Override
    public Predicate<CommandSourceStack> gamemasterRequirement() {
        // A method reference to isGamemaster loses the PermissionProviderCheck needed by 26.4.
        return gamemaster;
    }

    @Override
    public boolean isGamemaster(CommandSourceStack source) {
        return gamemaster.test(source);
    }

    @Override
    public boolean isGamemasterPlayer(ServerPlayer player) {
        return gamemaster.test(player.createCommandSourceStack());
    }

    @Override
    public ServerPlayer playerOrNull(CommandSourceStack source) {
        return source.getPlayer();
    }

    @Override
    public UUID id(ServerPlayer player) {
        return player.getUUID();
    }

    @Override
    public String name(ServerPlayer player) {
        return player.getScoreboardName();
    }

    @Override
    public Collection<ServerPlayer> onlinePlayers(CommandSourceStack source) {
        return source.getServer().getPlayerList().getPlayers();
    }

    @Override
    public Homes.Position positionOf(ServerPlayer player) {
        return new Homes.Position(
                worldId.apply(levelOf.apply(player)),
                player.getX(), player.getY(), player.getZ(),
                player.getYRot(), player.getXRot()
        );
    }

    @Override
    public Homes.Position requestLanding(ServerPlayer mover, ServerPlayer anchor) {
        ServerLevel level = levelOf.apply(anchor);
        Homes.Position target = positionOf(anchor);
        MinecraftRtpWorld world = new MinecraftRtpWorld(level, target.world);
        return NativeRequestLanding.find(target, mover.getBbWidth(), mover.getBbHeight(), world.minY(), world.maxY(),
                world.borderCenterX(), world.borderCenterZ(), world.borderSize(), world::requestSurface);
    }

    @Override
    public void resetRequestFall(ServerPlayer mover) {
        mover.resetFallDistance();
        mover.setDeltaMovement(0, 0, 0);
        mover.connection.send(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(mover));
    }

    @Override
    public Homes.Position defaultSpawn(CommandSourceStack source) {
        ServerLevel overworld = source.getServer().overworld();
        if (overworld == null) return null;
        BlockPos pos = spawnPos.apply(overworld);
        if (pos == null) return null;
        return new Homes.Position(worldId.apply(overworld), pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0.0F, 0.0F);
    }

    @Override
    public boolean teleport(CommandSourceStack source, ServerPlayer player, Homes.Position destination) {
        MinecraftServer server = source.getServer();
        for (ServerLevel level : server.getAllLevels()) {
            if (worldId.apply(level).equals(destination.world)) {
                return teleport.move(player, level, destination);
            }
        }
        return false;
    }

    @Override
    public void reply(CommandSourceStack source, String message) {
        source.sendSuccess(() -> MinecraftLanguageText.component(message), false);
    }

    @Override
    public String expandPlaceholders(CommandSourceStack source, String template) {
        return MinecraftPlaceholders.expand(source, template);
    }

    @Override
    public String placeholderProvider() {
        return MinecraftPlaceholders.available() ? "Text Placeholder API" : null;
    }

    @Override
    public Collection<String> placeholderIds() {
        return MinecraftPlaceholders.ids();
    }

    @Override
    public int runWithCommandFeedback(Command<CommandSourceStack> command, CommandContext<CommandSourceStack> context)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        CommandSource output = new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                Component localized = commandFeedback(source, message);
                source.sendSuccess(() -> localized, true);
            }

            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        };
        return command.run(context.copyFor(source.withSource(output)));
    }

    private Component commandFeedback(CommandSourceStack source, Component message) {
        if (!(message.getContents() instanceof TranslatableContents)) return message;
        TranslatableContents content = (TranslatableContents) message.getContents();
        String key = content.getKey();
        Object[] input = content.getArgs();
        String[] args = new String[input.length];
        for (int index = 0; index < input.length; index++) {
            args[index] = input[index] instanceof Component ? ((Component) input[index]).getString() : String.valueOf(input[index]);
        }
        ServerLevel level = key.startsWith("commands.weather.") ? source.getServer().overworld() : source.getLevel();
        String actor = source.getEntity() == null ? null : source.getDisplayName().getString();
        String localized = NativeCommandFeedback.format(config, key, args, actor, NativeRtp.label(worldId.apply(level)),
                template -> expandPlaceholders(source, template));
        return localized == null ? message : MinecraftLanguageText.component(localized);
    }


    @Override
    public CommandSourceStack consoleSource(CommandSourceStack source) {
        return source.getServer().createCommandSourceStack();
    }

    @Override
    public void send(ServerPlayer player, String message) {
        player.sendSystemMessage(MinecraftLanguageText.component(message));
    }

    @Override
    public boolean supportsTimedActionBar() {
        return true;
    }

    @Override
    public void sendActionBar(ServerPlayer player, String message) {
        player.connection.send(new ClientboundSetActionBarTextPacket(MinecraftLanguageText.component(message)));
    }

    @Override
    public void send(ServerPlayer player, NativeText line) {
        ClickStyler styler = clickStyler;
        MutableComponent out = Component.literal("");
        for (NativeText.Part part : line.parts()) {
            MutableComponent piece = MinecraftLanguageText.component(part.text);
            if (styler != null && part.interactive()) {
                piece = styler.style(piece, part.command, part.run, part.hover == null ? null : MinecraftLanguageText.component(part.hover));
            }
            out.append(piece);
        }
        player.sendSystemMessage(out);
    }

    @Override
    public String versionLine(CommandSourceStack source) {
        return about;
    }

    @Override
    public String reloadAll(CommandSourceStack source) {
        return reloadAndMessage();
    }

    @Override
    public CommandDispatcher<CommandSourceStack> commandDispatcher(CommandSourceStack source) {
        return gameCompat.dispatcher(source.getServer());
    }

    @Override
    public int runCommand(CommandSourceStack source, String command)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        return gameCompat.execute(source.getServer(), source, command);
    }

    @Override
    public boolean parses(CommandSourceStack source, String command) {
        return gameCompat.parses(source.getServer(), source, command);
    }

    @Override
    public void refreshCommands(ServerPlayer player) {
        levelOf.apply(player).getServer().getCommands().sendCommands(player);
    }

    @Override
    public ServerPlayer commandIssuer(CommandSourceStack source) {
        if (OUTPUT != null) {
            try {
                return ownerOf(OUTPUT.get(source));
            } catch (IllegalAccessException | RuntimeException unreadable) {
                // Fall back to the entity running the command.
            }
        }
        return source.getPlayer();
    }

    /** For each output class, its field holding the player it speaks for, or {@link Boolean#FALSE} when it has none. */
    private static final Map<Class<?>, Object> OUTPUT_OWNERS = new java.util.concurrent.ConcurrentHashMap<Class<?>, Object>();

    /**
     * The player a command's output goes to: the player itself up to 1.20.x, and from 1.21 the player's
     * own command source object, which holds the player it belongs to.
     */
    private static ServerPlayer ownerOf(Object output) throws IllegalAccessException {
        if (output == null) return null;
        if (output instanceof ServerPlayer) return (ServerPlayer) output;
        Object known = OUTPUT_OWNERS.get(output.getClass());
        if (known == null) {
            known = Boolean.FALSE;
            for (java.lang.reflect.Field field : output.getClass().getDeclaredFields()) {
                if (ServerPlayer.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    known = field;
                    break;
                }
            }
            OUTPUT_OWNERS.put(output.getClass(), known);
        }
        if (!(known instanceof java.lang.reflect.Field)) return null;
        java.lang.reflect.Field owner = (java.lang.reflect.Field) known;
        Object player = owner.get(output);
        return player instanceof ServerPlayer ? (ServerPlayer) player : null;
    }

    @Override
    public CommandSourceStack sourceOf(ServerPlayer player) {
        return player.createCommandSourceStack();
    }

    @Override
    public void broadcast(CommandSourceStack source, String message) {
        source.getServer().getPlayerList().broadcastSystemMessage(MinecraftLanguageText.component(message), false);
    }

    @Override
    public void kick(ServerPlayer player, String reason) {
        player.connection.disconnect(MinecraftLanguageText.component(reason));
    }

    @Override
    public void heal(ServerPlayer player) {
        player.setHealth(player.getMaxHealth());
        player.getFoodData().setFoodLevel(20);
        player.getFoodData().setSaturation(20.0F);
        player.clearFire();
    }

    @Override
    public void feed(ServerPlayer player) {
        player.getFoodData().setFoodLevel(20);
        player.getFoodData().setSaturation(20.0F);
    }

    @Override
    public boolean toggleFly(ServerPlayer player) {
        boolean next = !player.getAbilities().mayfly;
        player.getAbilities().mayfly = next;
        if (!next) {
            player.getAbilities().flying = false;
        }
        player.onUpdateAbilities();
        return next;
    }

    @Override
    public long lastActionStamp(ServerPlayer player) {
        return player.getLastActionTime();
    }

    @Override
    public String gameMode(ServerPlayer player) {
        return player.gameMode.getGameModeForPlayer().getName();
    }

    @Override
    public boolean setGameMode(ServerPlayer player, String mode) {
        GameType target;
        switch (mode.toLowerCase(Locale.ROOT)) {
            case "survival": target = GameType.SURVIVAL; break;
            case "creative": target = GameType.CREATIVE; break;
            case "adventure": target = GameType.ADVENTURE; break;
            case "spectator": target = GameType.SPECTATOR; break;
            default: return false;
        }
        player.setGameMode(target);
        return true;
    }

    @Override
    public int seaLevel(ServerPlayer player) {
        return levelOf.apply(player).getSeaLevel();
    }

    @Override
    public int ping(ServerPlayer player) {
        return Math.max(0, latencyOf.applyAsInt(player));
    }

    @Override
    public boolean setTime(CommandSourceStack source, long ticks) {
        source.getServer().getCommands().performPrefixedCommand(source.withSuppressedOutput(), "time set " + ticks);
        return true;
    }

    @Override
    public boolean setWeather(CommandSourceStack source, String mode) {
        String clean;
        switch (mode.toLowerCase(Locale.ROOT)) {
            case "clear": clean = "clear"; break;
            case "rain": clean = "rain"; break;
            case "thunder": clean = "thunder"; break;
            default: return false;
        }
        source.getServer().getCommands().performPrefixedCommand(source.withSuppressedOutput(), "weather " + clean);
        return true;
    }

    @Override
    public void clearInventory(ServerPlayer player) {
        player.getInventory().clearContent();
    }

    @Override
    public Integer clearItems(ServerPlayer player, java.util.function.BiPredicate<Integer, String> matches, int max) {
        Inventory inventory = player.getInventory();
        int remaining = max;
        for (int slot = 0; slot < inventory.getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !matches.test(slot, itemIdOf.apply(stack.getItem()))) continue;
            int taken = Math.min(remaining, stack.getCount());
            remaining -= taken;
            inventory.setItem(slot, taken == stack.getCount() ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - taken));
        }
        return max - remaining;
    }

    @Override
    public int selectedSlot(ServerPlayer player) {
        // The selected-slot accessor differs across versions; the main-hand stack is
        // the very instance held in the selected hotbar slot.
        Inventory inventory = player.getInventory();
        ItemStack mainHand = player.getMainHandItem();
        for (int slot = 0; slot <= 8; slot++) {
            if (inventory.getItem(slot) == mainHand) {
                return slot;
            }
        }
        return 0;
    }

    @Override
    public String heldItemId(ServerPlayer player) {
        ItemStack stack = player.getMainHandItem();
        if (stack.isEmpty()) return null;
        return itemIdOf.apply(stack.getItem());
    }

    /** Snapshot for an authorized host request, called with the online player on the server thread. */
    public static ChatShare snapshot(ServerPlayer player, String type) {
        MinecraftNativePlatform current = active;
        if (current == null || player == null || type == null) return null;
        MinecraftServer server = levelOf(current, player).getServer();
        if (!server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player) return null;
        return NativeChatCommands.discordSnapshot(current, player.createCommandSourceStack(), type, MOD_STATE);
    }

    @Override
    public ChatShare chatShare(ServerPlayer player, String type) {
        if (player == null || type == null || !levelOf.apply(player).getServer().isSameThread()) return null;
        List<ChatShare.Item> items = new ArrayList<>();
        if ("item".equals(type)) {
            addShareItem(items, selectedSlot(player), player.getMainHandItem());
            if (items.isEmpty()) addShareItem(items, 40, player.getOffhandItem());
        } else if ("ender".equals(type)) {
            PlayerEnderChestContainer chest = player.getEnderChestInventory();
            for (int slot = 0; slot < chest.getContainerSize(); slot++) addShareItem(items, slot, chest.getItem(slot));
        } else if ("inv".equals(type) || "armor".equals(type) || "offhand".equals(type)) {
            if ("inv".equals(type)) {
                Inventory inventory = player.getInventory();
                for (int slot = 0; slot < 36; slot++) addShareItem(items, slot, inventory.getItem(slot));
            }
            if (!"offhand".equals(type)) {
                addShareItem(items, 36, player.getItemBySlot(EquipmentSlot.FEET));
                addShareItem(items, 37, player.getItemBySlot(EquipmentSlot.LEGS));
                addShareItem(items, 38, player.getItemBySlot(EquipmentSlot.CHEST));
                addShareItem(items, 39, player.getItemBySlot(EquipmentSlot.HEAD));
            }
            if (!"armor".equals(type)) addShareItem(items, 40, player.getOffhandItem());
        } else {
            return null;
        }
        return new ChatShare(name(player), type, items);
    }

    private void addShareItem(List<ChatShare.Item> items, int slot, ItemStack stack) {
        if (stack.isEmpty()) return;
        String label = NativePlayerInfo.stripColorCodes(stack.getHoverName().getString()).replaceAll("\\p{Cntrl}", " ").trim();
        if (label.codePointCount(0, label.length()) > 100) label = label.substring(0, label.offsetByCodePoints(0, 99)) + "…";
        items.add(new ChatShare.Item(slot, itemIdOf.apply(stack.getItem()), label, stack.getCount(),
                stack.getDamageValue(), stack.getMaxDamage(), stack.isEnchanted() || stack.getItem() == net.minecraft.world.item.Items.ENCHANTED_GOLDEN_APPLE
                        || stack.getItem() == net.minecraft.world.item.Items.ENCHANTED_BOOK));
    }

    @Override
    public boolean installPowerTools(PowerTools<CommandSourceStack, ServerPlayer> handler) {
        if (itemText == null || !powerToolHooksReady()) return false;
        powerTools = handler;
        return true;
    }

    private ToolStack toolStack(ItemStack stack) {
        return new ToolStack() {
            @Override public String itemId() { return itemIdOf.apply(stack.getItem()); }
            @Override public int count() { return stack.getCount(); }
            @Override public String binding() { return itemText.powerTool(stack); }
            @Override public void bind(String data) { itemText.powerTool(stack, data); }
            @Override public void consume() { stack.shrink(1); }
        };
    }

    @Override
    public ToolStack heldTool(ServerPlayer player) {
        ItemStack stack = player.getMainHandItem();
        return stack.isEmpty() ? null : toolStack(stack);
    }

    @Override
    public boolean giveTool(ServerPlayer player, String itemId, String binding) {
        Item item = registeredItems.get(itemId);
        if (item == null) return false;
        ItemStack stack = new ItemStack(item);
        itemText.powerTool(stack, binding);
        return player.getInventory().add(stack);
    }

    static boolean handlePowerTool(net.minecraft.world.entity.player.Player user, InteractionHand hand,
                                   String trigger, net.minecraft.world.entity.Entity target) {
        MinecraftNativePlatform current = active;
        if (current == null || current.powerTools == null || !(user instanceof ServerPlayer) || hand == null) return false;
        ServerPlayer player = (ServerPlayer) user;
        ItemStack stack = player.getItemInHand(hand);
        if (stack.isEmpty() || itemText.powerTool(stack) == null) return false;
        return current.powerTools.interact(player.createCommandSourceStack(), player, current.toolStack(stack), trigger,
                hand == InteractionHand.OFF_HAND, player.isShiftKeyDown(),
                target instanceof ServerPlayer ? target.getScoreboardName() : target == null ? null : target.getUUID().toString(),
                target == null ? null : target.getUUID());
    }

    @Override
    public Boolean heldSkullHasOwner(ServerPlayer player) {
        ItemText text = itemText;
        return text == null || !"minecraft:player_head".equals(heldItemId(player))
                ? null : text.hasSkullOwner(player.getMainHandItem());
    }

    @Override
    public boolean setHeldSkullOwner(ServerPlayer player, String owner) {
        ItemText text = itemText;
        if (text == null || !"minecraft:player_head".equals(heldItemId(player))) return false;
        text.setSkullOwner(player.getMainHandItem(), owner);
        player.containerMenu.broadcastChanges();
        return true;
    }

    @Override
    public int heldItemCount(ServerPlayer player) {
        ItemStack stack = player.getMainHandItem();
        return stack.isEmpty() ? 0 : stack.getCount();
    }

    @Override
    public int consumeHeldItem(ServerPlayer player) {
        ItemStack stack = player.getMainHandItem();
        if (stack.isEmpty()) return 0;
        int count = stack.getCount();
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        return count;
    }

    @Override
    public Map<String, Integer> consumeSellableItems(ServerPlayer player, Predicate<String> sellable) {
        Inventory inv = player.getInventory();
        int limit = Math.min(36, inv.getContainerSize());
        Map<String, Integer> sold = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < limit; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) continue;
            String id = itemIdOf.apply(stack.getItem());
            if (!sellable.test(id)) continue;
            int count = stack.getCount();
            inv.setItem(i, ItemStack.EMPTY);
            Integer prev = sold.get(id);
            sold.put(id, prev == null ? count : prev + count);
        }
        return sold;
    }

    @Override
    public void playSound(ServerPlayer player, String sound, float volume, float pitch) {
        String name = player.getScoreboardName();
        // A UUID would count as "may include entities", which /playsound refuses; names are player-only.
        if (sound == null || !sound.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || !name.matches("[A-Za-z0-9_.+-]{1,32}")) return;
        try {
            MinecraftServer server = player.createCommandSourceStack().getServer();
            String command = String.format(Locale.ROOT, "playsound %s master %s %.2f %.2f %.2f %.3f %.3f", sound,
                    name, player.getX(), player.getY(), player.getZ(), volume, pitch);
            // The console stands in the overworld, and /playsound plays in its source's world.
            String dimension = worldId.apply(levelOf.apply(player));
            if (dimension != null && dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
                command = "execute in " + dimension + " run " + command;
            }
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
        } catch (RuntimeException | LinkageError ignored) {
            // A message sound is decoration; never fail the message for it.
        }
    }

    // -- Gameplay ------------------------------------------------------------------------------

    @Override
    public Boolean god(ServerPlayer player) {
        return player.getAbilities().invulnerable;
    }

    @Override
    public boolean setGod(ServerPlayer player, boolean on) {
        player.getAbilities().invulnerable = on;
        player.onUpdateAbilities();
        return true;
    }

    @Override
    public float[] abilitySpeeds(ServerPlayer player) {
        Abilities abilities = player.getAbilities();
        return new float[]{abilities.getWalkingSpeed(), abilities.getFlyingSpeed()};
    }

    @Override
    public boolean setAbilitySpeed(ServerPlayer player, boolean fly, float value) {
        // Vanilla copies the walking speed into the movement speed attribute every tick.
        if (fly) player.getAbilities().setFlyingSpeed(value);
        else player.getAbilities().setWalkingSpeed(value);
        player.onUpdateAbilities();
        return true;
    }

    @Override
    public boolean isFlying(ServerPlayer player) {
        return player.getAbilities().flying;
    }

    @Override
    public boolean extinguish(ServerPlayer player) {
        player.clearFire();
        return true;
    }

    @Override
    public boolean ignite(ServerPlayer player, int seconds) {
        player.setRemainingFireTicks(Math.max(player.getRemainingFireTicks(), seconds * 20));
        return true;
    }

    @Override
    public String wearHeldItem(ServerPlayer player) {
        ItemStack hand = player.getMainHandItem();
        if (hand.isEmpty()) return "";
        ItemStack helmet = player.getItemBySlot(EquipmentSlot.HEAD);
        player.setItemSlot(EquipmentSlot.HEAD, hand.copy());
        player.setItemInHand(InteractionHand.MAIN_HAND, helmet.isEmpty() ? ItemStack.EMPTY : helmet.copy());
        return itemIdOf.apply(hand.getItem());
    }

    @Override
    public List<String> repair(ServerPlayer player, boolean all) {
        List<String> repaired = new ArrayList<String>();
        if (all) {
            Inventory inventory = player.getInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                ItemStack stack = inventory.getItem(slot);
                if (repairOne(stack)) repaired.add(itemIdOf.apply(stack.getItem()));
            }
        } else {
            ItemStack stack = player.getMainHandItem();
            if (repairOne(stack)) repaired.add(itemIdOf.apply(stack.getItem()));
        }
        return repaired;
    }

    private static boolean repairOne(ItemStack stack) {
        if (stack.isEmpty() || !stack.isDamageableItem() || !stack.isDamaged()) return false;
        stack.setDamageValue(0);
        return true;
    }

    @Override
    public Boolean nightVision(ServerPlayer player) {
        for (MobEffectInstance effect : player.getActiveEffects()) {
            if ("effect.minecraft.night_vision".equals(effect.getDescriptionId())) return true;
        }
        return false;
    }

    @Override
    public boolean setNightVision(ServerPlayer player, boolean on) {
        String name = player.getScoreboardName();
        if (!name.matches("[A-Za-z0-9_.+-]{1,32}")) return false;
        MinecraftServer server = player.createCommandSourceStack().getServer();
        // Through the command: MobEffects' type changed (MobEffect, then a holder) across these versions.
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), on
                ? "effect give " + name + " minecraft:night_vision infinite 0 true"
                : "effect clear " + name + " minecraft:night_vision");
        return true;
    }

    @Override
    public boolean airborne(ServerPlayer player) {
        return !player.onGround() && !player.isInWater() && !player.getAbilities().flying && !player.isPassenger();
    }

    @Override
    public boolean giveSlowFall(ServerPlayer player, int seconds) {
        String name = player.getScoreboardName();
        if (!name.matches("[A-Za-z0-9_.+-]{1,32}")) return false;
        MinecraftServer server = player.createCommandSourceStack().getServer();
        // Through the command, as for night vision: the effect types changed across these versions.
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                "effect give " + name + " minecraft:slow_falling " + seconds + " 0 true");
        return true;
    }

    @Override
    public boolean respawnPointsSupported() {
        return respawns != null;
    }

    @Override
    public Homes.Position respawnPoint(ServerPlayer player) {
        Respawns lookup = respawns;
        if (lookup == null) return null;
        try {
            Respawn found = lookup.find(player);
            if (found == null || found.level == null) return null;
            return new Homes.Position(worldId.apply(found.level), found.x, found.y, found.z, found.yaw, found.pitch);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    @Override
    public boolean freeze(ServerPlayer player) {
        player.setTicksFrozen(player.getTicksRequiredToFreeze());
        return true;
    }

    @Override
    public boolean resetRest(ServerPlayer player) {
        player.resetStat(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.TIME_SINCE_REST));
        return true;
    }

    @Override
    public boolean setScale(ServerPlayer player, double scale) {
        MinecraftServer server = player.createCommandSourceStack().getServer();
        CommandSourceStack console = server.createCommandSourceStack().withSuppressedOutput();
        String value = java.math.BigDecimal.valueOf(scale).toPlainString();
        // Through the command: Attributes.SCALE is 1.20.5+, named generic.scale until 1.21.2.
        for (String attribute : new String[]{"minecraft:scale", "minecraft:generic.scale"}) {
            try {
                server.getCommands().getDispatcher().execute("attribute " + player.getStringUUID() + " " + attribute
                        + " base set " + value, console);
                return true;
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException unknown) {
                // Not this game version's name for it.
            }
        }
        return false;
    }

    @Override
    public boolean openMenu(ServerPlayer viewer, String kind, ServerPlayer owner) {
        final ContainerLevelAccess access = ContainerLevelAccess.create(levelOf.apply(viewer), viewer.blockPosition());
        MenuProvider provider;
        switch (kind) {
            case "invsee":
                // The owner's 36 storage slots (hotbar first), then armour (helmet first) and off-hand;
                // the menu stays open while the owner is online.
                final SimpleContainer view = invseeView(owner.getInventory());
                provider = new SimpleMenuProvider((id, inventory, player) -> invseeMenu(id, inventory, view, owner),
                        Component.literal(owner.getScoreboardName() + "'s Inventory"));
                break;
            case "enderchest":
                final PlayerEnderChestContainer chest = owner.getEnderChestInventory();
                provider = new SimpleMenuProvider((id, inventory, player) -> ChestMenu.threeRows(id, inventory, chest),
                        owner == viewer ? Component.translatable("container.enderchest")
                                : Component.literal(owner.getScoreboardName() + "'s Ender Chest"));
                break;
            case "workbench":
                provider = new SimpleMenuProvider((id, inventory, player) -> new CraftingMenu(id, inventory, access) {
                    @Override
                    public boolean stillValid(Player player1) {
                        return true;
                    }
                }, Component.translatable("container.crafting"));
                break;
            case "anvil":
                provider = new SimpleMenuProvider((id, inventory, player) -> new AnvilMenu(id, inventory, access) {
                    @Override
                    public boolean stillValid(Player player1) {
                        return true;
                    }
                }, Component.translatable("container.repair"));
                break;
            case "grindstone":
                provider = new SimpleMenuProvider((id, inventory, player) -> new GrindstoneMenu(id, inventory, access) {
                    @Override
                    public boolean stillValid(Player player1) {
                        return true;
                    }
                }, Component.translatable("container.grindstone_title"));
                break;
            case "stonecutter":
                provider = new SimpleMenuProvider((id, inventory, player) -> new StonecutterMenu(id, inventory, access) {
                    @Override
                    public boolean stillValid(Player player1) {
                        return true;
                    }
                }, Component.translatable("container.stonecutter"));
                break;
            case "loom":
                provider = new SimpleMenuProvider((id, inventory, player) -> new LoomMenu(id, inventory, access) {
                    @Override
                    public boolean stillValid(Player player1) {
                        return true;
                    }
                }, Component.translatable("container.loom"));
                break;
            case "smithing":
                provider = new SimpleMenuProvider((id, inventory, player) -> new SmithingMenu(id, inventory, access) {
                    @Override
                    public boolean stillValid(Player player1) {
                        return true;
                    }
                }, Component.translatable("container.upgrade"));
                break;
            case "cartography":
                provider = new SimpleMenuProvider((id, inventory, player) -> new CartographyTableMenu(id, inventory, access) {
                    @Override
                    public boolean stillValid(Player player1) {
                        return true;
                    }
                }, Component.translatable("container.cartography_table"));
                break;
            case "disposal":
                // A fresh container nobody keeps: whatever is left in it when it closes is gone.
                provider = new SimpleMenuProvider((id, inventory, player) ->
                        ChestMenu.threeRows(id, inventory, new SimpleContainer(27)), Component.literal("Disposal"));
                break;
            default:
                return false;
        }
        viewer.openMenu(provider);
        return true;
    }

    /** {@code /invsee}'s cells: 0-35 storage, 36-39 helmet to boots, 40 off-hand, 41-44 locked. */
    static final int INVSEE_LOCKED = 41;
    static final int INVSEE_SIZE = 45;

    /** The owner's inventory slot behind each {@code /invsee} cell, or -1 for a locked one. */
    static int invseeSlot(int cell) {
        if (cell >= 0 && cell < 36) return cell;
        switch (cell) {
            case 36: return 39; // helmet
            case 37: return 38; // chestplate
            case 38: return 37; // leggings
            case 39: return 36; // boots
            case 40: return 40; // off-hand
            default: return -1;
        }
    }

    private static SimpleContainer invseeView(final Inventory storage) {
        return new SimpleContainer(INVSEE_SIZE) {
            @Override
            public ItemStack getItem(int cell) {
                int slot = invseeSlot(cell);
                return slot < 0 ? ItemStack.EMPTY : storage.getItem(slot);
            }

            @Override
            public void setItem(int cell, ItemStack stack) {
                int slot = invseeSlot(cell);
                if (slot >= 0) storage.setItem(slot, stack);
            }

            @Override
            public ItemStack removeItem(int cell, int amount) {
                int slot = invseeSlot(cell);
                return slot < 0 ? ItemStack.EMPTY : storage.removeItem(slot, amount);
            }

            @Override
            public ItemStack removeItemNoUpdate(int cell) {
                int slot = invseeSlot(cell);
                return slot < 0 ? ItemStack.EMPTY : storage.removeItemNoUpdate(slot);
            }

            @Override
            public boolean isEmpty() {
                return storage.isEmpty();
            }

            @Override
            public void setChanged() {
                storage.setChanged();
            }

            @Override
            public void clearContent() {
                // Never clears the owner's inventory.
            }

            @Override
            public boolean stillValid(Player player) {
                return true;
            }
        };
    }

    /** Five rows over {@code view}; the four cells after the off-hand take nothing and give nothing. */
    private static ChestMenu invseeMenu(int id, Inventory viewerInventory, SimpleContainer view, ServerPlayer owner) {
        InvseeMenu menu = invseeMenus.create(id, viewerInventory, view, owner);
        try {
            lockInvseeCells(menu, view);
        } catch (NoSuchMethodError newerSlot) {
            // 26.4 slots take a section; the 26.x adapter's InvseeMenu refuses clicks on those cells.
        }
        return menu;
    }

    /** The /invsee menu over an online player's inventory. */
    public static class InvseeMenu extends ChestMenu {
        protected final SimpleContainer view;
        private final ServerPlayer owner;

        public InvseeMenu(int id, Inventory viewerInventory, SimpleContainer view, ServerPlayer owner) {
            super(MenuType.GENERIC_9x5, id, viewerInventory, view, 5);
            this.view = view;
            this.owner = owner;
        }

        /** Whether menu slot {@code slot} is one of the cells after the off-hand. */
        public static boolean lockedCell(int slot) {
            return slot >= INVSEE_LOCKED && slot < INVSEE_SIZE;
        }

        @Override
        public boolean stillValid(Player player) {
            return !owner.isRemoved();
        }

        @Override
        public boolean canDragTo(net.minecraft.world.inventory.Slot slot) {
            return slot.container != view || invseeSlot(slot.getContainerSlot()) >= 0;
        }

        @Override
        public boolean canTakeItemForPickAll(ItemStack stack, net.minecraft.world.inventory.Slot slot) {
            return (slot.container != view || invseeSlot(slot.getContainerSlot()) >= 0) && super.canTakeItemForPickAll(stack, slot);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int index) {
            if (index < INVSEE_SIZE) return invseeSlot(index) < 0 ? ItemStack.EMPTY : super.quickMoveStack(player, index);
            // From the viewer's own inventory: into the owner's storage, never the locked cells.
            net.minecraft.world.inventory.Slot from = this.slots.get(index);
            if (!from.hasItem()) return ItemStack.EMPTY;
            ItemStack moving = from.getItem();
            ItemStack before = moving.copy();
            if (!this.moveItemStackTo(moving, 0, 36, false)) return ItemStack.EMPTY;
            if (moving.isEmpty()) from.set(ItemStack.EMPTY);
            else from.setChanged();
            return before;
        }
    }

    private static void lockInvseeCells(ChestMenu menu, SimpleContainer view) {
        for (int cell = INVSEE_LOCKED; cell < INVSEE_SIZE; cell++) {
            net.minecraft.world.inventory.Slot shown = menu.slots.get(cell);
            net.minecraft.world.inventory.Slot locked = new net.minecraft.world.inventory.Slot(view, cell, shown.x, shown.y) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return false;
                }

                @Override
                public boolean mayPickup(Player player) {
                    return false;
                }
            };
            locked.index = cell;
            menu.slots.set(cell, locked);
        }
    }

    @Override
    public boolean supportsRtp() {
        return TICKING.get();
    }

    @Override
    public boolean supportsCompanions() {
        return COMPANION_HOOKED.get();
    }

    @Override
    public Collection<String> worldIds(CommandSourceStack source) {
        List<String> ids = new ArrayList<String>();
        for (ServerLevel level : source.getServer().getAllLevels()) ids.add(worldId.apply(level));
        return ids;
    }

    @Override
    public NativeRtp.World world(CommandSourceStack source, String id) {
        for (ServerLevel level : source.getServer().getAllLevels()) {
            String levelId = worldId.apply(level);
            if (levelId.equals(id)) return new MinecraftRtpWorld(level, levelId);
        }
        return null;
    }

    // -- Staff tools --

    @Override
    public Experience.State experience(ServerPlayer player) {
        return Experience.fromBar(player.experienceLevel, player.experienceProgress);
    }

    @Override
    public boolean setExperience(ServerPlayer player, Experience.State state) {
        player.experienceProgress = state.progress();
        player.totalExperience = (int) Math.min(Integer.MAX_VALUE, state.total());
        player.setExperienceLevels(state.level()); // also marks the bar to be sent again
        return true;
    }

    @Override
    public int[] heldStack(ServerPlayer player) {
        ItemStack held = player.getMainHandItem();
        return held.isEmpty() ? new int[]{0, 0} : new int[]{held.getCount(), held.getMaxStackSize()};
    }

    @Override
    public boolean setHeldCount(ServerPlayer player, int count) {
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty() || count < 1 || count > held.getMaxStackSize()) return false;
        held.setCount(count);
        player.containerMenu.broadcastChanges();
        return true;
    }

    @Override
    public Boolean breakBlock(ServerPlayer player, int x, int y, int z) {
        return player.gameMode.destroyBlock(new BlockPos(x, y, z));
    }

    @Override
    public Integer runAt(CommandSourceStack source, String id, double x, double y, double z, String command) {
        MinecraftServer server = source.getServer();
        for (ServerLevel level : server.getAllLevels()) {
            if (!worldId.apply(level).equals(id)) continue;
            CommandSourceStack at = server.createCommandSourceStack().withLevel(level)
                    .withPosition(new net.minecraft.world.phys.Vec3(x, y, z)).withSuppressedOutput();
            try {
                return gameCompat.execute(server, at, command);
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException refused) {
                throw new IllegalArgumentException(refused.getMessage(), refused);
            }
        }
        throw new IllegalArgumentException("unknown world " + id);
    }

    // -- Bans: the server's own lists, so vanilla's login check, /pardon and /banlist apply to them --

    @Override
    public boolean supportsBans() {
        return true;
    }

    @Override
    public boolean supportsLoginGate() {
        return true;
    }

    @Override
    public boolean ban(CommandSourceStack source, UUID player, String name, long expiresAtMillis, String reason, String actor) {
        // Built from the JSON banned-players.json holds, whose shape every version shares, unlike the entry's key type.
        com.google.gson.JsonObject json = new com.google.gson.JsonObject();
        json.addProperty("uuid", player.toString());
        json.addProperty("name", name);
        json.addProperty("created", BanListEntry.DATE_FORMAT.format(new Date()));
        json.addProperty("source", actor);
        json.addProperty("expires", expiresAtMillis > 0L ? BanListEntry.DATE_FORMAT.format(new Date(expiresAtMillis)) : BanListEntry.EXPIRES_NEVER);
        json.addProperty("reason", reason);
        try {
            source.getServer().getPlayerList().getBans().add(new UserBanListEntry(json));
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    @Override
    public int pardon(CommandSourceStack source, String name) {
        UserBanList bans = source.getServer().getPlayerList().getBans();
        int removed = 0;
        for (UserBanListEntry entry : new ArrayList<UserBanListEntry>(bans.getEntries())) {
            if (!name.equalsIgnoreCase(entry.getDisplayName().getString())) continue;
            bans.remove(entry);
            removed++;
        }
        return removed;
    }

    @Override
    public boolean banIp(CommandSourceStack source, String address, long expiresAtMillis, String reason, String actor) {
        try {
            source.getServer().getPlayerList().getIpBans().add(new IpBanListEntry(address, new Date(), actor,
                    expiresAtMillis > 0L ? new Date(expiresAtMillis) : null, reason));
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    @Override
    public int pardonIp(CommandSourceStack source, String address) {
        IpBanList bans = source.getServer().getPlayerList().getIpBans();
        if (!bans.isBanned(address)) return 0;
        bans.remove(address);
        return 1;
    }

    @Override
    public List<NativeBan> bans(CommandSourceStack source) {
        long now = System.currentTimeMillis();
        List<NativeBan> out = new ArrayList<NativeBan>();
        for (UserBanListEntry entry : source.getServer().getPlayerList().getBans().getEntries()) {
            NativeBan ban = new NativeBan(entry.getDisplayName().getString(), false, entry.getReason(), entry.getSource(),
                    entry.getExpires() == null ? 0L : entry.getExpires().getTime());
            if (!ban.isExpired(now)) out.add(ban);
        }
        for (IpBanListEntry entry : source.getServer().getPlayerList().getIpBans().getEntries()) {
            NativeBan ban = new NativeBan(entry.getDisplayName().getString(), true, entry.getReason(), entry.getSource(),
                    entry.getExpires() == null ? 0L : entry.getExpires().getTime());
            if (!ban.isExpired(now)) out.add(ban);
        }
        return out;
    }

    @Override
    public String addressOf(ServerPlayer player) {
        return player.getIpAddress();
    }

    @Override
    public Double ticksPerSecond(CommandSourceStack source) {
        return TICKING.get() ? TICK_RATE.perSecond() : null;
    }

    @Override
    public int[] worldLoad(CommandSourceStack source, String id) {
        for (ServerLevel level : source.getServer().getAllLevels()) {
            if (!worldId.apply(level).equals(id)) continue;
            int entities = 0;
            for (Object ignored : level.getAllEntities()) entities++;
            return new int[]{level.getChunkSource().getLoadedChunksCount(), entities};
        }
        return null;
    }

    @Override
    public int[] worldSpawnColumn(CommandSourceStack source, String id) {
        // The End shares the overworld's spawn data, which may lie over the void; its island is at 0, 0.
        if ("minecraft:the_end".equals(id)) return new int[]{0, 0};
        for (ServerLevel level : source.getServer().getAllLevels()) {
            if (!worldId.apply(level).equals(id)) continue;
            BlockPos pos = spawnPos.apply(level);
            return pos == null ? null : new int[]{pos.getX(), pos.getZ()};
        }
        return null;
    }

    @Override
    public int[] targetBlock(ServerPlayer player, int range) {
        HitResult hit = player.pick(range, 1.0F, false);
        if (hit instanceof BlockHitResult && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = ((BlockHitResult) hit).getBlockPos();
            return new int[]{pos.getX(), pos.getY(), pos.getZ()};
        }
        return null;
    }

    @Override
    public void showMarker(ServerPlayer player, int x, int y, int z) {
        player.connection.send(new ClientboundBlockUpdatePacket(new BlockPos(x, y, z), Blocks.GLOWSTONE.defaultBlockState()));
    }

    // -- A player's own clock and weather (/ptime, /pweather) --

    /**
     * Sends each player with their own time or weather that state again, every tick after the worlds
     * tick, so the game's own time syncs, weather changes and respawns never show through.
     */
    private void tickPlayerClocks(MinecraftServer server) {
        PlayerClock clock = playerClock;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            long[] time = PLAYER_TIME.get(player.getUUID());
            if (time != null && clock != null) sendTime(player, time, clock);
            Boolean storm = PLAYER_WEATHER.get(player.getUUID());
            if (storm != null) sendWeather(player, storm, storm ? 1F : 0F, 0F);
        }
    }

    private void sendTime(ServerPlayer player, long[] time, PlayerClock clock) {
        ServerLevel level = levelOf.apply(player);
        long world = clock.dayTime(level);
        if (world < 0) return;
        boolean relative = time[1] == 1L;
        net.minecraft.network.protocol.Packet<?> packet = clock.time(level, relative ? world + time[0] : time[0], relative);
        if (packet != null) player.connection.send(packet);
    }

    private static void sendWeather(ServerPlayer player, boolean raining, float rain, float thunder) {
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundGameEventPacket(raining
                ? net.minecraft.network.protocol.game.ClientboundGameEventPacket.START_RAINING
                : net.minecraft.network.protocol.game.ClientboundGameEventPacket.STOP_RAINING, 0F));
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundGameEventPacket(
                net.minecraft.network.protocol.game.ClientboundGameEventPacket.RAIN_LEVEL_CHANGE, rain));
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundGameEventPacket(
                net.minecraft.network.protocol.game.ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE, thunder));
    }

    @Override
    public Long worldDayTime(ServerPlayer player) {
        PlayerClock clock = playerClock;
        if (clock == null) return null;
        long time = clock.dayTime(levelOf.apply(player));
        return time < 0 ? null : time;
    }

    @Override
    public long[] playerTime(ServerPlayer player) {
        long[] time = PLAYER_TIME.get(player.getUUID());
        return time == null ? null : time.clone();
    }

    @Override
    public boolean setPlayerTime(ServerPlayer player, Long ticks, boolean relative) {
        PlayerClock clock = playerClock;
        if (clock == null || !TICKING.get()) return false;
        if (ticks == null) {
            if (PLAYER_TIME.remove(player.getUUID()) != null) {
                net.minecraft.network.protocol.Packet<?> world = clock.worldTime(levelOf.apply(player));
                if (world != null) player.connection.send(world);
            }
            return true;
        }
        long[] time = new long[]{ticks, relative ? 1L : 0L};
        PLAYER_TIME.put(player.getUUID(), time);
        sendTime(player, time, clock);
        return true;
    }

    @Override
    public Boolean playerWeather(ServerPlayer player) {
        return PLAYER_WEATHER.get(player.getUUID());
    }

    @Override
    public boolean setPlayerWeather(ServerPlayer player, Boolean storm) {
        if (!TICKING.get()) return false;
        if (storm == null) {
            if (PLAYER_WEATHER.remove(player.getUUID()) != null) {
                ServerLevel level = levelOf.apply(player);
                sendWeather(player, level.isRaining(), level.getRainLevel(1F), level.getThunderLevel(1F));
            }
            return true;
        }
        PLAYER_WEATHER.put(player.getUUID(), storm);
        sendWeather(player, storm, storm ? 1F : 0F, 0F);
        return true;
    }

    // -- Item names and lore (/rename, /lore) --

    @Override
    public String heldItemName(ServerPlayer player) {
        ItemStack held = player.getMainHandItem();
        return held.isEmpty() ? null : held.getHoverName().getString();
    }

    @Override
    public String heldCustomName(ServerPlayer player) {
        ItemText text = itemText;
        ItemStack held = player.getMainHandItem();
        if (text == null || held.isEmpty()) return null;
        Component name = text.customName(held);
        return name == null ? null : name.getString();
    }

    @Override
    public boolean setHeldCustomName(ServerPlayer player, String name) {
        ItemText text = itemText;
        ItemStack held = player.getMainHandItem();
        if (text == null || held.isEmpty()) return false;
        text.setCustomName(held, name == null ? null : unitalic(name));
        player.containerMenu.broadcastChanges();
        return true;
    }

    @Override
    public List<String> heldLore(ServerPlayer player) {
        ItemText text = itemText;
        ItemStack held = player.getMainHandItem();
        if (text == null || held.isEmpty()) return null;
        List<String> lines = new ArrayList<String>();
        for (Component line : text.lore(held)) lines.add(line.getString());
        return lines;
    }

    @Override
    public boolean setHeldLore(ServerPlayer player, List<String> lines) {
        ItemText text = itemText;
        ItemStack held = player.getMainHandItem();
        if (text == null || held.isEmpty()) return false;
        List<Component> components = new ArrayList<Component>();
        for (String line : lines) components.add(unitalic(line));
        text.setLore(held, components);
        player.containerMenu.broadcastChanges();
        return true;
    }

    // -- Acting as a player (/sudo) --

    @Override
    public boolean runAs(ServerPlayer player, String command) {
        // The server's own path for a typed command: parsing, permission level, errors and logging.
        levelOf.apply(player).getServer().getCommands().performPrefixedCommand(player.createCommandSourceStack(), command);
        return true;
    }

    @Override
    public boolean chatAs(ServerPlayer player, String message) {
        // Allium's chat channels and mutes first; with channels off, the line vanilla chat would show.
        if (!handleChat(player, message)) {
            Component line = Component.translatable("chat.type.text", player.getDisplayName(), Component.literal(message));
            levelOf.apply(player).getServer().getPlayerList().broadcastSystemMessage(line, false);
        }
        return true;
    }

    // -- Glow (/glow) --

    @Override
    public boolean setGlow(ServerPlayer player, String choice) {
        GLOW.set(player, choice, levelOf.apply(player).getServer());
        return true;
    }

    @Override
    public Boolean toggleGlowSpectatorOnly(ServerPlayer player) {
        return GLOW.toggleSpectatorOnly(player, levelOf.apply(player).getServer());
    }

    private static ServerLevel levelOf(MinecraftNativePlatform platform, ServerPlayer player) {
        return platform.levelOf.apply(player);
    }

    // -- Kits (/kit, /createkit) --

    @Override
    public Boolean canRun(CommandSourceStack source, String command) {
        MinecraftServer server = source.getServer();
        return gameCompat.parses(server, server.createCommandSourceStack().withSuppressedOutput(), command);
    }

    @Override
    public Collection<String> itemIds() {
        return java.util.Collections.unmodifiableSet(registeredItems.keySet());
    }

    @Override
    public Collection<String> emptyArmorSlots(ServerPlayer player) {
        List<String> empty = new ArrayList<>(4);
        if (player.getItemBySlot(EquipmentSlot.HEAD).isEmpty()) empty.add("head");
        if (player.getItemBySlot(EquipmentSlot.CHEST).isEmpty()) empty.add("chest");
        if (player.getItemBySlot(EquipmentSlot.LEGS).isEmpty()) empty.add("legs");
        if (player.getItemBySlot(EquipmentSlot.FEET).isEmpty()) empty.add("feet");
        return empty;
    }

    @Override
    public Integer maxStackSize(CommandSourceStack source, String itemId) {
        Item item = registeredItems.get(itemId);
        return item == null ? null : new ItemStack(item).getMaxStackSize();
    }

    @Override
    public Boolean placeableBlock(String itemId) {
        Item item = registeredItems.get(itemId);
        // Buckets of powder snow are block items that leave a bucket behind, which Paper refuses too.
        return item instanceof net.minecraft.world.item.BlockItem && !itemId.endsWith("_bucket");
    }

    @Override
    public codes.castled.allium.brigadier.NativeUnlimited.Snapshot unlimitedSnapshot(ServerPlayer player, java.util.Set<String> items) {
        ItemText text = itemText;
        if (text == null) return null;
        Map<String, Integer> uses = new java.util.HashMap<String, Integer>();
        for (String name : items) {
            Item item = registeredItems.get(name.contains(":") ? name : "minecraft:" + name);
            if (item != null) uses.put(name, player.getStats().getValue(net.minecraft.stats.Stats.ITEM_USED.get(item)));
        }
        return new codes.castled.allium.brigadier.NativeUnlimited.Snapshot(hand(text, player, InteractionHand.MAIN_HAND),
                hand(text, player, InteractionHand.OFF_HAND), uses);
    }

    private codes.castled.allium.brigadier.NativeUnlimited.Hand hand(ItemText text, ServerPlayer player, InteractionHand which) {
        ItemStack stack = player.getItemInHand(which);
        if (stack.isEmpty()) return new codes.castled.allium.brigadier.NativeUnlimited.Hand(stack, null, 0, true);
        String id = itemIdOf.apply(stack.getItem());
        return new codes.castled.allium.brigadier.NativeUnlimited.Hand(stack, codes.castled.allium.brigadier.NativeUnlimited.shortName(id),
                stack.getCount(), plain(text, player, stack));
    }

    @Override
    public boolean setHeld(ServerPlayer player, boolean offhand, String name, int count) {
        Item item = registeredItems.get(name.contains(":") ? name : "minecraft:" + name);
        if (item == null) return false;
        player.setItemInHand(offhand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND, new ItemStack(item, count));
        return true;
    }

    @Override
    public Integer heldFireworkEffects(ServerPlayer player) {
        Fireworks data = fireworks;
        if (data == null) return null;
        ItemStack held = player.getMainHandItem();
        if (held.getItem() != net.minecraft.world.item.Items.FIREWORK_ROCKET) return -1;
        try {
            return data.explosions(held);
        } catch (RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    @Override
    public boolean editHeldFirework(ServerPlayer player, boolean clear, Integer power,
                                    List<codes.castled.allium.brigadier.NativeFireworks.Explosion> add) {
        Fireworks data = fireworks;
        ItemStack held = player.getMainHandItem();
        if (data == null || held.getItem() != net.minecraft.world.item.Items.FIREWORK_ROCKET) return false;
        try {
            data.edit(held, clear, power, add);
            return true;
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    /**
     * Copies of the held rocket go up from the player's feet, as on Paper. Aimed, the copy flies at most
     * power 1 and starts along the player's look; an unaimed rocket speeds up those sideways motions.
     */
    @Override
    public boolean launchHeldFirework(ServerPlayer player, int count, boolean aimed) {
        Fireworks data = fireworks;
        ItemStack held = player.getMainHandItem();
        if (data == null || held.getItem() != net.minecraft.world.item.Items.FIREWORK_ROCKET) return false;
        try {
            for (int i = 0; i < count; i++) {
                ItemStack copy = held.copy();
                copy.setCount(1);
                if (aimed && data.power(copy) > 1) data.edit(copy, false, 1, java.util.Collections.<codes.castled.allium.brigadier.NativeFireworks.Explosion>emptyList());
                net.minecraft.world.entity.projectile.FireworkRocketEntity rocket = new net.minecraft.world.entity.projectile.FireworkRocketEntity(
                        player.level(), player.getX(), player.getY(), player.getZ(), copy);
                if (aimed) rocket.setDeltaMovement(player.getLookAngle().scale(0.07));
                player.level().addFreshEntity(rocket);
            }
            return true;
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    @Override
    public List<String> enchantmentIds(CommandSourceStack source) {
        Enchanting rules = enchanting;
        if (rules == null) return java.util.Collections.emptyList();
        try {
            return rules.ids(source.getServer());
        } catch (RuntimeException | LinkageError unsupported) {
            return java.util.Collections.emptyList();
        }
    }

    @Override
    public codes.castled.allium.brigadier.NativeEnchanting.Outcome enchantHeld(ServerPlayer player, String id, int level, boolean unsafe) {
        Enchanting rules = enchanting;
        if (rules == null) return null;
        ItemStack held = player.getMainHandItem();
        String item = held.isEmpty() ? "" : held.getHoverName().getString();
        if (held.isEmpty()) {
            return codes.castled.allium.brigadier.NativeEnchanting.Outcome.of(codes.castled.allium.brigadier.NativeEnchanting.Outcome.Kind.NO_ITEM, id, item);
        }
        codes.castled.allium.brigadier.NativeEnchanting.Outcome made;
        try {
            made = rules.apply(player, held, id, level, unsafe);
        } catch (RuntimeException | LinkageError unsupported) {
            return null;
        }
        // The rules name things by id; messages use Paper's title case and the item's own name.
        return new codes.castled.allium.brigadier.NativeEnchanting.Outcome(made.kind, made.level, made.capped,
                codes.castled.allium.brigadier.NativeEnchanting.title(id), item,
                made.other == null ? null : codes.castled.allium.brigadier.NativeEnchanting.title(made.other));
    }

    /**
     * {@code /condense}, as on Paper: crafts the plain items among the 36 storage slots into blocks
     * with the server's own 3x3 (else 2x2) recipes, the most each recipe allows. Without
     * {@code onlyItem} it only uses recipes the block crafts back from, so nothing is lost for good.
     * The number of blocks made, or null where this game version cannot craft.
     */
    @Override
    public Integer condense(ServerPlayer player, String onlyItem) {
        Crafting lookup = crafting;
        ItemText text = itemText;
        if (lookup == null || text == null) return null;
        Inventory inventory = player.getInventory();
        ItemStack[] planned = new ItemStack[36];
        Map<Item, ItemStack> sources = new LinkedHashMap<Item, ItemStack>();
        for (int slot = 0; slot < 36; slot++) {
            planned[slot] = inventory.getItem(slot).copy();
            ItemStack stack = planned[slot];
            if (plain(text, player, stack) && (onlyItem == null || onlyItem.equals(itemIdOf.apply(stack.getItem())))) {
                if (!sources.containsKey(stack.getItem())) sources.put(stack.getItem(), stack.copyWithCount(1));
            }
        }
        int crafted = 0;
        for (ItemStack source : sources.values()) {
            int count = 0;
            ItemStack result = ItemStack.EMPTY;
            for (int size = 3; size >= 2 && count == 0; size--) {
                ItemStack made;
                try {
                    made = lookup.craft(player, source, size);
                } catch (RuntimeException | LinkageError unsupported) {
                    return null;
                }
                if (made.isEmpty() || !plain(text, player, made) || !(made.getItem() instanceof net.minecraft.world.item.BlockItem)
                        || made.getItem() == source.getItem() || made.getCount() >= size * size) continue;
                if (onlyItem == null) {
                    ItemStack back = lookup.craft(player, made.copyWithCount(1), 1);
                    if (back.isEmpty() || back.getItem() != source.getItem() || back.getCount() * made.getCount() != size * size) continue;
                }
                count = size * size;
                result = made;
            }
            if (count == 0) continue;
            int total = 0;
            for (ItemStack stack : planned) if (stack.getItem() == source.getItem() && plain(text, player, stack)) total += stack.getCount();
            int batches = total / count;
            if (batches == 0) continue;
            ItemStack[] candidate = new ItemStack[36];
            for (int slot = 0; slot < 36; slot++) candidate[slot] = planned[slot].copy();
            int remaining = batches * count;
            for (int slot = 0; slot < 36 && remaining > 0; slot++) {
                ItemStack stack = candidate[slot];
                if (stack.getItem() != source.getItem() || !plain(text, player, stack)) continue;
                int taken = Math.min(remaining, stack.getCount());
                remaining -= taken;
                candidate[slot] = taken == stack.getCount() ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - taken);
            }
            int produced = batches * result.getCount();
            if (insert(text, player, candidate, result, produced, Math.min(result.getMaxStackSize(), inventory.getMaxStackSize()))) {
                planned = candidate;
                crafted += produced;
            }
        }
        if (crafted > 0) {
            for (int slot = 0; slot < 36; slot++) inventory.setItem(slot, planned[slot]);
        }
        return crafted;
    }

    private static boolean plain(ItemText text, ServerPlayer player, ItemStack stack) {
        return !stack.isEmpty() && text.rawData(stack, player).isEmpty();
    }

    /** Adds {@code count} of {@code result} to the slots, topping up stacks first: false when they do not fit. */
    private static boolean insert(ItemText text, ServerPlayer player, ItemStack[] slots, ItemStack result, int count, int max) {
        for (int slot = 0; slot < slots.length && count > 0; slot++) {
            ItemStack stack = slots[slot];
            if (stack.getItem() != result.getItem() || !plain(text, player, stack) || stack.getCount() >= max) continue;
            int added = Math.min(count, max - stack.getCount());
            slots[slot] = stack.copyWithCount(stack.getCount() + added);
            count -= added;
        }
        for (int slot = 0; slot < slots.length && count > 0; slot++) {
            if (!slots[slot].isEmpty()) continue;
            int added = Math.min(count, max);
            slots[slot] = result.copyWithCount(added);
            count -= added;
        }
        return count == 0;
    }

    @Override
    public Integer freeSlots(ServerPlayer player) {
        Inventory inventory = player.getInventory();
        int free = 0;
        for (int slot = 0; slot < 36; slot++) if (inventory.getItem(slot).isEmpty()) free++;
        return free;
    }

    @Override
    public List<String> storageItemSpecs(ServerPlayer player) {
        ItemText text = itemText;
        if (text == null) return null;
        List<String> specs = new ArrayList<String>();
        Inventory inventory = player.getInventory();
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            specs.add(itemIdOf.apply(stack.getItem()) + text.rawData(stack, player) + " " + stack.getCount());
        }
        return specs;
    }

    /** Colour-coded text as an item shows it: not in the italics the game gives custom names and lore. */
    private static Component unitalic(String legacy) {
        return Component.literal(legacy).withStyle(style -> style.withItalic(false));
    }

    @Override
    public double[] targetFace(ServerPlayer player, int range) {
        HitResult hit = player.pick(range, 1.0F, false);
        if (!(hit instanceof BlockHitResult) || hit.getType() != HitResult.Type.BLOCK) return null;
        BlockHitResult block = (BlockHitResult) hit;
        BlockPos pos = block.getBlockPos();
        net.minecraft.core.Direction face = block.getDirection();
        return new double[]{pos.getX() + 0.5D + face.getStepX(), pos.getY() + 0.5D + face.getStepY(),
                pos.getZ() + 0.5D + face.getStepZ()};
    }

    @Override
    public Integer surfaceY(CommandSourceStack source, String id, int x, int z) {
        ServerLevel level = level(source, id);
        return level == null ? null : level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
    }

    @Override
    public boolean lightning(CommandSourceStack source, String id, double x, double y, double z) {
        ServerLevel level = level(source, id);
        if (level == null) return false;
        @SuppressWarnings("unchecked")
        EntityType<LightningBolt> type = (EntityType<LightningBolt>) gameCompat.lightningBolt();
        LightningBolt bolt = new LightningBolt(type, level);
        bolt.setPos(x, y, z);
        bolt.setVisualOnly(true);
        return level.addFreshEntity(bolt);
    }

    @Override
    public boolean explode(CommandSourceStack source, String id, double x, double y, double z, float power) {
        ServerLevel level = level(source, id);
        if (level == null) return false;
        level.explode(null, x, y, z, power, false, Level.ExplosionInteraction.NONE);
        return true;
    }

    @Override
    public boolean primeTnt(CommandSourceStack source, String id, double x, double y, double z, int fuseTicks, ServerPlayer owner) {
        // Without Allium's tick nothing would stop vanilla's own explosion, which breaks blocks.
        if (!TICKING.get()) return false;
        ServerLevel level = level(source, id);
        if (level == null) return false;
        PrimedTnt tnt = new PrimedTnt(level, x, y, z, owner);
        tnt.setFuse(Math.max(2, fuseTicks));
        if (!level.addFreshEntity(tnt)) return false;
        HARMLESS_TNT.add(tnt);
        return true;
    }

    private ServerLevel level(CommandSourceStack source, String id) {
        for (ServerLevel level : source.getServer().getAllLevels()) {
            if (worldId.apply(level).equals(id)) return level;
        }
        return null;
    }

    @Override
    public Object serverHandle(CommandSourceStack source) {
        return source.getServer();
    }

    @Override
    public int maxPlayers(CommandSourceStack source) {
        return source.getServer().getPlayerList().getMaxPlayers();
    }

    @Override
    public String serverName(CommandSourceStack source) {
        return source.getServer().getServerModName();
    }
}
