package codes.castled.allium.hide;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * {@code /core debug hide}: tells the console about each command Hide cannot find a permission for,
 * with the {@code /core hide fix} that names one, and about every command Hide refuses and why. A
 * command is reported once until Hide's settings change (a reload or a fix).
 */
final class HideDebug {

    private static final int MAX_REPORTED = 1024;

    private final BooleanSupplier on;
    private final Consumer<String> line;
    private final Set<String> reported = ConcurrentHashMap.newKeySet();
    private volatile Object reportedFor;

    HideDebug(BooleanSupplier on, Consumer<String> line) {
        this.on = on;
        this.line = line;
    }

    boolean on() {
        return on.getAsBoolean();
    }

    /**
     * {@code player} ran a command that {@code decision} found no permission for. {@code settings}
     * is Hide's current settings: a new one forgets what was reported.
     */
    void unnamed(Object settings, String player, HidePermissionResolver.Decision decision, String owner) {
        if (!on() || decision == null || decision.source() == HidePermissionResolver.Source.ALLIUM
                || decision.permission() != null && !decision.permission().isBlank()) return;
        if (reportedFor != settings) {
            reported.clear();
            reportedFor = settings;
        }
        String label = decision.label();
        if (label == null || label.isBlank() || reported.size() >= MAX_REPORTED || !reported.add(label)) return;
        line.accept(unnamedLine(player, decision, owner));
    }

    static String unnamedLine(String player, HidePermissionResolver.Decision decision, String owner) {
        String label = decision.label();
        String from = owner == null || owner.isBlank() ? "" : " (" + owner + ")";
        String what = decision.source() == HidePermissionResolver.Source.UNKNOWN
                ? "names no permission Allium can find, so Hide cannot hide it by permission and leaves the check to the command"
                : "checks who may use it (" + source(decision.source()) + ") but names no permission, so Hide groups and /help cannot show one";
        return "/" + label + from + " " + what + "; " + player + " ran it. If it has a permission, tell Hide: /core hide fix "
                + label + " <permission>";
    }

    /** Hide refused {@code line} for {@code player}; {@code why} says which rule or check. */
    void refused(String player, String line, String why) {
        if (on()) this.line.accept("Refused /" + line + " for " + player + ": " + why + ".");
    }

    static String deniedBy(HidePermissionResolver.Decision decision) {
        String permission = decision.permission();
        if (permission == null || permission.isBlank()) return "the command's own check said no (" + source(decision.source()) + ")";
        return "no " + permission + " (" + source(decision.source()) + ")";
    }

    private static String source(HidePermissionResolver.Source source) {
        return source.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
