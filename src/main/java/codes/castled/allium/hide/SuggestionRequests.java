package codes.castled.allium.hide;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Correlates suggestions across the client and server sides of one connection. */
final class SuggestionRequests {

    record Request(int serverId, int clientId, String input) {}

    // The Java client starts its counter at zero again after a reply. Use a separate range on
    // the server side so a late reply can never be assigned to the client's next use of that ID.
    private static final AtomicInteger NEXT_SERVER_ID = new AtomicInteger(-2);
    private final ConcurrentHashMap<UUID, Request> latest = new ConcurrentHashMap<>();

    Request forward(UUID player, int clientId, String input) {
        int serverId = NEXT_SERVER_ID.getAndUpdate(id -> id == Integer.MIN_VALUE ? -2 : id - 1);
        var request = new Request(serverId, clientId, input);
        latest.put(player, request);
        return request;
    }

    static boolean isForwarded(int id) {
        return id < -1;
    }

    Request take(UUID player, int serverId) {
        Request request = latest.get(player);
        // The client only waits for its newest request. Paper can skip empty or superseded
        // requests entirely, so tracking them until a reply arrives would leave stale state.
        return request != null && request.serverId() == serverId && latest.remove(player, request)
                ? request : null;
    }

    void forget(UUID player) {
        latest.remove(player);
    }

    void clear() {
        latest.clear();
    }
}
