package codes.castled.allium.importer;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.AddonConnection;
import codes.castled.allium.api.AlliumAddon;
import codes.castled.allium.importer.essentials.EssentialsImportService;
import codes.castled.allium.importer.legacy.LegacyImportService;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.ServicePriority;

public final class ImporterAddon extends AlliumAddon implements ImportCommands {
    private LegacyImportService legacy;
    private EssentialsImportService essentials;

    @Override
    protected void onAddonEnable(AddonConnection connection) {
        PluginStart allium = PluginStart.getInstance();
        if (allium == null || !getDescription().getVersion().equals(allium.getDescription().getVersion())) {
            getLogger().severe("Importer needs Allium-Paper " + getDescription().getVersion() + ".");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        var scheduler = allium.getScheduler();
        var coordinator = allium.getImportApplyCoordinator();
        legacy = new LegacyImportService(allium, scheduler.boundedPool("Allium-Import", 1, 2), coordinator);
        essentials = new EssentialsImportService(allium, scheduler.boundedPool("Allium-Essentials-Import", 1, 2), coordinator);
        getServer().getServicesManager().register(ImportCommands.class, this, this, ServicePriority.Normal);
    }

    @Override
    protected void onAddonDisable() {
        getServer().getServicesManager().unregisterAll(this);
    }

    @Override
    public void run(CommandSender sender, String source, String reviewedRun) {
        switch (source) {
            case "legacy" -> {
                if (reviewedRun == null) legacy.dryRun(sender);
                else legacy.apply(sender, reviewedRun);
            }
            case "essentials" -> {
                if (reviewedRun == null) essentials.dryRun(sender);
                else essentials.apply(sender, reviewedRun);
            }
            default -> throw new IllegalArgumentException("Unknown import source: " + source);
        }
    }

    @Override
    public boolean running() {
        return legacy.running() || essentials.running();
    }
}
