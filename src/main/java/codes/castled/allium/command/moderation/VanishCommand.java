package codes.castled.allium.command.moderation;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import codes.castled.allium.messaging.MessagingService;
import codes.castled.allium.moderation.ModerationService;
import codes.castled.allium.naming.PlayerNameVisibility;
import codes.castled.allium.portable.VanishLevels;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;

/**
 * {@code /vanish [on|off] [player]} (alias {@code /v}), plus vanish levels with layered
 * permissions: {@code /vanish <level>}, {@code /vanish <player> <level>} and
 * {@code /vanish setlevel <level>} (as in PremiumVanish, changing your level needs
 * {@code allium.vanish.setlevel} past your own use level).
 */
public final class VanishCommand implements SpecCommandHandler {

    private final PluginStart plugin;
    private final ModerationService moderation;

    public VanishCommand(PluginStart plugin, ModerationService moderation) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.moderation = Objects.requireNonNull(moderation, "moderation");
    }

    @Override
    public CommandSpec spec() {
        return CoreCommandSpecs.VANISH;
    }

    @Override
    public void execute(BukkitCommandContext context) {
        CommandSender sender = context.sender();
        String[] args = context.args();

        if (args.length >= 1 && args[0].trim().equalsIgnoreCase("setlevel")) {
            setLevel(context, args);
            return;
        }

        Boolean desiredState = null;
        String targetName = null;
        String levelArg = null;

        if (args.length == 1) {
            desiredState = parseState(args[0]);
            if (desiredState == null) {
                if (isNumeric(args[0])) {
                    levelArg = args[0];
                } else {
                    targetName = args[0];
                }
            }
        } else if (args.length == 2) {
            desiredState = parseState(args[0]);
            if (desiredState != null) {
                if (isNumeric(args[1])) {
                    if (Boolean.FALSE.equals(desiredState)) {
                        context.sendInvalidArgs(usage(sender));
                        return;
                    }
                    levelArg = args[1];
                } else {
                    targetName = args[1];
                }
            } else if (isNumeric(args[1])) {
                targetName = args[0];
                levelArg = args[1];
            } else {
                context.sendInvalidArgs(usage(sender));
                return;
            }
        } else if (args.length > 2) {
            context.sendInvalidArgs(usage(sender));
            return;
        }

        Player target = resolveTarget(sender, targetName);
        if (target == null) {
            if (targetName == null) {
                context.sendInvalidArgs(spec().consoleUsage());
            }
            return;
        }

        Integer level = null;
        if (levelArg != null) {
            level = checkedLevel(sender, target, levelArg);
            if (level == null) {
                return;
            }
        }

        moderation.setVanished(sender, target, desiredState, level);
    }

    /** {@code /vanish setlevel <level>}: change your own level while vanished (PremiumVanish's {@code /pv setlevel}). */
    private void setLevel(BukkitCommandContext context, String[] args) {
        CommandSender sender = context.sender();
        if (!(sender instanceof Player self)) {
            plugin.getMessageManager().send(sender, Messages.PLAYER_ONLY);
            return;
        }
        if (args.length != 2) {
            context.sendInvalidArgs(spec().selfUsage());
            return;
        }
        if (!moderation.vanishLevelSettings().layered) {
            plugin.getMessageManager().send(sender, Messages.VANISH_LAYERED_DISABLED);
            return;
        }
        if (!moderation.isVanished(self)) {
            plugin.getMessageManager().send(sender, Messages.VANISH_NOT_VANISHED);
            return;
        }
        Integer level = parseLevel(sender, args[1]);
        if (level == null) {
            return;
        }
        if (!sender.hasPermission(ModerationService.PERMISSION_VANISH_SETLEVEL)) {
            plugin.getMessageManager().send(sender, Messages.NO_PERMISSION, "{cmd}", "vanish setlevel");
            return;
        }
        if (moderation.vanishLevelSettings().strictSetLevel
                && !VanishLevels.maySetLevel(sender::hasPermission, level, moderation.vanishLevelSettings())) {
            plugin.getMessageManager().send(sender, Messages.VANISH_LEVEL_DENIED, "{level}", Integer.toString(level));
            return;
        }
        moderation.setVanished(sender, self, Boolean.TRUE, level);
    }

    /**
     * A level argument on /vanish: layered permissions must be on, the level must be in range, and
     * going above the target's own use level needs the setlevel permission (as PremiumVanish gates
     * {@code /pv setlevel}).
     */
    private @Nullable Integer checkedLevel(CommandSender sender, Player target, String rawLevel) {
        if (!moderation.vanishLevelSettings().layered) {
            plugin.getMessageManager().send(sender, Messages.VANISH_LAYERED_DISABLED);
            return null;
        }
        Integer level = parseLevel(sender, rawLevel);
        if (level == null) {
            return null;
        }
        if (level > moderation.useLevel(target)
                && !VanishLevels.maySetLevel(sender::hasPermission, level, moderation.vanishLevelSettings())) {
            plugin.getMessageManager().send(sender, Messages.VANISH_LEVEL_DENIED, "{level}", Integer.toString(level));
            return null;
        }
        return level;
    }

    private @Nullable Integer parseLevel(CommandSender sender, String raw) {
        int max = moderation.vanishLevelSettings().maxLevel;
        try {
            int level = Integer.parseInt(raw.trim());
            if (level >= 1 && level <= max) {
                return level;
            }
        } catch (NumberFormatException notANumber) {
            // Falls through to the invalid-level message.
        }
        plugin.getMessageManager().send(sender, Messages.VANISH_LEVEL_INVALID,
                "{arg}", MessagingService.safeName(raw), "{max}", Integer.toString(max));
        return null;
    }

    private @Nullable Player resolveTarget(CommandSender sender, @Nullable String targetName) {
        if (targetName == null) {
            return sender instanceof Player self ? self : null;
        }
        if (!sender.hasPermission(ModerationService.PERMISSION_VANISH_OTHERS)) {
            plugin.getMessageManager().send(sender, Messages.NO_PERMISSION, "{cmd}", "vanish for others");
            return null;
        }
        Player target = plugin.getServer().getPlayerExact(targetName);
        if (target == null || !PlayerNameVisibility.canSeeTarget(sender, target)) {
            plugin.getMessageManager().send(
                    sender,
                    Messages.PLAYER_NOT_FOUND,
                    "{player}", MessagingService.safeName(targetName)
            );
            return null;
        }
        return target;
    }

    private String usage(CommandSender sender) {
        return sender instanceof Player ? spec().selfUsage() : spec().consoleUsage();
    }

    private static boolean isNumeric(String raw) {
        return raw != null && raw.trim().matches("-?\\d+");
    }

    @Nullable
    private static Boolean parseState(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "on", "enable", "true" -> Boolean.TRUE;
            case "off", "disable", "false" -> Boolean.FALSE;
            default -> null;
        };
    }
}
