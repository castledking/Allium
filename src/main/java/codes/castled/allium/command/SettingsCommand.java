package codes.castled.allium.command;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.SettingsPresentation;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import codes.castled.allium.preference.BukkitToggleRegistry;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.text.SpigotComponents;
import codes.castled.allium.text.TextFormatter;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

public record SettingsCommand(PluginStart plugin, BukkitToggleRegistry toggles, boolean changes) implements SpecCommandHandler {

    @Override public CommandSpec spec() { return changes ? CoreCommandSpecs.TOGGLE : CoreCommandSpecs.TOGGLES; }

    @Override public void execute(BukkitCommandContext context) {
        if (!(context.sender() instanceof Player player)) {
            plugin.getMessageManager().send(context.sender(), Messages.PLAYER_ONLY);
            return;
        }
        BukkitServerThread.onOwner(plugin, plugin.getScheduler(), player, () -> executeForPlayer(context, player));
    }

    private void executeForPlayer(BukkitCommandContext context, Player player) {
        String[] args = context.args();
        if (!changes && args.length == 0) {
            String label = context.label();
            if (label.substring(label.lastIndexOf(':') + 1).equalsIgnoreCase("settings")) {
                var presentation = plugin.getServer().getServicesManager().load(SettingsPresentation.class);
                if (presentation != null) {
                    try {
                        if (presentation.open(player)) return;
                    } catch (RuntimeException failure) {
                        plugin.logger().warning("Could not open the settings menu: " + failure.getMessage());
                    }
                }
            }
            show(player);
            return;
        }
        if (changes && args.length >= 1 && args.length <= 2
                && (args.length == 1 || args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off"))) {
            Boolean requested = args.length == 1 ? null : Boolean.valueOf(args[1].equalsIgnoreCase("on"));
            change(plugin, toggles, player, args[0], requested, "toggle " + args[0]);
            return;
        }
        context.sendInvalidArgs(spec().selfUsage());
    }

    /** Changes one of {@code player}'s settings ({@code requested} null flips it) and says how it went. */
    static void change(PluginStart plugin, BukkitToggleRegistry toggles, Player player, String key, Boolean requested, String command) {
        toggles.set(player, key, requested).thenAccept(result ->
                BukkitServerThread.runFor(plugin, plugin.getScheduler(), player, () -> {
                    if (!player.isOnline()) return;
                    var messages = plugin.getMessageManager();
                    switch (result.outcome()) {
                        case DENIED -> messages.send(player, Messages.NO_PERMISSION, "{cmd}", command);
                        case UNAVAILABLE -> messages.send(player, Messages.PREFERENCES_UNAVAILABLE, "{player}", player.getName());
                        case FAILED -> messages.send(player, Messages.TOGGLE_FAILED);
                        case APPLIED, UNCHANGED -> {
                            String title = toggles.label(player, key).orElse(key);
                            messages.send(player, Boolean.TRUE.equals(result.enabled()) ? Messages.TOGGLE_ON : Messages.TOGGLE_OFF,
                                    "{setting}", title);
                        }
                    }
                }, () -> {}, 0));
    }

    private void show(Player player) {
        if (toggles.preferences().flatMap(prefs -> prefs.sessions().confirmed(player.getUniqueId())).isEmpty()) {
            plugin.getMessageManager().send(player, Messages.PREFERENCES_UNAVAILABLE, "{player}", player.getName());
            return;
        }
        var messages = plugin.getMessageManager();
        messages.send(player, Messages.TOGGLES_HEADER);
        for (var toggle : toggles.list(player)) {
            boolean on = toggle.enabled();
            var row = new TextComponent(SpigotComponents.of(TextFormatter.parse(toggle.label() + " ")));
            var button = new TextComponent(SpigotComponents.of(TextFormatter.parse(
                    messages.resolve(on ? Messages.TOGGLE_STATUS_ON : Messages.TOGGLE_STATUS_OFF))));
            button.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                    "/allium:toggle " + toggle.commandKey() + (on ? " off" : " on")));
            button.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    SpigotComponents.of(TextFormatter.parse(toggle.help()))));
            row.addExtra(button);
            player.spigot().sendMessage(row);
        }
    }

    @Override public Optional<List<String>> customCompletions(CommandSender sender, String label, String[] args) {
        if (!changes || !(sender instanceof Player player)) return Optional.of(List.of());
        if (args.length == 1) return Optional.of(toggles.keys(player).stream()
                .filter(key -> key.startsWith(args[0].toLowerCase(Locale.ROOT))).toList());
        if (args.length == 2 && toggles.acceptsKey(player, args[0])) {
            return Optional.of(List.of("on", "off").stream()
                    .filter(value -> value.startsWith(args[1].toLowerCase(Locale.ROOT))).toList());
        }
        return Optional.of(List.of());
    }
}
