package codes.castled.allium.api;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Allium's conditions, so an addon's {@code when} settings read like Allium's own:
 * {@code permission:<node>}, {@code world:<a>,<b>}, {@code gamemode:<mode>}, {@code region:<id>},
 * {@code afk}, {@code vanished}, placeholder comparisons ({@code %vault_eco_balance% >= 1000},
 * {@code %player_name% == Steve}, {@code %player_name% =~ "^S"}), {@code viewer:} checks, and
 * {@code !}/{@code &&}/{@code ||} with parentheses. Added in API 1.11.
 */
public interface AddonConditions {

    /** A condition read from text. Test it on the subject's owning thread. */
    interface PlayerCondition {

        /** The condition as written. */
        String source();

        /** Whether the answer can differ between viewers: it reads {@code viewer:} or a relational placeholder. */
        boolean relational();

        default boolean test(Player subject) {
            return test(subject, null);
        }

        /** Whether {@code subject} matches, with {@code viewer:} checks reading {@code viewer} (the subject when null). */
        boolean test(Player subject, @Nullable Player viewer);
    }

    /** A check the addon adds, written {@code name:argument}. */
    @FunctionalInterface
    interface Check {
        boolean test(Player player, String argument);

        /**
         * Refuses, when the condition is read, an argument the check cannot use.
         *
         * @throws IllegalArgumentException saying what is wrong with it
         */
        default void validate(String argument) {
        }
    }

    /**
     * Reads {@code source}; blank is always true.
     *
     * @param checks the addon's own checks by lower-case name; Allium's own names come first
     * @throws IllegalArgumentException naming the mistake and its column
     */
    PlayerCondition parse(String source, Map<String, Check> checks);

    default PlayerCondition parse(String source) {
        return parse(source, Map.of());
    }
}
