package codes.castled.allium.command;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import codes.castled.allium.preference.BukkitToggleRegistry;
import codes.castled.allium.scheduler.BukkitServerThread;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** {@code /mentions [on|off]}: the same setting as {@code /toggle mentions}. */
public record MentionsCommand(PluginStart plugin, BukkitToggleRegistry toggles) implements SpecCommandHandler {

    @Override public CommandSpec spec() { return CoreCommandSpecs.MENTIONS; }

    @Override public void execute(BukkitCommandContext context) {
        if (!(context.sender() instanceof Player player)) {
            plugin.getMessageManager().send(context.sender(), Messages.PLAYER_ONLY);
            return;
        }
        String[] args = context.args();
        if (args.length > 1 || args.length == 1 && !args[0].equalsIgnoreCase("on") && !args[0].equalsIgnoreCase("off")) {
            context.sendInvalidArgs(spec().selfUsage());
            return;
        }
        Boolean requested = args.length == 0 ? null : Boolean.valueOf(args[0].equalsIgnoreCase("on"));
        BukkitServerThread.onOwner(plugin, plugin.getScheduler(), player,
                () -> SettingsCommand.change(plugin, toggles, player, "mentions", requested, "mentions"));
    }

    @Override public Optional<List<String>> customCompletions(CommandSender sender, String label, String[] args) {
        if (args.length != 1) return Optional.of(List.of());
        return Optional.of(List.of("on", "off").stream().filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList());
    }
}
