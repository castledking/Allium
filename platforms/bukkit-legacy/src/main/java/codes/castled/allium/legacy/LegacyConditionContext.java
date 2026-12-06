package codes.castled.allium.legacy;

import codes.castled.allium.condition.ConditionContext;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.function.Predicate;

/**
 * A condition's facts on Legacy: permissions, world, game mode, and Allium's AFK and vanish. Legacy
 * has no regions or PlaceholderAPI, so region checks read as false and placeholders other than
 * {@code %player_name%} stay as written.
 */
final class LegacyConditionContext implements ConditionContext {

    private final Player player;
    private final Predicate<Player> vanished;
    private final Predicate<Player> afk;

    LegacyConditionContext(Player player, Predicate<Player> vanished, Predicate<Player> afk) {
        this.player = player;
        this.vanished = vanished;
        this.afk = afk;
    }

    @Override
    public boolean permission(Side side, String node) {
        return player.hasPermission(node);
    }

    @Override
    public String world(Side side) {
        World world = player.getWorld();
        return world == null ? null : world.getName();
    }

    @Override
    public String gameMode(Side side) {
        GameMode mode = player.getGameMode();
        return mode == null ? null : mode.name().toLowerCase(Locale.ROOT);
    }

    @Override
    public boolean afk(Side side) {
        return afk.test(player);
    }

    @Override
    public boolean vanished(Side side) {
        return vanished.test(player);
    }

    @Override
    public String placeholders(Side side, String text) {
        return text.replace("%player_name%", player.getName());
    }
}
