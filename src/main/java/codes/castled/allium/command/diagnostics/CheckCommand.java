package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandArgSpec;
import codes.castled.allium.command.spec.CommandMessageKeys;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.SuggestionSpec;
import org.bukkit.command.CommandSender;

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
    public static final CommandSpec CHECKPLACEHOLDER = spec("checkplaceholder", "Fill placeholders in text for a player",
            "/checkplaceholder [player] <text>", "/checkplaceholder <player> <text>", PLACEHOLDER_PERMISSION, "text");

    public static final List<CommandSpec> SPECS = List.of(CHECKPERM, CHECKCOMMAND, CHECKPLACEHOLDER);

    private static CommandSpec spec(String name, String description, String usage, String consoleUsage, String permission, String what) {
        return new CommandSpec(name, CommandSpec.DEFAULT_NAMESPACE, "core", List.of(), description, usage, consoleUsage, permission, null,
                List.of(CommandArgSpec.optional("player", permission, SuggestionSpec.onlinePlayers(permission)),
                        CommandArgSpec.optional(what, permission, SuggestionSpec.none())),
                List.of(), CommandMessageKeys.ofOutcomes(Map.of()));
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
        Runnable invalid = () -> context.sendInvalidArgs(sender instanceof org.bukkit.entity.Player
                ? spec.selfUsage() : spec.consoleUsage());
        if (spec == CHECKPERM) CoreDiagnostics.perm(plugin, sender, args, invalid);
        else if (spec == CHECKCOMMAND) CoreDiagnostics.command(plugin, sender, args, invalid);
        else CoreDiagnostics.placeholder(plugin, sender, args, invalid);
    }
}
