package codes.castled.allium.brigadier;

import codes.castled.allium.portable.EconomyCraftBridge;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeEconomyBackend;
import codes.castled.allium.portable.NativeRtp;
import codes.castled.allium.portable.NativeText;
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

    P playerOrNull(S source);

    UUID id(P player);

    String name(P player);

    Collection<P> onlinePlayers(S source);

    Homes.Position positionOf(P player);

    Homes.Position defaultSpawn(S source);

    boolean teleport(S source, P player, Homes.Position destination);

    void reply(S source, String message);

    void send(P player, String message);

    void broadcast(S source, String message);

    void heal(P player);

    void feed(P player);

    boolean toggleFly(P player);

    boolean setGameMode(P player, String mode);

    int seaLevel(P player);

    int ping(P player);

    boolean setTime(S source, long ticks);

    boolean setWeather(S source, String mode);

    void clearInventory(P player);

    String heldItemId(P player);

    int heldItemCount(P player);

    int consumeHeldItem(P player);

    Map<String, Integer> consumeSellableItems(P player, Predicate<String> sellable);

    Object serverHandle(S source);

    int maxPlayers(S source);

    String serverName(S source);

    void kick(P player, String reason);

    boolean isGamemasterPlayer(P player);

    default NativeConfig config(S source) {
        return new NativeConfig(dataDirectory(source));
    }

    default void reloadConfig(S source) {
        config(source).reload();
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

    /** A command source acting as the player with their own permissions, or null when unsupported. */
    default S sourceOf(P player) {
        return null;
    }

    /** Sends a localized message and plays its sound, if it has one. */
    default void tell(P player, NativeConfig.Message message) {
        if (message == null) return;
        if (message.text != null && !message.text.isEmpty()) send(player, message.text);
        if (message.sound != null) playSound(player, message.sound, message.volume, message.pitch);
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

    /** The block the player looks at within {@code range} blocks, as {x, y, z}; null for none. */
    default int[] targetBlock(P player, int range) {
        return null;
    }

    /** Shows the player alone a highlighted block at {@code (x, y, z)} of their world, as a hint. */
    default void showMarker(P player, int x, int y, int z) {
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
