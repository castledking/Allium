package codes.castled.allium.command.explosion;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.explosion.MeteorService;
import codes.castled.allium.explosion.RegenerationService;
import codes.castled.allium.message.Messages;
import org.bukkit.entity.Player;

/** Opens the strike controls. The launch button commits the selection on the player's next tick. */
public final class MeteorCommand implements SpecCommandHandler {
    private final MeteorMenu menu;

    public MeteorCommand(PluginStart plugin, RegenerationService regeneration, MeteorService meteors) {
        menu = new MeteorMenu(plugin, regeneration, meteors);
    }

    public void enable() {
        menu.enable();
    }

    public void disable() {
        menu.disable();
    }

    @Override
    public CommandSpec spec() {
        return CoreCommandSpecs.METEOR;
    }

    @Override
    public void execute(BukkitCommandContext context) {
        if (!(context.sender() instanceof Player player)) {
            UtilitySupport.send(context.plugin(), context.sender(), Messages.PLAYER_ONLY);
        } else if (context.args().length != 0) {
            context.sendInvalidArgs(spec().selfUsage());
        } else {
            UtilitySupport.onOwner(context.plugin(), player, () -> menu.open(player));
        }
    }
}
