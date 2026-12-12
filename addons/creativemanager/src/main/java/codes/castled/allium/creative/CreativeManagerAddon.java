package codes.castled.allium.creative;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.AddonConnection;
import codes.castled.allium.api.AlliumAddon;
import codes.castled.allium.command.creative.CreativeManageCommand;
import codes.castled.allium.creative.manage.CreativeAccess;
import codes.castled.allium.creative.manage.CreativeManageMenus;
import codes.castled.allium.module.CreativeModule;
import codes.castled.allium.module.ItemsModule;
import org.bukkit.command.CommandSender;

import java.util.List;
import java.util.function.Consumer;

public final class CreativeManagerAddon extends AlliumAddon implements CreativeModule.Management {
    private CreativeModule module;
    private CreativeManager manager;
    private CreativePlayerModes playerModes;
    private CreativeManageMenus menus;
    private CreativeManageCommand command;

    @Override
    protected void onAddonEnable(AddonConnection connection) {
        PluginStart allium = PluginStart.getInstance();
        if (allium == null || !getDescription().getVersion().equals(allium.getDescription().getVersion())) {
            getLogger().severe("CreativeManager needs Allium-Paper " + getDescription().getVersion() + ".");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (!(allium.getModuleManager().getModule("creative") instanceof CreativeModule creative) || !creative.isEnabled()) {
            getLogger().info("CreativeManager requires modules.creative in Allium's config.yml.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        module = creative;
        manager = new CreativeManager(allium);
        manager.enable();
        playerModes = new CreativePlayerModes(getDataFolder().toPath().resolve("player-gamemodes.yml"), getLogger(),
                connection.scheduler().boundedPool("CreativeManager-PlayerModes", 1, 1));
        getServer().getPluginManager().registerEvents(playerModes, this);
        CreativeAccess access = new CreativeAccess(allium);
        menus = new CreativeManageMenus(allium, access, playerModes, () ->
                allium.getModuleManager().getModule("items") instanceof ItemsModule items && items.isEnabled()
                        ? items.skulls() : null);
        menus.enable();
        command = new CreativeManageCommand(allium, access, menus);
        module.attach(this);
        getLogger().info("Creative manager enabled (separate inventories: "
                + allium.getConfig().getBoolean("creative-manager.separate-inventories", true) + ").");
    }

    @Override
    protected void onAddonDisable() {
        if (module != null) module.detach(this);
        if (menus != null) menus.disable();
        if (playerModes != null) playerModes.close(getServer().getOnlinePlayers());
        if (manager != null) manager.disable();
    }

    @Override public void reload() { manager.reload(); }

    @Override
    public void run(CommandSender sender, String[] args, String root, Consumer<String> usage) {
        command.run(sender, args, root, usage);
    }

    @Override
    public List<String> complete(CommandSender sender, String[] args) {
        return command.complete(sender, args);
    }
}
