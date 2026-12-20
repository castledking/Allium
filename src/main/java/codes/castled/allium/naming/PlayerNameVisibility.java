package codes.castled.allium.naming;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.metadata.MetadataValue;

import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** Request-time visibility for online targets, shared by online and known-name suggestions. */
public final class PlayerNameVisibility {

    private static volatile Predicate<Player> vanishPredicate = player -> false;
    private static volatile BiConsumer<Player, Player> visibilitySync = (viewer, target) -> {};
    private static volatile BiPredicate<Player, Player> seeVanishedCheck = null;

    private PlayerNameVisibility() {
    }

    public static void setVanishHooks(
            Predicate<Player> vanishCheck,
            BiConsumer<Player, Player> syncViewerTarget
    ) {
        setVanishHooks(vanishCheck, syncViewerTarget, null);
    }

    /**
     * @param canSeeVanished whether a viewer may see a vanished target, with vanish levels;
     *                       null keeps the plain {@code allium.vanish.see} check
     */
    public static void setVanishHooks(
            Predicate<Player> vanishCheck,
            BiConsumer<Player, Player> syncViewerTarget,
            BiPredicate<Player, Player> canSeeVanished
    ) {
        vanishPredicate = vanishCheck == null ? (player -> false) : vanishCheck;
        visibilitySync = syncViewerTarget == null ? ((viewer, target) -> {}) : syncViewerTarget;
        seeVanishedCheck = canSeeVanished;
    }

    /** Whether {@code viewer} may see {@code target} while vanished (levels included when hooked). */
    public static boolean canSeeVanished(Player viewer, Player target) {
        BiPredicate<Player, Player> hook = seeVanishedCheck;
        if (hook != null) {
            return hook.test(viewer, target);
        }
        return viewer == target || viewer.hasPermission("allium.vanish.see") || !isVanished(target);
    }

    public static boolean isVanished(Player target) {
        if (target == null) {
            return false;
        }
        if (vanishPredicate.test(target)) {
            return true;
        }
        var values = target.getMetadata("vanished");
        if (values != null) {
            for (MetadataValue value : values) {
                if (value != null && value.asBoolean()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Evaluates whether {@code sender} can see {@code target} in tab completions and player lists.
     */
    public static boolean canSee(CommandSender sender, Player target) {
        if (!(sender instanceof Player viewer)) {
            return true;
        }
        if (viewer == target) {
            return true;
        }
        visibilitySync.accept(viewer, target);
        if (!viewer.canSee(target)) {
            return false;
        }
        return canSeeVanished(viewer, target);
    }

    /**
     * Evaluates whether {@code sender} can target {@code target} in command execution without
     * revealing a vanished player to senders lacking {@code allium.vanish.see}.
     */
    public static boolean canSeeTarget(CommandSender sender, Player target) {
        if (target == null) {
            return false;
        }
        if (!(sender instanceof Player viewer) || viewer == target) {
            return true;
        }
        return canSeeVanished(viewer, target);
    }
}
