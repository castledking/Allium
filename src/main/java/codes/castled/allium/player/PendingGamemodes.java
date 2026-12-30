package codes.castled.allium.player;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.TargetNotices;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.config.YamlFiles;
import codes.castled.allium.message.Messages;
import org.bukkit.GameMode;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Server-local, one-shot staff assignments. Only the joining player's region changes their mode. */
public final class PendingGamemodes implements Listener, AutoCloseable {
    private record Change(GameMode mode, String staff, boolean silent) {}

    private final PluginStart plugin;
    private final Path file;
    private final ThreadPoolExecutor writer;
    private final Map<UUID, Change> changes = new HashMap<>();
    private volatile boolean closed;

    public static @Nullable PendingGamemodes start(PluginStart plugin) {
        if (plugin.getDataFolder() == null || plugin.getScheduler() == null) return null;
        try {
            PendingGamemodes pending = new PendingGamemodes(plugin);
            plugin.getServer().getPluginManager().registerEvents(pending, PluginStart.bukkitPlugin(plugin));
            return pending;
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException failure) {
            plugin.getLogger().warning("Offline gamemodes unavailable. Could not load pending-gamemodes.yml ("
                    + failure.getMessage() + ").");
            return null;
        }
    }

    private PendingGamemodes(PluginStart plugin) throws IOException, InvalidConfigurationException {
        this.plugin = plugin;
        file = plugin.getDataFolder().toPath().resolve("pending-gamemodes.yml");
        if (!Files.notExists(file)) {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(file.toFile());
            for (String key : yaml.getKeys(false)) {
                GameMode mode = GameMode.valueOf(yaml.getString(key + ".mode", ""));
                changes.put(UUID.fromString(key), new Change(mode, yaml.getString(key + ".staff", "Console"),
                        yaml.getBoolean(key + ".silent")));
            }
        }
        writer = plugin.getScheduler().boundedPool("Allium-Gamemodes", 1, 256);
    }

    public synchronized boolean has(UUID player) {
        return !closed && changes.containsKey(player);
    }

    /**
     * The online check and publication share the join listener's lock. A join concurrent with an
     * offline lookup either sees this change or has already published the live target (null result).
     */
    public synchronized @Nullable CompletableFuture<Void> queueIfOffline(UUID id, String name, GameMode mode,
                                                                         String staff, boolean silent) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Gamemode queue closed"));
        Player byId = plugin.getServer().getPlayer(id);
        Player byName = plugin.getServer().getPlayerExact(name);
        if ((byId != null && byId.isOnline()) || (byName != null && byName.isOnline())) return null;
        Change change = new Change(mode, staff, silent);
        Change previous = changes.put(id, change);
        return save().whenComplete((ignored, failure) -> {
            if (failure != null) {
                synchronized (this) {
                    if (changes.get(id) == change) {
                        if (previous == null) changes.remove(id);
                        else changes.put(id, previous);
                    }
                }
            }
        });
    }

    /** A successful online command supersedes a pending change, including one cancelled on join. */
    public synchronized void clear(UUID id) {
        if (!closed && changes.remove(id) != null) save();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        Change change;
        synchronized (this) {
            change = changes.get(id);
        }
        if (change == null || closed || !player.isOnline()) return;
        // PlayerJoinEvent runs on the entity owner in Folia. Let CreativeManager reconcile at
        // LOWEST, then use the normal cancellable event for inventory swaps, armour and auditing.
        if (player.getGameMode() != change.mode()) player.setGameMode(change.mode());
        if (player.getGameMode() != change.mode()) {
            plugin.getLogger().warning("Could not apply " + change.staff() + "'s queued " + change.mode()
                    + " mode for " + player.getName() + ". Will retry on their next join.");
            return;
        }
        synchronized (this) {
            if (changes.get(id) != change) return;
            clear(id);
        }
        TargetNotices.sendDeferred(plugin, change.staff(), player, change.silent(), Messages.GAMEMODE_SELF,
                "{mode}", UtilitySupport.titleCase(change.mode().name()));
    }

    // Snapshot on the single writer. No player/region thread waits for a filesystem operation.
    private CompletableFuture<Void> save() {
        CompletableFuture<Void> saved = new CompletableFuture<>();
        try {
            writer.execute(() -> {
                try {
                    writeSnapshot();
                    saved.complete(null);
                } catch (IOException | RuntimeException failure) {
                    saved.completeExceptionally(failure);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException failure) {
            saved.completeExceptionally(failure);
        }
        return saved.whenComplete((ignored, failure) -> {
            if (failure != null) plugin.getLogger().severe("Failed to save " + file + " (" + failure + ").");
        });
    }

    private void writeSnapshot() throws IOException {
        Map<UUID, Change> snapshot;
        synchronized (this) {
            snapshot = Map.copyOf(changes);
        }
        YamlConfiguration yaml = new YamlConfiguration();
        snapshot.forEach((id, change) -> {
            yaml.set(id + ".mode", change.mode().name());
            yaml.set(id + ".staff", change.staff());
            yaml.set(id + ".silent", change.silent());
        });
        Files.createDirectories(file.getParent());
        YamlFiles.replace(file, yaml);
    }

    @Override
    public void close() {
        closed = true;
        HandlerList.unregisterAll(this);
        writer.shutdown();
        try {
            if (!writer.awaitTermination(5, TimeUnit.SECONDS)) {
                plugin.getLogger().warning("Gamemode queue still saving during shutdown.");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
