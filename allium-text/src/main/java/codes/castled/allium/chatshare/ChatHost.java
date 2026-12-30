package codes.castled.allium.chatshare;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** The Discord bridge only receives public player status and authorized, owner-thread snapshots. */
public interface ChatHost {
    CompletableFuture<Map<String, Integer>> players();
    CompletableFuture<String> onlineName(UUID player);
    CompletableFuture<ChatShare> snapshot(UUID player, String type);
    CompletableFuture<UUID> challenge(String player, String prompt);
    void broadcast(String plainText);
}
