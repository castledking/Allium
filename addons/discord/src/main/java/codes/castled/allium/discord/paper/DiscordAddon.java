package codes.castled.allium.discord.paper;

import codes.castled.allium.api.AddonConnection;
import codes.castled.allium.api.AlliumAddon;
import codes.castled.allium.chat.ChatService;
import codes.castled.allium.chatshare.ChatHost;
import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.discord.bridge.DiscordService;
import codes.castled.allium.naming.PlayerNameVisibility;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/** Only the global scheduler performs lookups. Each player's state is read on their owning region. */
public final class DiscordAddon extends AlliumAddon implements ChatHost {
    private AddonConnection connection;
    private AutoCloseable service;

    @Override protected void onAddonEnable(AddonConnection connection) {
        this.connection = connection;
        String version = codes.castled.allium.item.library.ServerVersion.parse(Bukkit.getBukkitVersion()).toString();
        service = DiscordService.open(getDataFolder().toPath(), this, getLogger()::info, version);
    }

    @Override protected void onAddonDisable() {
        if (service == null) return;
        try { service.close(); }
        catch (Exception failure) { getLogger().warning("Discord shutdown failed (" + failure.getClass().getSimpleName() + ")."); }
        service = null;
    }

    private <T> CompletableFuture<T> global(Supplier<T> task) {
        return CompletableFuture.supplyAsync(task, connection.scheduler()::runOnServer);
    }

    private <T> CompletableFuture<T> read(Player player, Function<Player, T> operation) {
        if (player == null) return CompletableFuture.completedFuture(null);
        CompletableFuture<T> result = new CompletableFuture<>();
        connection.runForEntity(player, () -> {
            try {
                result.complete(player.isOnline() && !PlayerNameVisibility.isVanished(player) ? operation.apply(player) : null);
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        }, () -> result.complete(null), 0);
        return result;
    }

    @Override public CompletableFuture<Map<String, Integer>> players() {
        return global(() -> Bukkit.getOnlinePlayers().stream()
                .map(player -> read(player, p -> Map.entry(p.getName(), Math.max(0, p.getPing())))).toList())
                .thenCompose(entries -> CompletableFuture.allOf(entries.toArray(CompletableFuture[]::new))
                        .thenApply(done -> {
                            Map<String, Integer> players = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                            for (var entry : entries) {
                                var value = entry.join();
                                if (value != null) players.put(value.getKey(), value.getValue());
                            }
                            return players;
                        }));
    }

    @Override public CompletableFuture<String> onlineName(UUID id) {
        return global(() -> Bukkit.getPlayer(id)).thenCompose(player -> read(player, Player::getName));
    }

    @Override public CompletableFuture<ChatShare> snapshot(UUID id, String type) {
        return global(() -> Bukkit.getPlayer(id)).thenCompose(player -> read(player, p -> ChatService.snapshot(p, type)));
    }

    @Override public CompletableFuture<UUID> challenge(String name, String prompt) {
        return global(() -> Bukkit.getPlayerExact(name)).thenCompose(player -> read(player, p -> {
            p.sendMessage(prompt);
            return p.getUniqueId();
        }));
    }

    @Override public void broadcast(String plainText) {
        connection.scheduler().runOnServer(() -> Bukkit.getOnlinePlayers().forEach(player ->
                connection.runForEntity(player, () -> {
                    if (player.isOnline()) player.sendMessage(plainText);
                }, null, 0)));
    }
}
