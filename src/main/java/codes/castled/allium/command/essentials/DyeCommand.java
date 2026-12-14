package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.item.ArmorDyes;
import codes.castled.allium.message.Messages;
import codes.castled.allium.naming.PlayerNameVisibility;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

public final class DyeCommand implements SpecCommandHandler {
    private final PluginStart plugin;
    private final ArmorDyes dyes;

    public DyeCommand(PluginStart plugin, ArmorDyes dyes) {
        this.plugin = plugin;
        this.dyes = dyes;
    }

    @Override
    public CommandSpec spec() {
        return CoreCommandSpecs.DYE;
    }

    @Override
    public void execute(BukkitCommandContext context) {
        CommandSender sender = context.sender();
        String[] args = context.args();
        if (args.length == 0 || args.length > 2 || (!(sender instanceof Player) && args.length != 2)) {
            context.sendInvalidArgs(sender instanceof Player ? spec().selfUsage() : spec().consoleUsage());
            return;
        }
        Player target = context.resolveSelfOrTarget(args.length == 2 ? 0 : 1);
        if (target == null) return;

        ArmorDyes.Selection choice = ArmorDyes.parse(args[args.length - 1]);
        if (choice == null) {
            UtilitySupport.send(plugin, sender, Messages.DYE_INVALID);
            return;
        }

        String targetName = target.getName();
        UtilitySupport.onTarget(plugin, sender, target, () -> {
            ArmorDyes.Change change = dyes.apply(target, choice);
            if (change == null) {
                UtilitySupport.send(plugin, sender, Messages.DYE_NEED_ARMOR, "{player}", targetName);
                return;
            }
            String item = change.materials().stream().map(UtilitySupport::formatMaterialName)
                    .collect(Collectors.joining(", "));
            UtilitySupport.send(plugin, sender, Messages.DYE_SET,
                    "{player}", targetName, "{item}", item, "{style}", change.style());
            if (!target.equals(sender)) {
                context.notifyTarget(target, Messages.DYE_NOTICE, "{item}", item, "{style}", change.style());
                String materials = change.materials().stream().map(Enum::name).collect(Collectors.joining(","));
                UtilitySupport.audit(plugin, sender, "dye",
                        "target=" + targetName + " item=" + materials + " style=" + change.style());
            }
        }, () -> UtilitySupport.send(plugin, sender, Messages.PLAYER_NOT_FOUND, "{player}", targetName));
    }

    @Override
    public Optional<List<String>> customCompletions(CommandSender sender, String label, String[] args) {
        if (args.length > 2) return Optional.of(List.of());
        boolean others = sender.hasPermission(spec().othersPermission());
        if (args.length == 2 && !others) return Optional.of(List.of());

        List<String> choices = new ArrayList<>();
        if (args.length == 2 || sender instanceof Player) choices.addAll(ArmorDyes.SUGGESTIONS);
        if (args.length <= 1 && others) {
            for (Player player : plugin.getServer().getOnlinePlayers()) {
                if (PlayerNameVisibility.canSeeTarget(sender, player)) choices.add(player.getName());
            }
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return Optional.of(choices.stream().filter(choice -> choice.toLowerCase(Locale.ROOT).startsWith(prefix))
                .distinct().sorted().limit(50).toList());
    }
}
