package codes.castled.allium.module;

import codes.castled.allium.PluginStart;
import codes.castled.allium.config.ReloadCoordinator;
import codes.castled.allium.core.AbstractModule;
import codes.castled.allium.crowbar.CrowBarFeed;
import org.bukkit.configuration.file.FileConfiguration;

public final class CrowBarModule extends AbstractModule {
    private CrowBarFeed feed;

    public CrowBarModule(PluginStart plugin) {
        super(plugin);
    }

    @Override public String getName() { return "crowbar"; }

    @Override public void onEnable() {
        feed = new CrowBarFeed(plugin, CrowBarFeed.readColors(plugin.getConfig()));
        feed.start();
    }

    @Override public void onDisable() {
        if (feed != null) feed.close();
        feed = null;
    }

    @Override public ReloadCoordinator.Prepared prepareReload(FileConfiguration candidateRoot) {
        var colors = CrowBarFeed.readColors(candidateRoot);
        return ReloadCoordinator.Prepared.of(() -> {
            if (feed != null) feed.updateColors(colors);
        });
    }
}
