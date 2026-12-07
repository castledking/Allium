package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.naming.PlayerNameVisibility;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Locale;

/**
 * The diagnostic answers behind {@code /core perm}, {@code placeholder}, {@code status},
 * {@code commands} and {@code dump}, and {@code /checkperm}, {@code /checkcommand} and
 * {@code /checkplaceholder}. Each takes the arguments after its own name; {@code invalid} shows the
 * usage when they do not fit.
 */
public final class CoreDiagnostics {

    private CoreDiagnostics() {
    }

    /** {@code [player] <permission>}; a permission starting with {@code /} checks that command instead. */
    public static void perm(PluginStart plugin, CommandSender sender, String[] args, Runnable invalid) {
        if (args.length == 0 || args.length > 2) {
            invalid.run();
            return;
        }
        String asked = args[args.length - 1];
        Player target = target(plugin, sender, args.length == 2 ? args[0] : null, invalid);
        if (target == null) return;
        if (asked.startsWith("/")) CommandCheck.run(plugin, sender, target, asked);
        else PermissionCheck.run(plugin, sender, target, asked);
    }

    /** {@code [player] <command>}; the console may leave out the player to see the command alone. */
    public static void command(PluginStart plugin, CommandSender sender, String[] args, Runnable invalid) {
        if (args.length == 0 || args.length > 2) {
            invalid.run();
            return;
        }
        if (args.length == 1 && !(sender instanceof Player)) {
            CommandCheck.run(plugin, sender, null, args[0]);
            return;
        }
        Player target = target(plugin, sender, args.length == 2 ? args[0] : null, invalid);
        if (target != null) CommandCheck.run(plugin, sender, target, args[args.length - 1]);
    }

    /** {@code list}, or {@code [player] <text>}: the player when the first word names one online, else the sender. */
    public static void placeholder(PluginStart plugin, CommandSender sender, String[] args, Runnable invalid) {
        if (args.length == 0) {
            invalid.run();
            return;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
            PlaceholderCheck.list(plugin, sender);
            return;
        }
        Player named = args.length >= 2 ? plugin.getServer().getPlayerExact(args[0]) : null;
        if (named != null && !PlayerNameVisibility.canSeeTarget(sender, named)) named = null;
        String text = String.join(" ", named == null ? args : Arrays.copyOfRange(args, 1, args.length));
        Player target = named != null ? named : sender instanceof Player self ? self : null;
        if (target == null) {
            invalid.run();
            return;
        }
        PlaceholderCheck.run(plugin, sender, target, text);
    }

    public static void status(PluginStart plugin, CommandSender sender) {
        Line.sendAll(plugin, sender, ServerStatus.lines(ServerStatus.facts(plugin)));
    }

    /** {@code [module]}. */
    public static void commands(PluginStart plugin, CommandSender sender, String[] args, Runnable invalid) {
        if (args.length > 1) {
            invalid.run();
            return;
        }
        CommandCheck.overview(plugin, sender, args.length == 0 ? null : args[0].toLowerCase(Locale.ROOT));
    }

    public static void dump(PluginStart plugin, CommandSender sender) {
        DiagnosticDump.run(plugin, sender);
    }

    /** The named online player (null and told when not found), or the sender when no name is given and the sender is a player. */
    @Nullable
    private static Player target(PluginStart plugin, CommandSender sender, @Nullable String name, Runnable invalid) {
        if (name != null) return UtilitySupport.resolveVisibleOnlinePlayer(plugin, sender, name);
        if (sender instanceof Player self) return self;
        invalid.run();
        return null;
    }
}
