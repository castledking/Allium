package codes.castled.allium.command;

import codes.castled.allium.PluginStart;
import codes.castled.allium.message.Messages;
import codes.castled.allium.portable.SilentActions;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

/**
 * Tells a player what staff did to them, following {@code -s} and
 * {@code verbose-receive-messages} ({@link SilentActions}). Call it on the thread that owns the
 * player.
 */
public final class TargetNotices {

    private TargetNotices() {}

    public static void send(PluginStart plugin, CommandSender actor, CommandSender target, boolean silent,
                            Messages message, String... replacements) {
        send(plugin, self(actor, target), staffName(actor), target, silent, message, replacements);
    }

    /** A staff action delivered on join, when the original sender may no longer be connected. */
    public static void sendDeferred(PluginStart plugin, String staff, Player target, boolean silent,
                                    Messages message, String... replacements) {
        send(plugin, false, staff, target, silent, message, replacements);
    }

    private static void send(PluginStart plugin, boolean self, String staff, CommandSender target, boolean silent,
                             Messages message, String... replacements) {
        if (plugin == null || plugin.getMessageManager() == null || target == null || message == null) return;
        Messages chosen = choose(self, silent, target.hasPermission(SilentActions.BYPASS),
                verbose(plugin), message);
        if (chosen == null) return;
        if (chosen == message) {
            plugin.getMessageManager().send(target, message, replacements);
        } else {
            plugin.getMessageManager().send(target, chosen, SilentActions.withStaff(staff, replacements));
        }
    }

    /** The message to send, or null for none: {@code message} itself, or its named twin. */
    static Messages choose(boolean self, boolean silent, boolean bypass, boolean verbose, Messages message) {
        return switch (SilentActions.notice(self, silent, bypass, verbose)) {
            case NONE -> null;
            case PLAIN -> message;
            case NAMED -> {
                Messages named = Messages.fromKey(SilentActions.namedKey(message.getKey()));
                yield named == null ? message : named;
            }
        };
    }

    static boolean verbose(PluginStart plugin) {
        FileConfiguration config = plugin.getConfig();
        return config != null && config.getBoolean(SilentActions.CONFIG_KEY, false);
    }

    static boolean self(CommandSender actor, CommandSender target) {
        if (actor == target) return true;
        return actor instanceof Player a && target instanceof Player t && a.getUniqueId() != null
                && a.getUniqueId().equals(t.getUniqueId());
    }

    static String staffName(CommandSender actor) {
        return actor instanceof Player player ? player.getName() : "Console";
    }
}
