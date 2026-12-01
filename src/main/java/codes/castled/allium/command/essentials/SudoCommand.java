package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import codes.castled.allium.naming.PlayerNameVisibility;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * {@code /sudo <player|*> <command|c:message>}, as in Essentials: the player runs the command as if
 * they had typed it, with their own permissions, or with {@code c:} says the message in chat, through
 * the usual chat formatting and mutes. {@code *} sudoes everyone online but the sender and needs
 * {@value #PERMISSION_MULTIPLE}. A player holding {@value #PERMISSION_EXEMPT} can be sudoed only from
 * the console.
 */
public final class SudoCommand implements SpecCommandHandler {
    public static final String PERMISSION_MULTIPLE = "allium.sudo.multiple";
    public static final String PERMISSION_EXEMPT = "allium.sudo.exempt";

    private final PluginStart plugin;

    public SudoCommand(PluginStart plugin) {
        this.plugin = plugin;
    }

    @Override
    public CommandSpec spec() {
        return CoreCommandSpecs.SUDO;
    }

    /** What the targets do: run {@code text} as a command, or say it in chat. */
    record Action(boolean chat, String text) {
        /** {@code c:<message>} is chat; anything else is a command, with or without its slash. */
        static Action parse(String line) {
            String trimmed = line.strip();
            if (trimmed.regionMatches(true, 0, "c:", 0, 2)) return new Action(true, trimmed.substring(2).strip());
            return new Action(false, trimmed.replaceFirst("^/+", "").strip());
        }

        /** The line handed to the player: the message, or the command with its slash. */
        String line() {
            return chat ? text : "/" + text;
        }
    }

    @Override
    public void execute(BukkitCommandContext context) {
        CommandSender sender = context.sender();
        String[] args = context.args();
        if (args.length < 2) {
            context.sendInvalidArgs(spec().selfUsage());
            return;
        }
        Action action = Action.parse(String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
        if (action.text().isEmpty()) {
            context.sendInvalidArgs(spec().selfUsage());
            return;
        }
        List<Player> targets = new ArrayList<>();
        if (args[0].equals("*") || args[0].equals("**")) {
            if (!sender.hasPermission(PERMISSION_MULTIPLE)) {
                UtilitySupport.send(plugin, sender, Messages.NO_PERMISSION);
                return;
            }
            for (Player online : List.copyOf(plugin.getServer().getOnlinePlayers())) {
                if (online != sender && PlayerNameVisibility.canSeeTarget(sender, online)) targets.add(online);
            }
            if (targets.isEmpty()) {
                UtilitySupport.send(plugin, sender, Messages.SUDO_NONE);
                return;
            }
        } else {
            Player target = UtilitySupport.resolveVisibleOnlinePlayer(plugin, sender, args[0]);
            if (target == null) return;
            if (target == sender) {
                UtilitySupport.send(plugin, sender, Messages.SUDO_SELF);
                return;
            }
            targets.add(target);
        }
        List<String> sudoed = new ArrayList<>();
        for (Player target : targets) {
            if (sender instanceof Player && target.hasPermission(PERMISSION_EXEMPT)) {
                UtilitySupport.send(plugin, sender, Messages.SUDO_EXEMPT, "{player}", target.getName());
                continue;
            }
            sudoed.add(target.getName());
            UtilitySupport.onTarget(plugin, sender, target, () -> target.chat(action.line()));
            UtilitySupport.audit(plugin, sender, "sudo", "target=" + target.getName() + (action.chat() ? " chat" : " command")
                    + "=" + action.line());
        }
        if (sudoed.isEmpty()) return;
        String names = String.join(", ", sudoed);
        if (action.chat()) {
            UtilitySupport.send(plugin, sender, Messages.SUDO_CHAT, "{player}", names, "{message}", action.text());
        } else {
            UtilitySupport.send(plugin, sender, Messages.SUDO_RUN, "{player}", names, "{command}", action.text());
        }
    }

    /** Player names, and {@code *} for those allowed to sudo everyone; the command itself is not completed. */
    @Override
    public Optional<List<String>> customCompletions(CommandSender sender, String label, String[] args) {
        if (args.length != 1) return Optional.of(List.of());
        String prefix = args[0].toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        if (sender.hasPermission(PERMISSION_MULTIPLE) && "*".startsWith(prefix)) names.add("*");
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (player != sender && PlayerNameVisibility.canSeeTarget(sender, player)
                    && player.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) names.add(player.getName());
        }
        return Optional.of(names);
    }
}
