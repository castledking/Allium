package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.glow.GlowService;
import codes.castled.allium.message.Messages;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

public final class SpectatorGlowCommand implements SpecCommandHandler {
    private static final List<String> STYLES = Stream.concat(GlowService.COLORS.keySet().stream(),
            Stream.of(GlowService.RAINBOW, "off", "reset")).toList();

    private final PluginStart plugin;
    private final Supplier<GlowService> glow;

    public SpectatorGlowCommand(PluginStart plugin, Supplier<GlowService> glow) {
        this.plugin = plugin;
        this.glow = glow;
    }

    @Override
    public CommandSpec spec() {
        return CoreCommandSpecs.SPECTATORGLOW;
    }

    @Override
    public void execute(BukkitCommandContext context) {
        String[] args = context.args();
        CommandSender sender = context.sender();
        if (args.length == 0 || args.length > 2) {
            context.sendInvalidArgs(sender instanceof Player ? spec().selfUsage() : spec().consoleUsage());
            return;
        }
        String style = switch (args[0].toLowerCase(Locale.ROOT)) {
            case "none", "remove", "clear" -> "off";
            case "default" -> "reset";
            default -> args[0].toLowerCase(Locale.ROOT);
        };
        if (!STYLES.contains(style)) {
            UtilitySupport.send(plugin, sender, Messages.GLOW_INVALID, "{color}", args[0], "{colors}", String.join(", ", STYLES));
            return;
        }
        Player target = context.resolveSelfOrTarget(1);
        if (target == null) return;
        var service = glow.get();
        if (service == null) {
            UtilitySupport.send(plugin, sender, Messages.MODULE_DISABLED);
            return;
        }
        UtilitySupport.onTarget(plugin, sender, target, () -> {
            service.chooseSpectator(target, style, true);
            if (sender.equals(target)) {
                UtilitySupport.send(plugin, sender, Messages.SPECTATOR_GLOW_SAVED, "{color}", display(style));
            } else {
                UtilitySupport.send(plugin, sender, Messages.SPECTATOR_GLOW_SAVED_OTHER,
                        "{player}", target.getName(), "{color}", display(style));
                context.notifyTarget(target, Messages.SPECTATOR_GLOW_SAVED, "{color}", display(style));
            }
        });
    }

    @Override
    public Optional<List<String>> customCompletions(CommandSender sender, String label, String[] args) {
        if (args.length != 1) return Optional.empty();
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return Optional.of(STYLES.stream().filter(style -> style.startsWith(prefix)).toList());
    }

    static String display(String choice) {
        return switch (choice) {
            case "off" -> "&cOff";
            case "reset" -> "&fPermission default";
            default -> GlowService.display(choice);
        };
    }
}
