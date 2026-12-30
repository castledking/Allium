package codes.castled.allium.module;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.BlockToolCommand;
import codes.castled.allium.command.essentials.BurnCommand;
import codes.castled.allium.command.essentials.BookCommand;
import codes.castled.allium.command.essentials.CondenseCommand;
import codes.castled.allium.command.essentials.EditSignCommand;
import codes.castled.allium.command.essentials.UnlimitedCommand;
import codes.castled.allium.command.essentials.ClearInventoryCommand;
import codes.castled.allium.command.essentials.EnchantCommand;
import codes.castled.allium.command.essentials.DyeCommand;
import codes.castled.allium.command.essentials.ExtCommand;
import codes.castled.allium.command.essentials.FeedCommand;
import codes.castled.allium.command.essentials.FlyCommand;
import codes.castled.allium.command.essentials.GamemodeCommand;
import codes.castled.allium.command.essentials.GcCommand;
import codes.castled.allium.command.essentials.GodCommand;
import codes.castled.allium.command.essentials.HatCommand;
import codes.castled.allium.command.essentials.HealCommand;
import codes.castled.allium.command.essentials.ItemDbCommand;
import codes.castled.allium.command.essentials.MoreCommand;
import codes.castled.allium.command.essentials.NvCommand;
import codes.castled.allium.command.essentials.PingCommand;
import codes.castled.allium.command.essentials.PlayerUtilityCommand;
import codes.castled.allium.command.essentials.SkullCommand;
import codes.castled.allium.command.essentials.SmiteCommand;
import codes.castled.allium.command.essentials.SpeedCommand;
import codes.castled.allium.command.essentials.ScaleCommand;
import codes.castled.allium.command.essentials.TimeCommand;
import codes.castled.allium.command.essentials.TimePauseCoordinator;
import codes.castled.allium.command.essentials.UtilityCommand;
import codes.castled.allium.command.essentials.WeatherCommand;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.core.AbstractModule;
import codes.castled.allium.item.ArmorDyes;
import codes.castled.allium.item.library.SkullProfiles;
import codes.castled.allium.player.PendingGamemodes;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;

import java.util.UUID;

public final class EssentialsModule extends AbstractModule {

    private volatile PendingGamemodes pendingGamemodes;

    /** CreativeManager checks this before restoring a player's previous mode on join. */
    public boolean hasPendingGamemode(UUID player) {
        PendingGamemodes pending = pendingGamemodes;
        return pending != null && pending.has(player);
    }

    private codes.castled.allium.player.FlightRestoration flights;
    public codes.castled.allium.player.FlightRestoration flights(){return flights;}
    private TimePauseCoordinator timePauseCoordinator;
    private UtilityCommand.DisposalListener disposalListener;
    private UnlimitedCommand unlimited;
    private codes.castled.allium.command.essentials.LoreClipboard loreClipboard;
    private codes.castled.allium.command.essentials.XpBottleCommand xpBottle;
    private codes.castled.allium.command.essentials.MotdOnJoin motdOnJoin;
    private codes.castled.allium.command.essentials.ActionBarMessageCommand actionBarMessages;
    private codes.castled.allium.player.TimedFlight timedFlight;
    private codes.castled.allium.glow.GlowService glow;
    private ArmorDyes armorDyes;
    private codes.castled.allium.recipe.RecipeViewer recipes;
    private codes.castled.allium.economy.PaidCommandService paidCommands;
    private codes.castled.allium.player.PvpService pvp;

    public codes.castled.allium.economy.PaidCommandService paidCommands() {
        return paidCommands;
    }

    public codes.castled.allium.player.PvpService pvp() {
        return pvp;
    }

    /** Glow colours (/glow, spectator and restricted-creative glow). */
    public codes.castled.allium.glow.GlowService glow() {
        return glow;
    }

    /** Timed flight (legacy tfly); null when its storage could not start. */
    public codes.castled.allium.player.TimedFlight timedFlight() {
        return timedFlight;
    }

    private codes.castled.allium.player.TimedFlight startTimedFlight() {
        if (plugin.getDatabaseManager() == null) {
            return null;
        }
        try {
            var repository = new codes.castled.allium.flight.FlightTimeRepository(plugin.getDatabaseManager().connectionSource(),
                    plugin.getDatabaseManager().dialect(), System::currentTimeMillis);
            repository.migrate();
            var service = new codes.castled.allium.player.TimedFlight(plugin, repository,
                    plugin.getScheduler().boundedPool("Allium-Flight", 1, 1024), flights);
            service.enable();
            return service;
        } catch (java.sql.SQLException | RuntimeException failed) {
            plugin.logger().warning("Timed flight is unavailable: its storage could not start (" + failed.getMessage() + ").");
            return null;
        }
    }
    private codes.castled.allium.broadcast.BroadcastService broadcasts;
    private codes.castled.allium.command.essentials.CustomTextCommandRegistry customTextCommands;

    /** Re-reads the timed broadcast, custom.txt commands, and timed flight settings ({@code /allium reload}). */
    public void reloadSettings() {
        if (broadcasts != null) {
            broadcasts.reload();
        }
        if (customTextCommands != null) {
            customTextCommands.sync();
        }
        if (timedFlight != null) {
            timedFlight.reload();
        }
        if (glow != null) {
            glow.reload();
        }
        if (pvp != null) {
            pvp.reloadSettings();
        }
    }
    private SkullProfiles fallbackSkulls;

    public EssentialsModule(PluginStart plugin) {
        super(plugin);
    }

    @Override
    public String getName() {
        return "essentials";
    }

    @Override
    public void onEnable() {
        flights=new codes.castled.allium.player.FlightRestoration(plugin);flights.enable();
        timedFlight=startTimedFlight();
        paidCommands=startPaidCommands();
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.ToggleSlowFallCommand(flights));
        timePauseCoordinator = new TimePauseCoordinator(plugin);
        disposalListener = new UtilityCommand.DisposalListener();
        if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null) {
            plugin.getServer().getPluginManager().registerEvents(disposalListener, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        }

        for (var spec : CoreCommandSpecs.UTILITY_SPECS) {
            plugin.getCommandManager().register(new UtilityCommand(plugin, spec, () -> paidCommands));
        }
        plugin.getCommandManager().register(new HealCommand(plugin, () -> paidCommands));
        plugin.getCommandManager().register(new FeedCommand(plugin, () -> paidCommands));
        plugin.getCommandManager().register(new FlyCommand(plugin, () -> timedFlight));
        plugin.getCommandManager().register(new GodCommand(plugin));
        pvp = new codes.castled.allium.player.PvpService(plugin);
        pvp.enable();
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.PvpCommand(plugin));
        pendingGamemodes = PendingGamemodes.start(plugin);
        plugin.getCommandManager().register(new GamemodeCommand(plugin, pendingGamemodes));

        plugin.getCommandManager().register(new SpeedCommand(plugin));
        plugin.getCommandManager().register(new ScaleCommand(plugin));
        plugin.getCommandManager().register(new PingCommand(plugin));
        for (var action : PlayerUtilityCommand.Action.values()) {
            plugin.getCommandManager().register(new PlayerUtilityCommand(plugin, action));
        }
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.CoordsCommand(plugin));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.CompassCommand(plugin));
        glow = new codes.castled.allium.glow.GlowService(plugin);
        glow.enable();
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.GlowCommand(plugin, () -> glow));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.SpectatorGlowCommand(plugin, () -> glow));
        plugin.getCommandManager().register(new ExtCommand(plugin, () -> paidCommands));
        plugin.getCommandManager().register(new BurnCommand(plugin));
        plugin.getCommandManager().register(new BlockToolCommand(plugin, BlockToolCommand.BREAK));
        plugin.getCommandManager().register(new BlockToolCommand(plugin, BlockToolCommand.SPAWNER));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.TreeCommand(plugin,
                codes.castled.allium.command.essentials.TreeCommand.TREE));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.TreeCommand(plugin,
                codes.castled.allium.command.essentials.TreeCommand.BIG_TREE));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.RemoveCommand(plugin));
        plugin.getCommandManager().register(new CondenseCommand(plugin));
        plugin.getCommandManager().register(new BookCommand(plugin));
        plugin.getCommandManager().register(new EditSignCommand(plugin));
        unlimited = new UnlimitedCommand(plugin);
        plugin.getCommandManager().register(unlimited);
        if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null) {
            plugin.getServer().getPluginManager().registerEvents(unlimited, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        }
        plugin.getCommandManager().register(new SmiteCommand(plugin));
        recipes = new codes.castled.allium.recipe.RecipeViewer(plugin);
        if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null) recipes.enable();
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.RecipeCommand(plugin, () -> recipes));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.PotionCommand(plugin));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.FireworkCommand(plugin));
        plugin.getCommandManager().register(new NvCommand(plugin));
        var clearInventory = new ClearInventoryCommand(plugin);
        plugin.getCommandManager().register(clearInventory);
        plugin.getCommandManager().register(clearInventory.confirmationToggle());
        plugin.getCommandManager().register(new MoreCommand(plugin));
        plugin.getCommandManager().register(new HatCommand(plugin, () -> paidCommands));
        plugin.getCommandManager().register(new SkullCommand(plugin, this::resolveSkullProfiles));
        plugin.getCommandManager().register(new ItemDbCommand(plugin));
        plugin.getCommandManager().register(new GcCommand(plugin, timePauseCoordinator));
        plugin.getCommandManager().register(new TimeCommand(plugin, CoreCommandSpecs.TIME, timePauseCoordinator));
        plugin.getCommandManager().register(new TimeCommand(plugin, CoreCommandSpecs.DAY, timePauseCoordinator));
        plugin.getCommandManager().register(new TimeCommand(plugin, CoreCommandSpecs.NIGHT, timePauseCoordinator));
        plugin.getCommandManager().register(new WeatherCommand(plugin));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.PlayerTimeCommand(plugin));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.PlayerWeatherCommand(plugin));
        plugin.getCommandManager().register(new EnchantCommand(plugin));
        armorDyes = new ArmorDyes(plugin);
        armorDyes.start();
        plugin.getCommandManager().register(new DyeCommand(plugin, armorDyes));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.ItemFlagCommand(plugin));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.ItemTextCommand(plugin, CoreCommandSpecs.RENAME));
        loreClipboard = new codes.castled.allium.command.essentials.LoreClipboard();
        if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null) {
            plugin.getServer().getPluginManager().registerEvents(loreClipboard, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        }
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.ItemTextCommand(plugin, CoreCommandSpecs.LORE, loreClipboard));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.XpCommand(plugin));
        xpBottle = new codes.castled.allium.command.essentials.XpBottleCommand(plugin);
        plugin.getCommandManager().register(xpBottle);
        if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null) {
            plugin.getServer().getPluginManager().registerEvents(xpBottle, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        }
        var motd = codes.castled.allium.command.essentials.TextFileCommand.motd(plugin);
        var info = codes.castled.allium.command.essentials.TextFileCommand.info(plugin);
        var customText = codes.castled.allium.command.essentials.TextFileCommand.customText(plugin);
        for (var textFile : java.util.List.of(info, customText, motd,
                codes.castled.allium.command.essentials.TextFileCommand.rules(plugin))) {
            textFile.installDefault();
            plugin.getCommandManager().register(textFile);
        }
        customTextCommands = new codes.castled.allium.command.essentials.CustomTextCommandRegistry(plugin, customText);
        customTextCommands.install();
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.InformCommand(plugin, info));
        claimAbout();
        broadcasts = new codes.castled.allium.broadcast.BroadcastService(plugin);
        broadcasts.start();
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.BroadcastCommand(plugin, CoreCommandSpecs.BROADCAST, broadcasts));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.SudoCommand(plugin));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.BroadcastCommand(plugin, CoreCommandSpecs.BROADCASTWORLD, broadcasts));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.ThunderCommand(plugin));
        actionBarMessages = new codes.castled.allium.command.essentials.ActionBarMessageCommand(plugin);
        plugin.getCommandManager().register(actionBarMessages);
        if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null) {
            plugin.getServer().getPluginManager().registerEvents(actionBarMessages, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        }
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.BroadcastCommand(plugin, CoreCommandSpecs.BROADCASTS, broadcasts));
        plugin.getCommandManager().register(new codes.castled.allium.command.essentials.SpawnMobCommand(plugin));
        motdOnJoin = new codes.castled.allium.command.essentials.MotdOnJoin(plugin, motd);
        if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null) {
            plugin.getServer().getPluginManager().registerEvents(motdOnJoin, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        }
    }

    /** Bukkit's {@code /version} holds {@code /about} as an alias, which would hide {@code /info}'s. */
    private void claimAbout() {
        if (plugin.getServer() == null || !plugin.getCommandManager().getRenderedCommands().containsKey("info")) {
            return;
        }
        var command = plugin.getCommand("info");
        if (command != null && codes.castled.allium.command.CommandMapBridge.claimServerAlias(plugin.getServer(), command, "about")) {
            plugin.logger().info("/about now shows /info; /version and /ver still show the server version.");
        }
    }

    private SkullProfiles resolveSkullProfiles() {
        if (plugin.getModuleManager() != null
                && plugin.getModuleManager().getModule("items") instanceof ItemsModule items
                && items.isEnabled()
                && items.skulls() != null) {
            return items.skulls();
        }
        if (fallbackSkulls == null) {
            fallbackSkulls = new SkullProfiles(
                    Bukkit::getPlayerExact,
                    Bukkit::createPlayerProfile,
                    name -> Bukkit.createPlayerProfile(name).update(),
                    3000L,
                    3_600_000L,
                    256,
                    System::currentTimeMillis,
                    30,
                    profile -> profile.getTextures() != null && profile.getTextures().getSkin() != null,
                    plugin.getScheduler().boundedPool("Allium-EssentialsSkull", SkullProfiles.POOL_THREADS, SkullProfiles.POOL_QUEUE)
            );
        }
        return fallbackSkulls;
    }

    public TimePauseCoordinator timePauseCoordinator() {
        return timePauseCoordinator;
    }

    @Override
    public void onDisable() {
        if (pendingGamemodes != null) {
            pendingGamemodes.close();
            pendingGamemodes = null;
        }
        if (armorDyes != null) {
            armorDyes.close();
            armorDyes = null;
        }
        if (unlimited != null) {
            unlimited.close();
            unlimited = null;
        }
        // Timed flight hands landing fliers to the flight restoration, so it stops first.
        if (timedFlight != null) {
            timedFlight.close();
            timedFlight = null;
        }
        if (paidCommands != null) {
            paidCommands.close();
            paidCommands = null;
        }
        if (pvp != null) {
            pvp.close();
            pvp = null;
        }
        if(glow!=null){glow.close();glow=null;}
        if(recipes!=null){recipes.close();recipes=null;}
        if(flights!=null){flights.close();flights=null;}
        if (disposalListener != null) {
            HandlerList.unregisterAll(disposalListener);
            disposalListener = null;
        }
        if (loreClipboard != null) {
            HandlerList.unregisterAll(loreClipboard);
            loreClipboard = null;
        }
        if (xpBottle != null) {
            HandlerList.unregisterAll(xpBottle);
            xpBottle = null;
        }
        if (motdOnJoin != null) {
            HandlerList.unregisterAll(motdOnJoin);
            motdOnJoin = null;
        }
        if (actionBarMessages != null) {
            HandlerList.unregisterAll(actionBarMessages);
            actionBarMessages = null;
        }
        if (broadcasts != null) {
            broadcasts.stop();
            broadcasts = null;
        }
        if (customTextCommands != null) {
            customTextCommands.unregisterAll();
            customTextCommands = null;
        }
        if (timePauseCoordinator != null) {
            timePauseCoordinator.close();
            timePauseCoordinator = null;
        }
        if (fallbackSkulls != null) {
            fallbackSkulls.close();
            fallbackSkulls = null;
        }
    }

    private codes.castled.allium.economy.PaidCommandService startPaidCommands() {
        codes.castled.allium.economy.CommandCooldownRepository repo = null;
        if (plugin.getDatabaseManager() != null) {
            try {
                repo = new codes.castled.allium.economy.CommandCooldownRepository(
                        plugin.getDatabaseManager().connectionSource(),
                        plugin.getDatabaseManager().dialect(),
                        System::currentTimeMillis);
                repo.migrate();
            } catch (java.sql.SQLException | RuntimeException failed) {
                plugin.logger().warning("Persistent command cooldown storage unavailable (" + failed.getMessage() + "); using in-memory cooldowns.");
                repo = null;
            }
        }
        var pool = plugin.getScheduler() == null ? null : plugin.getScheduler().boundedPool("Allium-PaidCommand", 1, 256);
        var service = new codes.castled.allium.economy.PaidCommandService(plugin, repo, pool, System::currentTimeMillis);
        service.enable();
        return service;
    }

    @Override
    public int reloadOrder() {
        return 100;
    }

    @Override
    public codes.castled.allium.config.ReloadCoordinator.Prepared prepareReload(org.bukkit.configuration.file.FileConfiguration candidateRoot) {
        var policyReload = paidCommands == null ? null : paidCommands.prepareReload(candidateRoot);
        var pvpReload = pvp == null ? null : pvp.prepareReload(candidateRoot);
        return () -> {
            if (policyReload != null) policyReload.publish();
            if (pvpReload != null) pvpReload.publish();
            reloadSettings();
            return java.util.List.of();
        };
    }
}
