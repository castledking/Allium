package codes.castled.allium.voting.paper;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * A vote Allium counted (not a list's retry), fired on the server thread after its rewards ran or
 * were kept for the player's next login.
 */
public final class AlliumVoteEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final String service;
    private final String siteId;
    private final UUID playerId;
    private final String playerName;
    private final int total;

    AlliumVoteEvent(String service, @Nullable String siteId, @Nullable UUID playerId, String playerName, int total) {
        this.service = service;
        this.siteId = siteId;
        this.playerId = playerId;
        this.playerName = playerName;
        this.total = total;
    }

    /** The service name the list sent. */
    public String getService() {
        return service;
    }

    /** The site's name in sites.yml, or null when unknown services are accepted. */
    public @Nullable String getSiteId() {
        return siteId;
    }

    /** Null for a name that has never joined. */
    public @Nullable UUID getPlayerId() {
        return playerId;
    }

    public String getPlayerName() {
        return playerName;
    }

    /** The player's all-time total including this vote. */
    public int getTotal() {
        return total;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
