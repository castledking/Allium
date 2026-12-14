package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.CommandMapBridge;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandArgSpec;
import codes.castled.allium.command.spec.CommandMessageKeys;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.SuggestionSpec;
import codes.castled.allium.message.Messages;
import codes.castled.allium.portable.DiagnosticSearch;
import org.bukkit.command.CommandSender;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachmentInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Searches diagnostic catalogues by keyword. */
public final class SearchCommand implements SpecCommandHandler {
    public static final CommandSpec SEARCHPERM = spec("searchperm", "Find known permission nodes by name", CheckCommand.PERM_PERMISSION);
    public static final CommandSpec SEARCHCOMMAND = spec("searchcommand", "Find registered command labels by name", CheckCommand.PERM_PERMISSION);
    public static final CommandSpec SEARCHPLACEHOLDER = spec("searchplaceholder", "Find placeholder names", CheckCommand.PLACEHOLDER_PERMISSION);
    public static final List<CommandSpec> SPECS = List.of(SEARCHPERM, SEARCHCOMMAND, SEARCHPLACEHOLDER);

    private static CommandSpec spec(String name, String description, String permission) {
        String usage = "/" + name + " <keyword>";
        return new CommandSpec(name, CommandSpec.DEFAULT_NAMESPACE, "core", List.of(), description, usage, usage, permission, null,
                List.of(CommandArgSpec.required("keyword", permission, SuggestionSpec.none())),
                List.of(), CommandMessageKeys.ofOutcomes(Map.of()));
    }

    private final PluginStart plugin;
    private final CommandSpec spec;

    public SearchCommand(PluginStart plugin, CommandSpec spec) {
        this.plugin = plugin;
        this.spec = spec;
    }

    @Override
    public CommandSpec spec() {
        return spec;
    }

    @Override
    public void execute(BukkitCommandContext context) {
        String keyword = String.join(" ", context.args()).trim();
        if (keyword.isEmpty()) {
            context.sendInvalidArgs(spec.selfUsage());
            return;
        }
        CommandSender sender = context.sender();
        List<String> matches = DiagnosticSearch.matches(names(sender), keyword);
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

    private Collection<String> names(CommandSender sender) {
        if (spec == SEARCHPERM) {
            List<String> names = new ArrayList<>();
            for (Permission permission : plugin.getServer().getPluginManager().getPermissions()) names.add(permission.getName());
            for (PermissionAttachmentInfo permission : sender.getEffectivePermissions()) names.add(permission.getPermission());
            return names;
        }
        if (spec == SEARCHCOMMAND) {
            var access = CommandMapBridge.inspectPlatformAccess(plugin.getServer(), ignored -> {});
            return access == null || access.knownCommands() == null ? List.of()
                    : CommandMapBridge.readableCommands(access.knownCommands(), ignored -> {}).keySet().stream()
                            .map(label -> "/" + label).toList();
        }
        return PlaceholderCheck.catalogue(plugin);
    }
}
