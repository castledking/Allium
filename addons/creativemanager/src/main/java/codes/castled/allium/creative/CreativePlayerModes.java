package codes.castled.allium.creative;

import codes.castled.allium.config.YamlFiles;
import org.bukkit.GameMode;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/** A sparse index of players whose last saved mode was Creative. */
public final class CreativePlayerModes implements Listener {
    public record Logout(UUID id, String name, long lastSeen) {}

    private final Map<UUID, Logout> creative = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private final Path file;
    private final Logger log;
    private final ThreadPoolExecutor writer;
    private final boolean writable;
    private boolean closed;

    CreativePlayerModes(Path file, Logger log, ThreadPoolExecutor writer) {
        this.file = file;
        this.log = log;
        this.writer = writer;
        writable = load();
    }

    public List<Logout> recentCreative(Set<UUID> excluded, int limit) {
        return creative.values().stream()
                .filter(logout -> !excluded.contains(logout.id()))
                .sorted(Comparator.comparingLong(Logout::lastSeen).reversed().thenComparing(Logout::id))
                .limit(limit)
                .toList();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (remember(event.getPlayer()) && writable) {
            try {
                writer.execute(this::flush);
            } catch (RejectedExecutionException pendingOrClosed) {
                // A pending write reads the latest index, and shutdown flushes it once more.
            }
        }
    }

    private boolean remember(Player player) {
        UUID id = player.getUniqueId();
        if (player.getGameMode() == GameMode.CREATIVE) {
            creative.put(id, new Logout(id, player.getName(), System.currentTimeMillis()));
        } else if (creative.remove(id) == null) {
            return false;
        }
        dirty.set(true);
        return true;
    }

    synchronized void close(Collection<? extends Player> online) {
        HandlerList.unregisterAll(this);
        // Bukkit may disable plugins before disconnecting players during a clean shutdown.
        online.forEach(this::remember);
        flush();
        closed = true;
        writer.shutdown();
    }

    private boolean load() {
        if (Files.notExists(file)) return true;
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file.toFile());
            for (String key : yaml.getKeys(false)) {
                String name = yaml.getString(key + ".name");
                if (name == null || name.isBlank()) continue;
                try {
                    UUID id = UUID.fromString(key);
                    creative.put(id, new Logout(id, name, yaml.getLong(key + ".last-seen")));
                } catch (IllegalArgumentException malformedId) {
                    log.warning("Skipping invalid player UUID in " + file.getFileName() + ": " + key);
                }
            }
            return true;
        } catch (IOException | InvalidConfigurationException failed) {
            log.warning("Could not load " + file + ": " + failed.getMessage());
            return false;
        }
    }

    private synchronized void flush() {
        if (closed || !writable || !dirty.getAndSet(false)) return;
        YamlConfiguration yaml = new YamlConfiguration();
        for (Logout logout : creative.values()) {
            String key = logout.id().toString();
            yaml.set(key + ".name", logout.name());
            yaml.set(key + ".last-seen", logout.lastSeen());
        }
        try {
            Files.createDirectories(file.getParent());
            YamlFiles.replace(file, yaml);
        } catch (IOException failed) {
            dirty.set(true);
            log.warning("Could not save " + file + ": " + failed.getMessage());
        }
    }
}
