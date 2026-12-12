package codes.castled.allium.voting;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.UUID;

/**
 * What the voting service needs from the server it runs on. Paper and the Fabric/NeoForge mods each
 * implement it; the service itself never touches a platform type.
 *
 * <p>Methods that touch players or run commands are called on the server thread (the service hops
 * there with {@link #onServer}). {@link #known}, {@link #readYaml}, {@link #info} and {@link #warn}
 * may be called from any thread.
 */
public interface VotePlatform {
    /** A player the server knows: their UUID and the name as they last used it. */
    record Voter(UUID id, String name) {
    }

    void info(String message);

    void warn(String message);

    /** {@code plugins/Allium/addons/Voting}. */
    Path dataFolder();

    /** A bundled default, such as {@code voting/config.yml}; null when missing. */
    InputStream resource(String path);

    /** Parses a YAML file into nested maps. */
    VoteSettings readYaml(Path file) throws IOException;

    /** Runs {@code task} on the server thread (now, if already there). */
    void onServer(Runnable task);

    /** Runs a command as the console. */
    void console(String command);

    /** Runs a command as the player, if online. */
    void asPlayer(UUID player, String command);

    /** Sends Allium-formatted text to the player, if online. {@code <click:open_url:...>} tags make links. */
    void message(UUID player, String text);

    /** Sends Allium-formatted text to everyone online and the console. */
    void broadcast(String text);

    /** Plays a sound key such as {@code entity.player.levelup} to the player, if online. */
    void sound(UUID player, String sound);

    /** The online player with this name (any case), or null. */
    Voter online(String name);

    boolean isOnline(UUID player);

    /** A player who has joined before (online or in the server's name cache), or null. Any thread. */
    Voter known(String name);

    /** Fills another plugin's placeholders for the player (PlaceholderAPI on Paper); unchanged by default. */
    default String placeholders(UUID player, String text) {
        return text;
    }
}
