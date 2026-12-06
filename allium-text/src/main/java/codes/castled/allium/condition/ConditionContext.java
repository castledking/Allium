package codes.castled.allium.condition;

/**
 * The facts a {@link Condition} reads, supplied by each platform. A condition is about one player,
 * the subject: the owner of a nametag row or scoreboard, the reader of a broadcast. Relational checks
 * ({@code viewer:permission:...}) read the player looking at it instead; without a separate viewer,
 * the viewer is the subject.
 */
public interface ConditionContext {

    /** Whose facts a check reads. */
    enum Side { SUBJECT, VIEWER }

    boolean permission(Side side, String node);

    /** The world's name, or null when it is not known. */
    String world(Side side);

    /** {@code survival}, {@code creative}, {@code adventure} or {@code spectator}; null when not known. */
    String gameMode(Side side);

    boolean afk(Side side);

    boolean vanished(Side side);

    /** Whether the player stands in the region with this id. False without a region plugin. */
    default boolean inRegion(Side side, String region) {
        return false;
    }

    /**
     * {@code text} with its {@code %placeholders%} filled in for that side. Relational placeholders
     * ({@code %rel_...%}) take both players.
     */
    String placeholders(Side side, String text);

    /**
     * A check this context adds, such as Menus' {@code data:key=value}. Null when it does not know
     * {@code name}; the check is then false.
     */
    default Boolean custom(Side side, String name, String argument) {
        return null;
    }
}
