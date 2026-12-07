package codes.castled.allium.command.moderation;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.command.spec.CommandArgSpec;
import codes.castled.allium.command.spec.CommandMessageKeys;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.SuggestionSpec;
import codes.castled.allium.message.Messages;
import codes.castled.allium.moderation.ServerAccess;
import org.bukkit.command.CommandSender;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /lockdown [on|off] [reason]} and {@code /maintenance [on|off] [reason]}. With no
 * arguments each turns its mode on, or off when it is on; a reason without {@code on} also turns
 * it on. See {@link ServerAccess}.
 */
public final class ServerAccessCommand implements SpecCommandHandler {

    public static final CommandSpec LOCKDOWN = spec(ServerAccess.Mode.LOCKDOWN, "Keep out players who cannot bypass the lockdown");
    public static final CommandSpec MAINTENANCE = spec(ServerAccess.Mode.MAINTENANCE,
            "Keep out, and disconnect, players who cannot bypass maintenance");

    private static CommandSpec spec(ServerAccess.Mode mode, String description) {
        String usage = "/" + mode.key() + " [on|off] [reason]";
        String permission = "allium." + mode.key();
        return new CommandSpec(mode.key(), CommandSpec.DEFAULT_NAMESPACE, "moderation", List.of(), description,
                usage, usage, permission, null,
                List.of(CommandArgSpec.optional("state", permission, SuggestionSpec.literals(List.of("on", "off"), permission)),
                        CommandArgSpec.optional("reason", permission, SuggestionSpec.none())),
                List.of(), CommandMessageKeys.ofOutcomes(Map.of()));
    }

    /** What the arguments ask for: on (with a reason, or null for the default) or off. */
    record Request(boolean on, String reason) {}

    private final PluginStart plugin;
    private final ServerAccess access;
    private final ServerAccess.Mode mode;

    public ServerAccessCommand(PluginStart plugin, ServerAccess access, ServerAccess.Mode mode) {
        this.plugin = plugin;
        this.access = access;
        this.mode = mode;
    }

    @Override
    public CommandSpec spec() {
        return mode == ServerAccess.Mode.LOCKDOWN ? LOCKDOWN : MAINTENANCE;
    }

    /** {@code []} toggles; {@code on [reason]}; {@code off}; anything else is a reason and turns it on. Null for {@code off} with more words. */
    static Request parse(String[] args, boolean currentlyOn) {
        if (args.length == 0) return new Request(!currentlyOn, null);
        String first = args[0].toLowerCase(Locale.ROOT);
        if (first.equals("off")) return args.length == 1 ? new Request(false, null) : null;
        int from = first.equals("on") ? 1 : 0;
        String reason = String.join(" ", Arrays.copyOfRange(args, from, args.length)).trim();
        return new Request(true, reason.isEmpty() ? null : reason);
    }

    @Override
    public void execute(BukkitCommandContext context) {
        CommandSender sender = context.sender();
        Request request = parse(context.args(), access.active(mode) != null);
        if (request == null) {
            context.sendInvalidArgs(spec().selfUsage());
            return;
        }
        boolean lockdown = mode == ServerAccess.Mode.LOCKDOWN;
        try {
            if (!request.on()) {
                boolean was = access.turnOff(mode);
                UtilitySupport.send(plugin, sender, was ? (lockdown ? Messages.LOCKDOWN_OFF : Messages.MAINTENANCE_OFF)
                        : (lockdown ? Messages.LOCKDOWN_ALREADY_OFF : Messages.MAINTENANCE_ALREADY_OFF));
                if (was) plugin.logger().info(sender.getName() + " turned " + mode.key() + " off.");
                return;
            }
            int kicked = access.turnOn(mode, request.reason(), sender.getName());
            UtilitySupport.send(plugin, sender, lockdown ? Messages.LOCKDOWN_ON : Messages.MAINTENANCE_ON,
                    "{message}", access.text(mode), "{permission}", mode.bypassPermission());
            if (kicked > 0) UtilitySupport.send(plugin, sender, Messages.SERVER_ACCESS_KICKED, "{count}", String.valueOf(kicked));
            plugin.logger().info(sender.getName() + " turned " + mode.key() + " on" + (request.reason() == null ? "" : ": " + request.reason())
                    + (kicked > 0 ? " (" + kicked + " disconnected)" : "") + ".");
        } catch (IOException failed) {
            plugin.logger().warning("Could not save " + ServerAccess.STATE_FILE + ": " + failed.getMessage());
            UtilitySupport.send(plugin, sender, Messages.SERVER_ACCESS_SAVE_FAILED);
        }
    }
}
