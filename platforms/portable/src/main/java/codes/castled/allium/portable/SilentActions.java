package codes.castled.allium.portable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The {@code -s} flag and {@code verbose-receive-messages}, shared by every platform.
 *
 * <p>When staff act on another player ({@code /feed Steve}), that player is told. With
 * {@code verbose-receive-messages: true} the message also names the staff member. Adding
 * {@code -s} (permission {@value #PERMISSION}) tells the player nothing, unless they hold
 * {@value #BYPASS}, in which case they are told who did it. The staff member's own feedback never
 * changes.
 *
 * <p>Only the commands in {@link #COMMANDS} take the flag, so free text elsewhere is never
 * reinterpreted. A named message has its plain message's key plus {@value #NAMED_SUFFIX}, with
 * {@code {staff}} for the staff member's name.
 */
public final class SilentActions {

    public static final String FLAG = "-s";
    public static final String PERMISSION = "allium.silent";
    public static final String BYPASS = "allium.silent.bypass";
    public static final String CONFIG_KEY = "verbose-receive-messages";
    public static final String NAMED_SUFFIX = "-by";
    public static final String STAFF = "{staff}";

    /** Canonical command names that take {@code -s}. */
    public static final Set<String> COMMANDS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "feed", "heal", "fly", "god", "gamemode", "speed", "ext", "nv", "smite", "glow", "spectatorglow",
            "clearinventory", "ice", "rest", "burn", "freeze", "anvil", "back", "dye")));

    /** What the target of an action is told. */
    public enum Notice {
        /** Nothing: a silent action. */
        NONE,
        /** The usual message, without the staff member's name. */
        PLAIN,
        /** The message that names the staff member. */
        NAMED
    }

    /** Arguments with every {@code -s} removed, and whether there was one. */
    public static final class Parsed {
        private final String[] args;
        private final boolean silent;

        Parsed(String[] args, boolean silent) {
            this.args = args;
            this.silent = silent;
        }

        public String[] args() {
            return args;
        }

        public boolean silent() {
            return silent;
        }
    }

    private SilentActions() {}

    public static boolean accepts(String command) {
        return command != null && COMMANDS.contains(command.toLowerCase(Locale.ROOT));
    }

    public static boolean isFlag(String token) {
        return FLAG.equalsIgnoreCase(token);
    }

    /** Freeze accepts a free-text reason, so only a trailing flag is reserved. */
    public static Parsed strip(String command, String[] args) {
        if (!"freeze".equals(command) || args == null) return strip(args);
        int length = args.length;
        return length > 0 && isFlag(args[length - 1])
                ? new Parsed(Arrays.copyOf(args, length - 1), true)
                : new Parsed(args, false);
    }

    /** Removes each {@code -s} token, wherever it is. */
    public static Parsed strip(String[] args) {
        if (args == null) return new Parsed(new String[0], false);
        List<String> kept = new ArrayList<String>(args.length);
        boolean silent = false;
        for (String arg : args) {
            if (isFlag(arg)) {
                silent = true;
            } else {
                kept.add(arg);
            }
        }
        return silent ? new Parsed(kept.toArray(new String[0]), true) : new Parsed(args, false);
    }

    /**
     * Removes each complete {@code -s} token for tab completion, keeping the word being typed
     * (the last one) even when it is {@code -s}, so completing it still works.
     */
    public static String[] stripForCompletion(String[] args) {
        if (args == null || args.length == 0) return args;
        List<String> kept = new ArrayList<String>(args.length);
        for (int i = 0; i < args.length; i++) {
            if (i < args.length - 1 && isFlag(args[i])) continue;
            kept.add(args[i]);
        }
        return kept.size() == args.length ? args : kept.toArray(new String[0]);
    }

    /** Whether to suggest {@code -s} for the word being typed. */
    public static boolean suggest(String typed, boolean permitted) {
        return permitted && typed != null && typed.startsWith("-") && FLAG.startsWith(typed.toLowerCase(Locale.ROOT));
    }

    /**
     * What a player is told about an action.
     *
     * @param self         the player acted on themselves
     * @param silent       the command carried {@code -s}
     * @param targetBypass the player holds {@value #BYPASS}
     * @param verbose      {@code verbose-receive-messages} is on
     */
    public static Notice notice(boolean self, boolean silent, boolean targetBypass, boolean verbose) {
        if (self) return Notice.PLAIN;
        if (silent) return targetBypass ? Notice.NAMED : Notice.NONE;
        return verbose ? Notice.NAMED : Notice.PLAIN;
    }

    public static String namedKey(String key) {
        return key + NAMED_SUFFIX;
    }

    /** {@code replacements} followed by {@code {staff}}. */
    public static String[] withStaff(String staff, String... replacements) {
        String[] out = Arrays.copyOf(replacements == null ? new String[0] : replacements,
                (replacements == null ? 0 : replacements.length) + 2);
        out[out.length - 2] = STAFF;
        out[out.length - 1] = staff == null ? "Console" : staff;
        return out;
    }
}
