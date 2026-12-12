package codes.castled.allium.voting.paper;

import codes.castled.allium.api.AddonConnection;
import codes.castled.allium.text.InteractiveText;
import codes.castled.allium.voting.VotePlatform;
import codes.castled.allium.voting.VoteSettings;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The voting service's view of a Paper (or Spigot, Folia) server. */
final class PaperVotePlatform implements VotePlatform {
    private final VotingAddon addon;
    private final AddonConnection allium;
    /** Online players by lowercase name, kept by the join and quit listener so any thread can read it. */
    final Map<String, VotePlatform.Voter> online = new ConcurrentHashMap<>();
    private final Method cachedOffline;
    private final Method placeholderApi;

    PaperVotePlatform(VotingAddon addon, AddonConnection allium) {
        this.addon = addon;
        this.allium = allium;
        Method cached = null;
        try {
            cached = Bukkit.class.getMethod("getOfflinePlayerIfCached", String.class);
        } catch (NoSuchMethodException spigot) {
            // Spigot has no thread-safe cache lookup; voters who never joined stay name-only until they do.
        }
        cachedOffline = cached;
        Method papi = null;
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            try {
                papi = Class.forName("me.clip.placeholderapi.PlaceholderAPI").getMethod("setPlaceholders", OfflinePlayer.class, String.class);
            } catch (ReflectiveOperationException absent) {
                papi = null;
            }
        }
        placeholderApi = papi;
        for (Player player : Bukkit.getOnlinePlayers()) joined(player);
    }

    void joined(Player player) {
        online.put(player.getName().toLowerCase(Locale.ROOT), new VotePlatform.Voter(player.getUniqueId(), player.getName()));
    }

    void quit(Player player) {
        online.remove(player.getName().toLowerCase(Locale.ROOT));
    }

    @Override
    public void info(String message) {
        addon.getLogger().info(message);
    }

    @Override
    public void warn(String message) {
        addon.getLogger().warning(message);
    }

    @Override
    public Path dataFolder() {
        return addon.getDataFolder().toPath();
    }

    @Override
    public InputStream resource(String path) {
        return addon.getResource(path);
    }

    @Override
    public VoteSettings readYaml(Path file) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        // Service names are often domains. Preserve dots in those keys.
        yaml.options().pathSeparator('/');
        try {
            yaml.load(file.toFile());
        } catch (InvalidConfigurationException broken) {
            throw new IOException(file.getFileName() + " is not valid YAML: " + broken.getMessage(), broken);
        }
        return new VoteSettings(tree(yaml));
    }

    private static Map<String, Object> tree(ConfigurationSection section) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            Object value = section.get(key);
            out.put(key, value instanceof ConfigurationSection child ? tree(child) : value);
        }
        return out;
    }

    @Override
    public void onServer(Runnable task) {
        if (allium.scheduler().isServerThread()) task.run();
        else allium.scheduler().runOnServer(task);
    }

    @Override
    public void console(String command) {
        try {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
        } catch (RuntimeException failed) {
            warn("A vote reward command failed: /" + command + " (" + failed + ")");
        }
    }

    @Override
    public void asPlayer(UUID id, String command) {
        Player player = Bukkit.getPlayer(id);
        if (player != null) allium.runForEntity(player, () -> player.performCommand(command), null, 0);
    }

    @Override
    public void message(UUID id, String text) {
        Player player = Bukkit.getPlayer(id);
        if (player != null) player.spigot().sendMessage(InteractiveText.components(text));
    }

    @Override
    public void broadcast(String text) {
        var components = InteractiveText.components(text);
        for (Player player : Bukkit.getOnlinePlayers()) player.spigot().sendMessage(components);
        Bukkit.getConsoleSender().sendMessage(allium.text().legacy(text));
    }

    @Override
    public void sound(UUID id, String sound) {
        Player player = Bukkit.getPlayer(id);
        if (player == null) return;
        String key = sound.trim().toLowerCase(Locale.ROOT);
        allium.runForEntity(player, () -> player.playSound(player.getLocation(), key, 1f, 1f), null, 0);
    }

    @Override
    public VotePlatform.Voter online(String name) {
        return online.get(name.toLowerCase(Locale.ROOT));
    }

    @Override
    public boolean isOnline(UUID id) {
        Player player = Bukkit.getPlayer(id);
        return player != null && player.isOnline();
    }

    @Override
    public VotePlatform.Voter known(String name) {
        VotePlatform.Voter now = online(name);
        if (now != null) return now;
        if (cachedOffline != null) {
            try {
                Object cached = cachedOffline.invoke(null, name);
                if (cached instanceof OfflinePlayer player && player.getName() != null) {
                    return new VotePlatform.Voter(player.getUniqueId(), player.getName());
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Fall through to name-only.
            }
        }
        return null;
    }

    @Override
    public String placeholders(UUID id, String text) {
        if (placeholderApi == null || id == null || text.indexOf('%') < 0) return text;
        try {
            return (String) placeholderApi.invoke(null, Bukkit.getOfflinePlayer(id), text);
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return text;
        }
    }
}
