package codes.castled.allium.afk;

import java.util.Locale;

/** The idle clock and AFK transition for a single connected player. */
public final class AfkPresence {
    private long lastActivity;
    private long afkSince;
    private String reason;
    private long actionStamp = Long.MIN_VALUE;

    public AfkPresence(long joined) {
        lastActivity = joined;
    }

    public synchronized boolean isAfk() {
        return reason != null;
    }

    public synchronized String reason() {
        return reason;
    }

    public synchronized boolean enter(long now, String message) {
        if (reason != null) return false;
        reason = message == null ? "" : message.trim();
        afkSince = now;
        return true;
    }

    /** Records activity and returns true if the player has just left AFK. */
    public synchronized boolean active(long now) {
        lastActivity = now;
        boolean wasAfk = reason != null;
        reason = null;
        return wasAfk;
    }

    public synchronized long idleFor(long now) {
        return now - lastActivity;
    }

    public synchronized long awayFor(long now) {
        return reason == null ? 0 : now - afkSince;
    }

    /** Uses the server's last-action timestamp as an opaque marker. */
    public synchronized boolean observeAction(long now, long stamp) {
        if (stamp == actionStamp) return false;
        boolean hadSample = actionStamp != Long.MIN_VALUE;
        actionStamp = stamp;
        return hadSample && active(now);
    }

    /** The action that ran /afk belongs to that transition, not to subsequent activity. */
    public synchronized void seedAction(long stamp) {
        actionStamp = stamp;
    }

    public static boolean isToggleCommand(String command) {
        if (command == null) return false;
        String label = command.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        return "/afk".equals(label) || "/away".equals(label) || "/allium:afk".equals(label) || "/allium:away".equals(label);
    }
}
