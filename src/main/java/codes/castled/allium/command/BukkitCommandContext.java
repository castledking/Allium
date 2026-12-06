package codes.castled.allium.command;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.message.Messages;
import codes.castled.allium.naming.PlayerNameVisibility;
import codes.castled.allium.scheduler.BukkitServerThread;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Execution context provided to a {@link SpecCommandHandler} by {@link BukkitCommandRenderer}.
 */
public final class BukkitCommandContext {

    private final PluginStart plugin;
    private final CommandSpec spec;
    private final CommandSender sender;
    private final String label;
    private final String[] args;
    private final boolean silent;

    public BukkitCommandContext(
            PluginStart plugin,
            CommandSpec spec,
            CommandSender sender,
            String label,
            String[] args
    ) {
        this(plugin, spec, sender, label, args, false);
    }

    public BukkitCommandContext(
            PluginStart plugin,
            CommandSpec spec,
            CommandSender sender,
            String label,
            String[] args,
            boolean silent
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.spec = Objects.requireNonNull(spec, "spec");
        this.sender = Objects.requireNonNull(sender, "sender");
        this.label = Objects.requireNonNull(label, "label");
        this.args = Objects.requireNonNull(args, "args");
        this.silent = silent;
    }

    public PluginStart plugin() {
        return plugin;
    }

    public CommandSpec spec() {
        return spec;
    }

    public CommandSender sender() {
        return sender;
    }

    public String label() {
        return label;
    }

    public String[] args() {
        return args;
    }

    /** The command carried {@code -s} (already removed from {@link #args()}). */
    public boolean silent() {
        return silent;
    }

    /**
     * Resolves the target player from {@code args[targetArgIndex]} if supplied (enforcing
     * {@link CommandSpec#othersPermission()}), or falls back to the sender if the sender is a
     * {@link Player} (sending {@link CommandSpec#consoleUsage()} if invoked from console).
     *
     * @return the resolved online {@link Player}, or {@code null} if a diagnostic message was already sent
     */
    @Nullable
    public Player resolveSelfOrTarget(int targetArgIndex) {
        if (args.length > targetArgIndex) {
            String othersPerm = spec.othersPermission();
            if (othersPerm != null && !othersPerm.isEmpty() && !sender.hasPermission(othersPerm)) {
                plugin.getMessageManager().sendByKey(
                        sender,
                        spec.messageKeys().noPermissionKey(),
                        "{cmd}", spec.canonicalName() + " for others"
                );
                return null;
            }
            String targetName = args[targetArgIndex];
            Player target = plugin.getServer().getPlayer(targetName);
            if (target == null || !PlayerNameVisibility.canSeeTarget(sender, target)) {
                plugin.getMessageManager().sendByKey(
                        sender,
                        spec.messageKeys().playerNotFoundKey(),
                        "{player}", targetName
                );
                return null;
            }
            return target;
        }

        if (!(sender instanceof Player player)) {
            sendInvalidArgs(spec.consoleUsage());
            return null;
        }
        return player;
    }

    /**
     * Shows the command's usage card ({@link CommandUsageCard}): its description and every form the
     * sender may use, narrowed to the subcommand {@code usage} names ({@code /mail clear}).
     */
    public void sendInvalidArgs(String usage) {
        CommandUsageCard.sendInvalid(plugin, sender, spec, label, usage);
    }

    public void sendOutcome(CommandSender recipient, String outcomeName, String... replacements) {
        String key = spec.messageKeys().outcomeKey(outcomeName);
        if (key != null) {
            deliver(recipient, () -> plugin.getMessageManager().sendByKey(recipient, key, replacements));
        }
    }

    /**
     * Tells {@code target} the outcome {@code outcomeName} of what the sender did to them, following
     * {@code -s} and {@code verbose-receive-messages} ({@link TargetNotices}).
     */
    public void notifyTarget(CommandSender target, String outcomeName, String... replacements) {
        String key = spec.messageKeys().outcomeKey(outcomeName);
        Messages message = key == null ? null : Messages.fromKey(key);
        if (message != null) notifyTarget(target, message, replacements);
    }

    /** {@link #notifyTarget(CommandSender, String, String...)} with the message itself. */
    public void notifyTarget(CommandSender target, Messages message, String... replacements) {
        deliver(target, () -> TargetNotices.send(plugin, sender, target, silent, message, replacements));
    }

    private void deliver(CommandSender recipient, Runnable send) {
        if (BukkitServerThread.isFolia() && plugin.getScheduler() != null) {
            BukkitServerThread.onOwner(plugin, plugin.getScheduler(), recipient, () -> {
                if (!(recipient instanceof Player player) || player.isOnline()) send.run();
            });
        } else {
            send.run();
        }
    }
}
