package codes.castled.allium.module;

import codes.castled.allium.portable.ConfigLayout;
import codes.castled.allium.PluginStart;
import codes.castled.allium.config.ReloadCoordinator;
import codes.castled.allium.core.AbstractModule;
import codes.castled.allium.database.ServerIdentity;
import codes.castled.allium.discord.StaffFeeds;
import codes.castled.allium.xray.OreHistory;
import codes.castled.allium.xray.XrayCommand;
import codes.castled.allium.xray.XrayService;
import codes.castled.allium.xray.XraySettings;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;

/** Core ore discovery tracking and staff tools. */
public final class XrayModule extends AbstractModule {
    private XrayService service;

    public XrayModule(PluginStart plugin) {
        super(plugin);
    }

    @Override public String getName() { return "xray"; }

    @Override
    public void onEnable() {
        Path directory = plugin.getDataFolder().toPath();
        Path file = ConfigLayout.featureFile(directory, XraySettings.FILE);
        if (!Files.exists(file)) plugin.saveResource(ConfigLayout.path(XraySettings.FILE), false);
        var database = plugin.getDatabaseManager();
        if (database == null) throw new IllegalStateException("Xray needs Allium's database");
        try {
            var settings = XraySettings.load(file);
            var history = new OreHistory(database.connectionSource(), database.dialect(), ServerIdentity.load(directory));
            history.migrate();
            StaffFeeds feeds = plugin.getModuleManager().getModule("moderation") instanceof ModerationModule moderation
                    && moderation.isEnabled() ? moderation.feeds() : null;
            service = new XrayService(plugin, history, feeds == null ? new StaffFeeds(plugin) : feeds, settings);
        } catch (IOException | InvalidConfigurationException | SQLException failure) {
            throw new IllegalStateException("Could not initialize Xray", failure);
        }
        service.start();
        plugin.getCommandManager().register(new XrayCommand(plugin, service));
    }

    @Override
    public ReloadCoordinator.Prepared prepareReload(FileConfiguration candidateRoot) throws IOException, InvalidConfigurationException {
        XraySettings next = XraySettings.load(ConfigLayout.featureFile(plugin.getDataFolder().toPath(), XraySettings.FILE));
        return ReloadCoordinator.Prepared.of(() -> service.reload(next));
    }

    @Override
    public void onDisable() {
        if (service != null) service.close();
        service = null;
    }
}
