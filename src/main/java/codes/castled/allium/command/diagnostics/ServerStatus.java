package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.core.AbstractModule;
import codes.castled.allium.message.Messages;
import codes.castled.allium.moderation.DurationParser;
import codes.castled.allium.moderation.ServerAccess;
import codes.castled.allium.module.ModerationModule;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

/** {@code /core status}: Allium's version, modules, addons, storage, hooks, debug lines, server access and updates. */
public final class ServerStatus {

    record Facts(String version, String server, String minecraft, String java, long uptimeMillis,
                 List<String> modulesOn, List<String> modulesOff, List<String> modulesFailed,
                 List<String> addons, String storage, List<String> hooks, List<String> debug,
                 @Nullable ServerAccess.Active lockdown, @Nullable ServerAccess.Active maintenance,
                 @Nullable String update, @Nullable String staged, int players, List<String> worlds, long now) {}

    private ServerStatus() {
    }

    /** Reads everything on the calling thread; nothing here touches storage or the network. */
    static Facts facts(PluginStart plugin) {
        var server = plugin.getServer();
        List<String> on = new ArrayList<>(), off = new ArrayList<>(), failed = new ArrayList<>();
        for (var module : plugin.getModuleManager().getModules().entrySet()) {
            AbstractModule value = module.getValue();
            if (value.isEnabled()) on.add(module.getKey());
            else if (plugin.getConfig().getBoolean("modules." + module.getKey(), true)) failed.add(module.getKey());
            else off.add(module.getKey());
        }
        List<String> addons = new ArrayList<>();
        var manager = plugin.getAddonManager();
        var api = plugin.getAddonApi();
        if (manager != null && api != null) {
            for (var addon : manager.installed().values()) {
                if (api.isLoaded(addon.name())) addons.add(addon.name() + " " + addon.version());
            }
        }
        List<String> hooks = new ArrayList<>();
        for (String name : plugin.getDescription().getSoftDepend()) {
            if (server.getPluginManager().isPluginEnabled(name)) hooks.add(name);
        }
        List<String> debug = new ArrayList<>();
        for (String type : AlliumLogger.DEBUG_TYPES) if (plugin.logger().debugging(type)) debug.add(type);
        ServerAccess access = plugin.getModuleManager().getModule("moderation") instanceof ModerationModule moderation
                && moderation.isEnabled() ? moderation.access() : null;
        String update = null, staged = null;
        if (plugin.getUpdateManager() != null && plugin.getUpdateManager().service() != null) {
            var service = plugin.getUpdateManager().service();
            var latest = service.latest();
            update = latest == null ? null : latest.version.toString();
            staged = service.staged();
        }
        String storage = plugin.getDatabaseManager() == null || plugin.getDatabaseManager().getType() == null ? "-"
                : switch (plugin.getDatabaseManager().getType()) {
                    case MYSQL -> "MySQL";
                    case SQLITE -> "SQLite";
                };
        String bukkit = server.getBukkitVersion();
        return new Facts(plugin.getDescription().getVersion(), server.getName(), bukkit == null ? "?" : bukkit.split("-")[0],
                System.getProperty("java.version"), ManagementFactory.getRuntimeMXBean().getUptime(),
                on, off, failed, addons, storage, hooks, debug,
                access == null ? null : access.active(ServerAccess.Mode.LOCKDOWN),
                access == null ? null : access.active(ServerAccess.Mode.MAINTENANCE),
                update, staged, server.getOnlinePlayers().size(), server.getWorlds().stream().map(World::getName).toList(),
                System.currentTimeMillis());
    }

    static List<Line> lines(Facts facts) {
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(Messages.STATUS_HEADER, "{version}", facts.version(), "{server}", facts.server() + " " + facts.minecraft(),
                "{java}", facts.java(), "{uptime}", DurationParser.formatRemaining(facts.uptimeMillis())));
        String on = String.valueOf(facts.modulesOn().size());
        lines.add(facts.modulesOff().isEmpty() ? new Line(Messages.STATUS_MODULES_ALL, "{count}", on)
                : new Line(Messages.STATUS_MODULES, "{count}", on, "{off}", String.join(", ", facts.modulesOff())));
        if (!facts.modulesFailed().isEmpty()) lines.add(new Line(Messages.STATUS_FAILED, "{modules}", String.join(", ", facts.modulesFailed())));
        if (!facts.addons().isEmpty()) lines.add(new Line(Messages.STATUS_ADDONS, "{addons}", String.join(", ", facts.addons())));
        lines.add(new Line(Messages.STATUS_STORAGE, "{storage}", facts.storage()));
        if (!facts.hooks().isEmpty()) lines.add(new Line(Messages.STATUS_HOOKS, "{plugins}", String.join(", ", facts.hooks())));
        if (!facts.debug().isEmpty()) lines.add(new Line(Messages.STATUS_DEBUG, "{types}", String.join(", ", facts.debug())));
        if (facts.lockdown() != null) lines.add(new Line(Messages.STATUS_LOCKDOWN,
                "{duration}", DurationParser.formatRemaining(facts.now() - facts.lockdown().since()), "{by}", facts.lockdown().by()));
        if (facts.maintenance() != null) lines.add(new Line(Messages.STATUS_MAINTENANCE,
                "{duration}", DurationParser.formatRemaining(facts.now() - facts.maintenance().since()), "{by}", facts.maintenance().by()));
        if (facts.staged() != null) lines.add(new Line(Messages.STATUS_UPDATE_STAGED, "{release}", facts.staged()));
        else if (facts.update() != null) lines.add(new Line(Messages.STATUS_UPDATE, "{release}", facts.update()));
        lines.add(new Line(Messages.STATUS_PLAYERS, "{count}", String.valueOf(facts.players()), "{worlds}", String.join(", ", facts.worlds())));
        return lines;
    }

    /** The same facts as plain English for {@code /core dump}, without who turned lockdown or maintenance on. */
    static List<String> plain(Facts facts) {
        List<String> out = new ArrayList<>();
        out.add("Allium: " + facts.version());
        out.add("Server: " + facts.server() + " " + facts.minecraft() + ", Java " + facts.java()
                + ", up " + DurationParser.formatRemaining(facts.uptimeMillis()));
        out.add("Modules on: " + String.join(", ", facts.modulesOn()));
        out.add("Modules off: " + none(facts.modulesOff()));
        out.add("Modules that failed to start: " + none(facts.modulesFailed()));
        out.add("Addons running: " + none(facts.addons()));
        out.add("Storage: " + facts.storage());
        out.add("Hooked plugins: " + none(facts.hooks()));
        out.add("Debug lines: " + none(facts.debug()));
        out.add("Lockdown: " + (facts.lockdown() == null ? "off" : "on for " + DurationParser.formatRemaining(facts.now() - facts.lockdown().since())));
        out.add("Maintenance: " + (facts.maintenance() == null ? "off" : "on for " + DurationParser.formatRemaining(facts.now() - facts.maintenance().since())));
        out.add("Update: " + (facts.staged() != null ? facts.staged() + " is downloaded for the next restart"
                : facts.update() != null ? facts.update() + " is out" : "none known"));
        out.add("Players online: " + facts.players() + "; worlds: " + String.join(", ", facts.worlds()));
        return out;
    }

    private static String none(List<String> values) {
        return values.isEmpty() ? "none" : String.join(", ", values);
    }
}
