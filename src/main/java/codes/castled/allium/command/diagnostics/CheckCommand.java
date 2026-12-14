package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.CommandMapBridge;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandArgSpec;
import codes.castled.allium.command.spec.CommandMessageKeys;
import codes.castled.allium.command.spec.CommandNodeSpec;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.SuggestionSpec;
import codes.castled.allium.message.Messages;
import codes.castled.allium.portable.DiagnosticSearch;
import org.bukkit.command.CommandSender;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachmentInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** {@code /checkperm}, {@code /checkcommand} and {@code /checkplaceholder}: short forms of {@code /core perm} and {@code /core placeholder}. */
public final class CheckCommand implements SpecCommandHandler {

    public static final String PERM_PERMISSION = "allium.checkperm";
    public static final String PLACEHOLDER_PERMISSION = "allium.checkplaceholder";

    public static final CommandSpec CHECKPERM = spec("checkperm", "Show whether a player has a permission and where it comes from",
            "/checkperm [player] <permission>", "/checkperm <player> <permission>", PERM_PERMISSION, "permission");
    public static final CommandSpec CHECKCOMMAND = spec("checkcommand", "Show who answers a command and whether a player may run it",
            "/checkcommand [player] <command>", "/checkcommand [player] <command>", PERM_PERMISSION, "command");
    public static final CommandSpec CHECKPLACEHOLDER = spec("checkplaceholder", "Find placeholder names and fill placeholders in text for a player",
            "/checkplaceholder [player] <text>", "/checkplaceholder <player> <text>", PLACEHOLDER_PERMISSION, "text");

    public static final List<CommandSpec> SPECS = List.of(CHECKPERM, CHECKCOMMAND, CHECKPLACEHOLDER);

    private static CommandSpec spec(String name, String description, String usage, String consoleUsage, String permission, String what) {
        return new CommandSpec(name, CommandSpec.DEFAULT_NAMESPACE, "core", List.of(), description, usage, consoleUsage, permission, null,
                List.of(CommandArgSpec.optional("player", permission, SuggestionSpec.onlinePlayers(permission)),
                        CommandArgSpec.optional(what, permission, SuggestionSpec.none())),
                List.of(new CommandNodeSpec(DiagnosticSearch.FLAG, List.of(), permission, "--search <keyword>",
                        List.of(), List.of())), CommandMessageKeys.ofOutcomes(Map.of()));
    }

    private final PluginStart plugin;
    private final CommandSpec spec;

    public CheckCommand(PluginStart plugin, CommandSpec spec) {
        this.plugin = plugin;
        this.spec = spec;
    }

    @Override
    public CommandSpec spec() {
        return spec;
    }

    @Override
    public void execute(BukkitCommandContext context) {
        CommandSender sender = context.sender();
        String[] args = context.args();
        Runnable invalid = () -> context.sendInvalidArgs((sender instanceof org.bukkit.entity.Player ? spec.selfUsage()
                : spec.consoleUsage()) + " | /" + spec.canonicalName() + " --search <keyword>");
        if (args.length > 0 && args[0].equalsIgnoreCase(DiagnosticSearch.FLAG)) {
            if (args.length == 1) invalid.run();
            else search(sender, String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
        } else if (spec == CHECKPLACEHOLDER && args.length == 1 && !args[0].equalsIgnoreCase("list")
                && DiagnosticSearch.barePlaceholderKeyword(args[0], '_')) {
            search(sender, args[0]);
        } else if (spec == CHECKPERM) CoreDiagnostics.perm(plugin, sender, args, invalid);
        else if (spec == CHECKCOMMAND) CoreDiagnostics.command(plugin, sender, args, invalid);
        else CoreDiagnostics.placeholder(plugin, sender, args, invalid);
    }

    private void search(CommandSender sender, String keyword) {
        Collection<String> names;
        if (spec == CHECKPERM) {
            names = new ArrayList<>();
            for (Permission permission : plugin.getServer().getPluginManager().getPermissions()) names.add(permission.getName());
            for (PermissionAttachmentInfo permission : sender.getEffectivePermissions()) names.add(permission.getPermission());
        } else if (spec == CHECKCOMMAND) {
            var access = CommandMapBridge.inspectPlatformAccess(plugin.getServer(), ignored -> {});
            names = access == null || access.knownCommands() == null ? List.of()
                    : CommandMapBridge.readableCommands(access.knownCommands(), ignored -> {}).keySet().stream()
                            .map(label -> "/" + label).toList();
        } else {
            names = PlaceholderCheck.catalogue(plugin);
        }
        List<String> matches = DiagnosticSearch.matches(names, keyword);
        if (matches.isEmpty()) {
            plugin.getMessageManager().sendInteractive(sender, Messages.CHECK_SEARCH_EMPTY,
                    "{keyword}", PlaceholderCheck.asWritten(keyword));
            return;
        }
        plugin.getMessageManager().sendInteractive(sender, Messages.CHECK_SEARCH_RESULTS,
                "{keyword}", PlaceholderCheck.asWritten(keyword), "{count}", Integer.toString(matches.size()),
                "{shown}", Integer.toString(DiagnosticSearch.shownCount(matches)),
                "{matches}", PlaceholderCheck.asWritten(DiagnosticSearch.shown(matches)));
    }
}
