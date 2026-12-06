package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

public final class GamemodeCommand implements SpecCommandHandler.Immediate {

    private final PluginStart plugin;

    public GamemodeCommand(PluginStart plugin) {
        this.plugin = plugin;
    }

    @Override
    public CommandSpec spec() {
        return CoreCommandSpecs.GAMEMODE;
    }

    @Override
    public AliasTransform transformExecutionArgs(String label, String[] args) {
        String fixedMode = CoreCommandSpecs.gamemodeAlias(label);
        if (fixedMode == null) {
            return new AliasTransform.Pass(args);
        }
        if ("toggle".equals(fixedMode)) {
            if (args.length != 0) {
                return new AliasTransform.InvalidUsage(java.util.List.of(
                        codes.castled.allium.command.spec.CommandUsage.of("", "Cycles your gamemode")));
            }
            return new AliasTransform.Pass(SpecCommandHandler.prepend(fixedMode, args));
        }
        if (args.length > 1) {
            String mode = UtilitySupport.titleCase(fixedMode);
            return new AliasTransform.InvalidUsage(java.util.List.of(
                    codes.castled.allium.command.spec.CommandUsage.of("", "Switches you to " + mode),
                    codes.castled.allium.command.spec.CommandUsage.of("<player>", "Switches another player to " + mode,
                            spec().othersPermission())));
        }
        return new AliasTransform.Pass(SpecCommandHandler.prepend(fixedMode, args));
    }

    @Override
    public AliasTransform transformCompletionArgs(String label, String[] args) {
        String fixedMode = CoreCommandSpecs.gamemodeAlias(label);
        if (fixedMode == null) return new AliasTransform.Pass(args);
        if ("toggle".equals(fixedMode)) return AliasTransform.NoCompletion.INSTANCE;
        return new AliasTransform.Pass(SpecCommandHandler.prepend(fixedMode, args));
    }

    @Override
    public boolean executeWithResult(BukkitCommandContext context) {
        String[] args = context.args();
        if (args.length == 0) {
            context.sendInvalidArgs(spec().selfUsage());
            return false;
        }

        GameMode mode;
        if (args[0].equalsIgnoreCase("toggle") && args.length == 1 && context.sender() instanceof Player player) {
            mode = switch (player.getGameMode()) {
                case SURVIVAL -> GameMode.CREATIVE;
                case CREATIVE -> GameMode.ADVENTURE;
                default -> GameMode.SURVIVAL;
            };
        } else {
            mode = parseGamemode(args[0]);
        }
        if (mode == null) {
            context.sendInvalidArgs(spec().selfUsage());
            return false;
        }

        // Shown as "Survival", like every other mode and item name in messages.
        String modeName = UtilitySupport.titleCase(mode.name());
        // Each mode has its own node (legacy Allium): /gamemode alone grants none of them.
        if (!context.sender().hasPermission(modePermission(mode))) {
            plugin.getMessageManager().send(context.sender(), Messages.GAMEMODE_MODE_DENIED, "{mode}", modeName);
            return false;
        }

        Player target = context.resolveSelfOrTarget(1);
        if (target == null) {
            return false;
        }

        boolean[] applied = {true};
        UtilitySupport.onTarget(plugin, context.sender(), target, () -> {
            target.setGameMode(mode);
            if (target.getGameMode() != mode) {
                applied[0] = false;
                return;
            }
            if (target != context.sender()) {
                context.sendOutcome(context.sender(), "other", "{player}", target.getName(), "{mode}", modeName);
            }
            context.notifyTarget(target, "self", "{mode}", modeName);
        });
        return applied[0];
    }

    /** {@code allium.gamemode.<mode>}, required to switch anyone (yourself or, with .others, another player) to that mode. */
    public static String modePermission(GameMode mode) {
        return "allium.gamemode." + mode.name().toLowerCase(Locale.ROOT);
    }

    @Nullable
    public static GameMode parseGamemode(String input) {
        if (input == null) {
            return null;
        }
        return switch (input.toLowerCase(Locale.ROOT)) {
            case "0", "s", "survival" -> GameMode.SURVIVAL;
            case "1", "c", "creative" -> GameMode.CREATIVE;
            case "2", "a", "adventure" -> GameMode.ADVENTURE;
            case "3", "sp", "spectator" -> GameMode.SPECTATOR;
            default -> null;
        };
    }
}
