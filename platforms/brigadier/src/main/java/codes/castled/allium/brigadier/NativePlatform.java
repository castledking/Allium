package codes.castled.allium.brigadier;

import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.portable.EconomyCraftBridge;
import codes.castled.allium.portable.NativeBan;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeEconomyBackend;
import codes.castled.allium.portable.NativeMessageSounds;
import codes.castled.allium.portable.NativeRtp;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.xp.Experience;
import com.mojang.brigadier.CommandDispatcher;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Version-independent server adapter implemented by Fabric (1.14, 1.20.1, 1.21.11, 26.x)
 * and NeoForge (1.20.2, 26.x) so all Brigadier commands share one Java 8 implementation.
 */
public interface NativePlatform<S, P> {
    Path dataDirectory(S source);

    boolean isGamemaster(S source);

    /** Preserve the native permission check when Minecraft copies a command for client suggestions. */
    default Predicate<S> gamemasterRequirement() {
        return this::isGamemaster;
    }

    /** The named permission takes precedence over its operator default whenever the player is known. */
    default Predicate<S> operatorDefault(Predicate<S> check) {
        return new NativeCommandTree.OperatorDefault<S>(gamemasterRequirement(), check);
    }

    /** {@code node} from LuckPerms, else operator status; {@code /checkcommand} names the node. */
    default Predicate<S> operatorPermission(final String node) {
        return new NativeCommandTree.OperatorDefault<S>(gamemasterRequirement(),
                source -> NativeHelpCommands.permitted(this, source, node), node);
    }

    P playerOrNull(S source);

    UUID id(P player);

    String name(P player);

    Collection<P> onlinePlayers(S source);

    /** Opaque vanilla last-action timestamp, or Long.MIN_VALUE where activity is not available. */
    default long lastActionStamp(P player) {
        return Long.MIN_VALUE;
    }

    Homes.Position positionOf(P player);

    Homes.Position defaultSpawn(S source);

    boolean teleport(S source, P player, Homes.Position destination);

    /** The supported position below this request's live anchor, or null when there is no safe ground. */
    Homes.Position requestLanding(P mover, P anchor);

    /** Drop any pre-teleport fall and momentum only after a successful request. */
    void resetRequestFall(P mover);

    void reply(S source, String message);

    /** Expands external placeholders in administrator-authored text. */
    default String expandPlaceholders(S source, String template) {
        return template;
    }

    /** Executes a Minecraft handler with Allium's native feedback where the loader can adapt it. */
    default int runWithCommandFeedback(com.mojang.brigadier.Command<S> command,
                                       com.mojang.brigadier.context.CommandContext<S> context)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        return command.run(context);
    }


    /** The server's console, for output independent of the command's caller. */
    default S consoleSource(S source) {
        return playerOrNull(source) == null ? source : null;
    }

    void send(P player, String message);

    void broadcast(S source, String message);

    void heal(P player);

    void feed(P player);

    boolean toggleFly(P player);

    boolean setGameMode(P player, String mode);

    /** Vanilla game mode id, or null when unavailable. */
    default String gameMode(P player) {
        return null;
    }

    int seaLevel(P player);

    int ping(P player);

    boolean setTime(S source, long ticks);

    boolean setWeather(S source, String mode);

    void clearInventory(P player);

    /**
     * Removes up to {@code max} items whose namespaced id {@code matches} from the player's storage,
     * armor and offhand, in slot order: how many went, or null when this loader cannot count them.
     * The predicate also receives the inventory slot (0-8 hotbar, 9-35 storage, 36-39 armor, 40 offhand)
     * so slot exclusions can be applied.
     */
    default Integer clearItems(P player, java.util.function.BiPredicate<Integer, String> matches, int max) {
        return null;
    }

    /** The player's selected hotbar slot (their main hand), or 0 when unavailable. */
    default int selectedSlot(P player) {
        return 0;
    }

    String heldItemId(P player);

    /** Captures plain item metadata on the server thread. Null on loaders without inventory access. */
    default ChatShare chatShare(P player, String type) { return null; }

    int heldItemCount(P player);

    /** A specific stack, so a command that switches slots cannot spend a use on a different item. */
    interface ToolStack {
        String itemId();
        int count();
        String binding();
        void bind(String data);
        void consume();
    }

    interface PowerTools<S, P> {
        boolean interact(S source, P player, ToolStack stack, String trigger, boolean offhand,
                         boolean sneaking, String target, UUID targetId);
        void tick();
        void quit(UUID player);
    }

    default boolean installPowerTools(PowerTools<S, P> handler) { return false; }
    default ToolStack heldTool(P player) { return null; }
    default boolean giveTool(P player, String itemId, String binding) { return false; }

    /** Whether the held player head has an assigned profile, or null when unavailable. */
    default Boolean heldSkullHasOwner(P player) {
        return null;
    }

    /** Changes only the held player head's profile. */
    default boolean setHeldSkullOwner(P player, String owner) {
        return false;
    }

    int consumeHeldItem(P player);

    Map<String, Integer> consumeSellableItems(P player, Predicate<String> sellable);

    Object serverHandle(S source);

    int maxPlayers(S source);

    String serverName(S source);

    void kick(P player, String reason);

    boolean isGamemasterPlayer(P player);

    // Called with a null source during dispatcher registration, before any player or console exists.
    default NativeConfig config(S source) {
        return new NativeConfig(dataDirectory(source));
    }

    default void reloadConfig(S source) {
        config(source).reload();
    }

    default NativeUpdates<S, P> updates() {
        return null;
    }

    /** Opens the vanilla changelog dialog when this game version supports it. */
    default boolean showUpdateChangelog(P player, NativeUpdates.Changelog changelog) {
        return false;
    }

    default void sendActionBar(P player, String message) {}

    /** Whether this loader ticks Allium and shows action bars, which {@code /actionbarmsg -t} needs. */
    default boolean supportsTimedActionBar() {
        return false;
    }

    /** Reloads everything {@code /allium reload} covers on this loader and returns the reply to show. */
    default String reloadAll(S source) {
        reloadConfig(source);
        return config(source).format("core.reload-success", "{prefix} &aConfiguration reloaded.");
    }

    /** {@code /allium version}: Allium's version, the loader and the game version. */
    default String versionLine(S source) {
        return "Allium";
    }

    /** Sends one line whose parts may be clickable; loaders without click events send the text alone. */
    default void send(P player, NativeText line) {
        send(player, line.plain());
    }

    // -- Commands. Loaders that can reach the server's command tree override these (help, hiding). --

    /** The server's live command dispatcher, or null when this loader cannot reach it. */
    default CommandDispatcher<S> commandDispatcher(S source) {
        return null;
    }

    /** Sends the player their command list again, after what they may use has changed. */
    default void refreshCommands(P player) {
    }

    /**
     * Called after a player's vanish state or level changed, so loaders that can hide players
     * (entity tracking and the tab list) reconcile who may see them. State-only loaders ignore it.
     */
    default void onVanishChanged(P player) {
    }

    /**
     * Runs a command line as the source, for lines that reach other mods' or vanilla's commands. From
     * 26.4 the game parses and runs commands from its own copy of the tree, so loaders send these there.
     */
    default int runCommand(S source, String command) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        CommandDispatcher<S> dispatcher = commandDispatcher(source);
        if (dispatcher == null) throw new IllegalStateException("No command tree on this loader");
        return dispatcher.execute(command, source);
    }

    /** Whether a command line parses completely for the source, without errors. */
    default boolean parses(S source, String command) {
        CommandDispatcher<S> dispatcher = commandDispatcher(source);
        if (dispatcher == null) return false;
        com.mojang.brigadier.ParseResults<S> parsed = dispatcher.parse(command, source);
        return !parsed.getReader().canRead() && parsed.getExceptions().isEmpty();
    }

    /**
     * The player who typed the command a source runs, for {@code /commandspy}: kept through
     * {@code /execute as}, and null for the console, command blocks and functions.
     */
    default P commandIssuer(S source) {
        return playerOrNull(source);
    }

    /** A command source acting as the player with their own permissions, or null when unsupported. */
    default S sourceOf(P player) {
        return null;
    }

    /** Sends a localized message and plays its sound, if it has one. */
    default void tell(P player, NativeConfig.Message message) {
        if (message == null) return;
        if (message.text != null && !message.text.isEmpty()) send(player, message.text);
        playMessageSound(player, message);
    }

    /**
     * Plays a message's sound at the player's message sound volume: their {@code /mfx} volume, else
     * {@code sounds.messages.fallback-volume}. Silent at zero.
     */
    default void playMessageSound(P player, NativeConfig.Message message) {
        if (player == null || message == null || message.sound == null) return;
        float volume = message.volume;
        S source = sourceOf(player);
        if (source != null) {
            volume = new NativeMessageSounds(dataDirectory(source))
                    .played(id(player), message, config(source).messageSoundFallback());
        }
        if (volume > 0F) playSound(player, message.sound, volume, message.pitch);
    }

    /** Plays {@code sound} (a namespaced id) to the player alone. Loaders without sounds ignore it. */
    default void playSound(P player, String sound, float volume, float pitch) {
    }

    // -- Random teleport. Loaders that can read worlds and tick Allium override all of these. --

    /** Whether {@code /rtp}, portals and {@code /settpr} work on this loader. */
    default boolean supportsRtp() {
        return false;
    }

    /** The ids of the loaded worlds, e.g. {@code minecraft:overworld}. */
    default Collection<String> worldIds(S source) {
        return Collections.emptyList();
    }

    /** The loaded world with this id, read on the server thread; null when there is none. */
    default NativeRtp.World world(S source, String worldId) {
        return null;
    }

    /**
     * The block column {x, z} around which {@code /world} looks for a safe spot in {@code worldId},
     * or null when unknown. The default knows only the world of {@link #defaultSpawn}.
     */
    default int[] worldSpawnColumn(S source, String worldId) {
        Homes.Position spawn = defaultSpawn(source);
        if (spawn == null || !spawn.world.equals(worldId)) return null;
        return new int[]{(int) Math.floor(spawn.x), (int) Math.floor(spawn.z)};
    }

    // -- Staff tools (/exp, /more, /break, /spawnmob). The defaults mean "not on this loader". --

    /** The player's experience, or null when this loader cannot read it. */
    default Experience.State experience(P player) {
        return null;
    }

    /** Sets the player's level, bar and total; false when unsupported. */
    default boolean setExperience(P player, Experience.State state) {
        return false;
    }

    /** {count, max stack size} of the held item ({0, 0} for an empty hand), or null when unsupported. */
    default int[] heldStack(P player) {
        return null;
    }

    /** Sets the held stack's size (1 to its max stack size); false when unsupported or the hand is empty. */
    default boolean setHeldCount(P player, int count) {
        return false;
    }

    /** Breaks the block as if the player mined it: true when broken, false when refused, null when unsupported. */
    default Boolean breakBlock(P player, int x, int y, int z) {
        return null;
    }

    /**
     * Runs a vanilla command as the server, standing at {@code (x, y, z)} of {@code worldId}: its result,
     * or null when this loader cannot. A command the game refuses throws {@link IllegalArgumentException}
     * with the game's reason.
     */
    default Integer runAt(S source, String worldId, double x, double y, double z, String command) {
        return null;
    }

    /** Runs a vanilla command as the server, standing at the default spawn: as {@link #runAt}. */
    default Integer runAsServer(S source, String command) {
        Homes.Position spawn = defaultSpawn(source);
        return spawn == null ? null : runAt(source, spawn.world, spawn.x, spawn.y, spawn.z, command);
    }

    // -- Bans, on the server's own ban lists so vanilla's login check, /pardon and /banlist see them. --

    /** Whether {@code /ban}, {@code /tempban}, the IP bans and {@code /banlist} work on this loader. */
    /** The mod that fills placeholders in text ({@link #expandPlaceholders}), or null when none is installed. */
    default String placeholderProvider() {
        return null;
    }

    /** Registered placeholder identifiers, without evaluating their handlers. */
    default Collection<String> placeholderIds() {
        return Collections.emptyList();
    }

    /** Whether the loader refuses joining players for /lockdown and /maintenance ({@link NativeAccessCommands#refusal}). */
    default boolean supportsLoginGate() {
        return false;
    }

    default boolean supportsBans() {
        return false;
    }

    /** Bans the player until {@code expiresAtMillis} (0 for ever); false when it could not be added. */
    default boolean ban(S source, UUID player, String name, long expiresAtMillis, String reason, String actor) {
        return false;
    }

    /** Lifts the bans on the player named {@code name}: how many were removed. */
    default int pardon(S source, String name) {
        return 0;
    }

    /** Bans the address until {@code expiresAtMillis} (0 for ever); false when it could not be added. */
    default boolean banIp(S source, String address, long expiresAtMillis, String reason, String actor) {
        return false;
    }

    /** Lifts the ban on the address: how many were removed. */
    default int pardonIp(S source, String address) {
        return 0;
    }

    /** Every player and IP ban still in force. */
    default List<NativeBan> bans(S source) {
        return Collections.emptyList();
    }

    /** The address the player is connected from, or null when unknown. */
    default String addressOf(P player) {
        return null;
    }

    /** Ticks per second over the last minute ({@code /gc}), or null when this loader does not tick Allium. */
    default Double ticksPerSecond(S source) {
        return null;
    }

    /** {loaded chunks, entities} of the world ({@code /gc}), or null when unknown. */
    default int[] worldLoad(S source, String worldId) {
        return null;
    }

    /** The block the player looks at within {@code range} blocks, as {x, y, z}; null for none. */
    default int[] targetBlock(P player, int range) {
        return null;
    }

    /** Shows the player alone a highlighted block at {@code (x, y, z)} of their world, as a hint. */
    default void showMarker(P player, int x, int y, int z) {
    }

    /** The spot half a block out from the face of the block the player looks at, as {x, y, z}; null for none. */
    default double[] targetFace(P player, int range) {
        return null;
    }

    /** The height just above the highest solid block of the column, or null when unknown. */
    default Integer surfaceY(S source, String worldId, int x, int z) {
        return null;
    }

    // -- Item names and lore. Text is in section-sign colour codes. --

    /** What the held item is called (its custom name, else its own name), or null for an empty hand. */
    default String heldItemName(P player) {
        return null;
    }

    /** The held item's custom name, or null when it has none, the hand is empty or this loader cannot tell. */
    default String heldCustomName(P player) {
        return null;
    }

    /** Sets the held item's custom name (null removes it); false for an empty hand or when unsupported. */
    default boolean setHeldCustomName(P player, String name) {
        return false;
    }

    /** The held item's lore lines, or null for an empty hand or when unsupported. */
    default List<String> heldLore(P player) {
        return null;
    }

    /** Replaces the held item's lore (empty removes it); false for an empty hand or when unsupported. */
    default boolean setHeldLore(P player, List<String> lines) {
        return false;
    }

    /** Whether right-clicks on entities reach Allium, which {@code /tppet} and {@code /tpent} need. */
    default boolean supportsCompanions() {
        return false;
    }

    // -- Acting as a player (/sudo). --

    /** Runs a command as the player, as if they had typed it, with their own permissions; false when unsupported. */
    default boolean runAs(P player, String command) {
        return false;
    }

    /** Has the player say a message in chat, through Allium's chat handling; false when unsupported. */
    default boolean chatAs(P player, String message) {
        return false;
    }

    // -- Glow (/glow), for the session. --

    /** Sets the player's glow: a colour name, {@code rainbow}, or null for none; false when unsupported. */
    default boolean setGlow(P player, String choice) {
        return false;
    }

    /** Toggles showing the player's glow only while in spectator: the new state, or null when unsupported. */
    default Boolean toggleGlowSpectatorOnly(P player) {
        return null;
    }

    // -- Items and kits. --

    /** Registered item ids, including modded items, as namespace:path. */
    default Collection<String> itemIds() {
        return Collections.emptySet();
    }

    /** The empty vanilla armor slots that can accept an item without replacing worn gear. */
    default Collection<String> emptyArmorSlots(P player) {
        return Collections.emptySet();
    }

    /** Whether vanilla would accept this command line from the server, without running it; null when unsupported. */
    default Boolean canRun(S source, String command) {
        return null;
    }

    /** The most of this item (a namespaced id) one slot holds, or null when unknown. */
    default Integer maxStackSize(S source, String itemId) {
        return null;
    }

    /**
     * Crafts the plain items in the player's storage into blocks, as {@code /condense} does: the number
     * of blocks made, or null when this game version cannot. {@code onlyItem} (a namespaced id) limits it
     * to one item.
     */
    default Integer condense(P player, String onlyItem) {
        return null;
    }

    /** The enchantment ids this game knows ({@code minecraft:sharpness}), empty where /enchant is unsupported. */
    default java.util.List<String> enchantmentIds(S source) {
        return java.util.Collections.emptyList();
    }

    /**
     * Sets enchantment {@code id} (one of {@link #enchantmentIds}) to {@code level} on the player's held
     * item, storing it on an enchanted book; level 0 removes it. Unless {@code unsafe}, the item must take
     * it, it may not clash with another and the level is lowered to the maximum. Null when unsupported.
     */
    default NativeEnchanting.Outcome enchantHeld(P player, String id, int level, boolean unsafe) {
        return null;
    }

    /** Explosions on the held firework rocket, -1 when the main hand holds no rocket, null when unsupported. */
    default Integer heldFireworkEffects(P player) {
        return null;
    }

    /**
     * Changes the held firework rocket: takes its explosions off ({@code clear}), sets its flight
     * ({@code power}, when given) and adds {@code add}. False when unsupported or no rocket is held.
     */
    default boolean editHeldFirework(P player, boolean clear, Integer power, java.util.List<NativeFireworks.Explosion> add) {
        return false;
    }

    /** Launches {@code count} copies of the held rocket from the player, along their look with at most power 1 when {@code aimed}. */
    default boolean launchHeldFirework(P player, int count, boolean aimed) {
        return false;
    }

    /** Whether {@code itemId} is a placeable block item for {@code /unlimited}; null when unsupported. */
    default Boolean placeableBlock(String itemId) {
        return null;
    }

    /** Both hands and the game's "used" statistic for each of {@code items} (short names); null when unsupported. */
    default NativeUnlimited.Snapshot unlimitedSnapshot(P player, java.util.Set<String> items) {
        return null;
    }

    /** Puts {@code count} plain {@code item} (a short name) in the main or off hand. */
    default boolean setHeld(P player, boolean offhand, String item, int count) {
        return false;
    }

    /** Empty slots among the player's 36 storage slots, or null when unsupported. */
    default Integer freeSlots(P player) {
        return null;
    }

    /**
     * The player's 36 storage slots as kit item specs ({@code "minecraft:diamond_sword[...] 1"}), empty
     * ones left out; null when this loader cannot write them.
     */
    default List<String> storageItemSpecs(P player) {
        return null;
    }

    // -- A player's own clock and weather (/ptime, /pweather), kept until they leave. --

    /** The day time of the player's world in ticks, or null when it has no clock or this loader cannot tell. */
    default Long worldDayTime(P player) {
        return null;
    }

    /** The player's own time as {ticks, 1 when an offset from the world's or 0 when frozen}, or null when it follows the world. */
    default long[] playerTime(P player) {
        return null;
    }

    /** Sets the player's own time (null follows the world again); false when unsupported. */
    default boolean setPlayerTime(P player, Long ticks, boolean relative) {
        return false;
    }

    /** The player's own weather: true for storm, false for clear, null for the world's. */
    default Boolean playerWeather(P player) {
        return null;
    }

    /** Sets the player's own weather (null follows the world again); false when unsupported. */
    default boolean setPlayerWeather(P player, Boolean storm) {
        return false;
    }

    // -- Fun commands. Native servers do not regenerate craters, so these explosions break no blocks. --

    /** Strikes lightning that hurts nothing and lights no fires; false when unsupported. */
    default boolean lightning(S source, String worldId, double x, double y, double z) {
        return false;
    }

    /** An explosion that hurts and knocks back but breaks no blocks and lights no fires; false when unsupported. */
    default boolean explode(S source, String worldId, double x, double y, double z, float power) {
        return false;
    }

    /**
     * Primed TNT lit by {@code owner} (null for none) whose explosion breaks no blocks; false when
     * unsupported, such as on a loader that does not tick Allium.
     */
    default boolean primeTnt(S source, String worldId, double x, double y, double z, int fuseTicks, P owner) {
        return false;
    }

    // -- Gameplay. Loaders override what their game version can do; the defaults mean "not here". --

    /** God mode (vanilla's invulnerable ability), or null when this loader cannot tell. */
    default Boolean god(P player) {
        return null;
    }

    default boolean setGod(P player, boolean on) {
        return false;
    }

    /** The vanilla ability speeds {walk, fly} (0.1 and 0.05 by default), or null when unsupported. */
    default float[] abilitySpeeds(P player) {
        return null;
    }

    default boolean setAbilitySpeed(P player, boolean fly, float value) {
        return false;
    }

    default boolean isFlying(P player) {
        return false;
    }

    default boolean extinguish(P player) {
        return false;
    }

    default boolean ignite(P player, int seconds) {
        return false;
    }

    /** Puts the held item on the head (the old helmet goes to the hand): its id, "" for an empty hand, null when unsupported. */
    default String wearHeldItem(P player) {
        return null;
    }

    /** Repairs the held item, or every item: the ids repaired (empty for none), or null when unsupported. */
    default List<String> repair(P player, boolean all) {
        return null;
    }

    /** Night vision, or null when this loader cannot tell. */
    default Boolean nightVision(P player) {
        return null;
    }

    default boolean setNightVision(P player, boolean on) {
        return false;
    }

    /** Whether the player is in mid-air: not on the ground, in water or flying. False when unknown. */
    default boolean airborne(P player) {
        return false;
    }

    /** Gives slow falling for {@code seconds}, without particles; false when unsupported. */
    default boolean giveSlowFall(P player, int seconds) {
        return false;
    }

    /**
     * The player's bed or charged respawn anchor as the game would respawn them there, without using
     * up a charge; null when there is none, it is blocked, or this loader cannot tell.
     */
    default Homes.Position respawnPoint(P player) {
        return null;
    }

    /** Whether {@link #respawnPoint} works on this loader and game version. */
    default boolean respawnPointsSupported() {
        return false;
    }

    /** Fills the frost overlay (as many freeze ticks as a player can take); false when unsupported. */
    default boolean freeze(P player) {
        return false;
    }

    /** Resets the time-since-rest statistic phantoms count from; false when unsupported. */
    default boolean resetRest(P player) {
        return false;
    }

    /** Sets the base scale attribute; false when unsupported or the game has none (before 1.20.5). */
    default boolean setScale(P player, double scale) {
        return false;
    }

    /**
     * Opens a menu for {@code viewer}: {@code enderchest} (of {@code owner}), {@code workbench}, {@code anvil},
     * {@code grindstone}, {@code stonecutter}, {@code loom}, {@code smithing}, {@code cartography} or
     * {@code disposal}. False when this loader cannot open it.
     */
    default boolean openMenu(P viewer, String kind, P owner) {
        return false;
    }

    default NativeEconomyBackend economyBackend(S source) {
        NativeEconomy local = new NativeEconomy(dataDirectory(source));
        NativeEconomyBackend external = EconomyCraftBridge.tryConnect(serverHandle(source), local);
        return external != null ? external : local;
    }
}
