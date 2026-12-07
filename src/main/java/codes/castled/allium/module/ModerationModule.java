package codes.castled.allium.module;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.moderation.CommandSpyCommand;
import codes.castled.allium.command.moderation.EnderchestCommand;
import codes.castled.allium.command.moderation.InvseeCommand;
import codes.castled.allium.command.moderation.MuteCommand;
import codes.castled.allium.command.moderation.MutesCommand;
import codes.castled.allium.command.moderation.SpectateCommand;
import codes.castled.allium.command.moderation.SpyCommand;
import codes.castled.allium.command.moderation.UnmuteCommand;
import codes.castled.allium.command.moderation.VanishCommand;
import codes.castled.allium.core.AbstractModule;
import codes.castled.allium.moderation.InspectionService;
import codes.castled.allium.moderation.ModerationRepository;
import codes.castled.allium.moderation.ModerationService;
import codes.castled.allium.moderation.DisciplineService;
import codes.castled.allium.moderation.StaffSpyService;
import codes.castled.allium.command.moderation.DisciplineCommand;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.storage.SqlDialect;

import java.sql.SQLException;
import java.util.concurrent.Executor;

/**
 * Moderation module: {@code /vanish}, {@code /mute}, {@code /unmute}, {@code /mutes},
 * discipline commands, and inventory/enderchest inspection ({@code /invsee}, {@code /enderchest}).
 */
public final class ModerationModule extends AbstractModule {

    private ModerationRepository repository;
    private ModerationService moderation;
    private DisciplineService discipline;
    private InspectionService inspection;
    private StaffSpyService spy;
    private codes.castled.allium.discord.StaffFeeds feeds;
    private codes.castled.allium.moderation.ReportService reports;

    private codes.castled.allium.moderation.ServerAccess access;

    public ModerationModule(PluginStart plugin) {
        super(plugin);
    }

    @Override
    public String getName() {
        return "moderation";
    }

    @Override
    public void onEnable() {
        SqlDialect dialect = plugin.getDatabaseManager().dialect();
        repository = new ModerationRepository(
                plugin.getDatabaseManager().connectionSource(),
                dialect,
                System::currentTimeMillis
        );
        try {
            repository.migrate();
        } catch (SQLException e) {
            throw new IllegalStateException("moderation storage is unavailable: " + e.getMessage(), e);
        }

        int workers = dialect == SqlDialect.MYSQL ? 2 : 1;
        Executor storagePool = plugin.getScheduler().boundedPool("Allium-Moderation", workers, 512);
        moderation = new ModerationService(plugin, repository, storagePool, System::currentTimeMillis);
        try {
            moderation.enable();
        } catch (SQLException e) {
            throw new IllegalStateException("moderation state could not be loaded: " + e.getMessage(), e);
        }

        if (plugin.getModuleManager().getModule("messaging") instanceof MessagingModule messagingModule
                && messagingModule.messaging() != null) {
            messagingModule.messaging().setVanishSource(moderation);
            messagingModule.messaging().setMuteSource(moderation);
        }

        Executor disciplinePool = plugin.getScheduler().boundedPool("Allium-Discipline", 1, 512);
        discipline = new DisciplineService(plugin, repository, disciplinePool, System::currentTimeMillis);
        try {
            discipline.enable();
        } catch (Exception failure) {
            discipline.disable();
            throw new IllegalStateException("discipline enforcement could not initialize", failure);
        }
        moderation.setActionPolicy(discipline::authorizeAction);
        feeds = new codes.castled.allium.discord.StaffFeeds(plugin);
        moderation.setNotices(feeds::moderation);
        discipline.setNotices(feeds::moderation);
        reports = new codes.castled.allium.moderation.ReportService(plugin, repository, feeds, storagePool, System::currentTimeMillis);
        for (var spec : CoreCommandSpecs.DISCIPLINE_SPECS) {
            plugin.getCommandManager().register(new DisciplineCommand(plugin, discipline, spec));
        }

        Executor inspectionPool = plugin.getScheduler().boundedPool("Allium-Inspection", 1, 256);
        inspection = new InspectionService(plugin, repository, discipline, inspectionPool);
        inspection.enable();

        spy = new StaffSpyService(plugin);
        spy.enable();

        plugin.getCommandManager().register(new VanishCommand(plugin, moderation));
        plugin.getCommandManager().register(new MuteCommand(plugin, moderation));
        plugin.getCommandManager().register(new UnmuteCommand(plugin, moderation));
        plugin.getCommandManager().register(new MutesCommand(plugin, moderation));
        plugin.getCommandManager().register(new InvseeCommand(plugin, inspection));
        plugin.getCommandManager().register(new EnderchestCommand(plugin, inspection));
        plugin.getCommandManager().register(new CommandSpyCommand(plugin, spy));
        plugin.getCommandManager().register(new SpyCommand(plugin, spy));
        plugin.getCommandManager().register(new SpectateCommand(plugin, spy));
        plugin.getCommandManager().register(codes.castled.allium.command.moderation.ReportCommand.report(plugin, reports));
        plugin.getCommandManager().register(codes.castled.allium.command.moderation.ReportCommand.escalate(plugin, reports));
        plugin.getCommandManager().register(codes.castled.allium.command.moderation.ReportCommand.helpop(plugin, reports));
        access = new codes.castled.allium.moderation.ServerAccess(plugin);
        access.load();
        if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null) {
            plugin.getServer().getPluginManager().registerEvents(access, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        }
        for (var mode : codes.castled.allium.moderation.ServerAccess.Mode.values()) {
            plugin.getCommandManager().register(new codes.castled.allium.command.moderation.ServerAccessCommand(plugin, access, mode));
        }
        plugin.logger().info("Moderation enabled: /vanish, /mute, /unmute, /mutes, /invsee, /enderchest, /commandspy, /spy, /spectate,"
                + " /report, /escalate, /helpop, /lockdown, /maintenance.");
        java.util.List<String> discordFeeds = new java.util.ArrayList<>();
        for (var feed : codes.castled.allium.discord.DiscordFeeds.Feed.values()) {
            var route = feeds.settings().route(feed);
            if (route.enabled()) discordFeeds.add(feed.key() + (route.channel().isEmpty() ? " (webhook)" : " (" + route.channel() + ")"));
        }
        plugin.logger().info(discordFeeds.isEmpty() ? "No Discord staff feeds are set up (discord.channels in modules/moderation.yml)."
                : "Discord staff feeds: " + String.join(", ", discordFeeds) + ".");
    }

    @Override
    public void onDisable() {
        if (access != null) {
            org.bukkit.event.HandlerList.unregisterAll(access);
            access = null;
        }
        if (plugin.getModuleManager().getModule("messaging") instanceof MessagingModule messagingModule
                && messagingModule.messaging() != null) {
            messagingModule.messaging().setVanishSource(null);
            messagingModule.messaging().setMuteSource(null);
        }
        if (spy != null) {
            spy.disable();
        }
        if (inspection != null) {
            inspection.disable();
        }
        if (discipline != null) {
            discipline.setNotices(null);
            discipline.disable();
        }
        if (moderation != null) {
            moderation.setNotices(null);
            moderation.disable();
        }
    }

    public codes.castled.allium.discord.StaffFeeds feeds() {
        return feeds;
    }

    public codes.castled.allium.moderation.ReportService reports() {
        return reports;
    }

    /** Re-reads {@code discord:} and {@code moderation.reports}. */
    public void reloadFeeds() {
        if (feeds != null) feeds.reload();
        if (reports != null) reports.reloadSettings();
    }

    public codes.castled.allium.moderation.ServerAccess access() {
        return access;
    }

    public ModerationService moderation() {
        return moderation;
    }

    public DisciplineService discipline() {
        return discipline;
    }

    public InspectionService inspection() {
        return inspection;
    }

    public StaffSpyService spy() {
        return spy;
    }

    public ModerationRepository repository() {
        return repository;
    }

    @Override
    public int reloadOrder() {
        return 70;
    }

    @Override
    public codes.castled.allium.config.ReloadCoordinator.Prepared prepareReload(org.bukkit.configuration.file.FileConfiguration candidateRoot) {
        if (moderation == null) return null;
        return codes.castled.allium.config.ReloadCoordinator.Prepared.of(() -> {
            moderation.reloadSettings();
            if (discipline != null) discipline.reloadSettings();
            if (inspection != null) inspection.reloadSettings();
            reloadFeeds();
        });
    }
}
