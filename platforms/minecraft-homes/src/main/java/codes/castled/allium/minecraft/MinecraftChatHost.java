package codes.castled.allium.minecraft;

import codes.castled.allium.chatshare.ChatHost;
import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.portable.NativeModeration;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** All requests from Discord are marshalled to the game thread. */
final class MinecraftChatHost implements ChatHost {
    private final MinecraftServer server;
    private final NativeModeration.SessionState moderation;

    MinecraftChatHost(MinecraftServer server, NativeModeration.SessionState moderation) {
        this.server = server;
        this.moderation = moderation;
    }

    private <T> CompletableFuture<T> submit(Supplier<T> task) {
        return CompletableFuture.supplyAsync(task, server::execute);
    }

    private boolean visible(ServerPlayer player) {
        return player != null && !moderation.isVanished(player.getUUID());
    }

    @Override public CompletableFuture<Map<String, Integer>> players() {
        return submit(() -> {
            Map<String, Integer> online = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (var player : server.getPlayerList().getPlayers()) {
                if (visible(player)) online.put(player.getScoreboardName(), Math.max(0, MinecraftNativePlatform.current().ping(player)));
            }
            return online;
        });
    }

    @Override public CompletableFuture<String> onlineName(UUID id) {
        return submit(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            return visible(player) ? player.getScoreboardName() : null;
        });
    }

    @Override public CompletableFuture<ChatShare> snapshot(UUID id, String type) {
        return submit(() -> MinecraftNativePlatform.snapshot(server.getPlayerList().getPlayer(id), type));
    }

    @Override public CompletableFuture<UUID> challenge(String name, String prompt) {
        return submit(() -> {
            ServerPlayer player = server.getPlayerList().getPlayerByName(name);
            if (!visible(player)) return null;
            player.sendSystemMessage(Component.literal(prompt));
            return player.getUUID();
        });
    }

    @Override public void broadcast(String plainText) {
        server.execute(() -> {
            Component line = Component.literal(plainText);
            for (var player : server.getPlayerList().getPlayers()) player.sendSystemMessage(line);
        });
    }
}
