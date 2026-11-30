package codes.castled.allium.module;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.config.ReloadCoordinator;
import codes.castled.allium.core.AbstractModule;
import codes.castled.allium.message.Messages;
import codes.castled.allium.text.TextSender;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;
import java.util.function.Consumer;

/** Keeps the creative command and reload hooks available for the optional CreativeManager addon. */
public final class CreativeModule extends AbstractModule implements SpecCommandHandler {

    public interface Management {
        void run(CommandSender sender, String[] args, String root, Consumer<String> usage);
        List<String> complete(CommandSender sender, String[] args);
        void reload();
    }

    private volatile Management management;

    public CreativeModule(PluginStart plugin) {
        super(plugin);
    }

    @Override public String getName() { return "creative"; }
    @Override public CommandSpec spec() { return CoreCommandSpecs.CREATIVEMANAGER; }

    @Override
    public void onEnable() {
        plugin.getCommandManager().register(this);
    }

    @Override
    public void onDisable() {
        management = null;
    }

    public void attach(Management provider) {
        management = provider;
    }

    public void detach(Management provider) {
        if (management == provider) management = null;
    }

    public boolean active() {
        return isEnabled() && management != null;
    }

    @Override
    public void execute(BukkitCommandContext context) {
        run(context.sender(), context.args(), "/creativemanager", context::sendInvalidArgs);
    }

    public void run(CommandSender sender, String[] args, String root, Consumer<String> usage) {
        if (!sender.hasPermission("allium.gamemode.creative.manage")) {
            plugin.getMessageManager().send(sender, Messages.NO_PERMISSION);
            return;
        }
        Management provider = management;
        if (provider == null) {
            TextSender.send(sender, "&eCreativeManager is an addon. Run &f/allium addon download creativemanager"
                    + "&e and restart the server. If it is disabled, enable it with &f/allium addon enable creativemanager&e.");
            return;
        }
        provider.run(sender, args, root, usage);
    }

    public List<String> complete(CommandSender sender, String[] args) {
        Management provider = management;
        return provider == null ? List.of() : provider.complete(sender, args);
    }

    @Override public int reloadOrder() { return 95; }

    @Override
    public ReloadCoordinator.Prepared prepareReload(FileConfiguration candidateRoot) {
        return ReloadCoordinator.Prepared.of(() -> {
            Management provider = management;
            if (provider != null) provider.reload();
        });
    }
}
