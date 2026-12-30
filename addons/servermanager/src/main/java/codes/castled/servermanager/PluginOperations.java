package codes.castled.servermanager;

import codes.castled.allium.api.PluginReload;
import org.bukkit.Server;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.Plugin;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Global tick thread only. A plan never survives a command or captures a plugin between ticks. */
final class PluginOperations {
    enum Result { APPLIED, RESTART_REQUIRED, REJECTED, REQUESTED, NO_HANDLER, DISABLED, UNAVAILABLE, FAILED }

    record Plan(Plugin plugin, PluginReload handler, ReloadCommands.Invocation invocation, PluginCommand command,
                Result refusal) {
        boolean supported() {
            return refusal == null;
        }
    }

    private final Server server;
    private final Logger logger;

    PluginOperations(Server server, Logger logger) {
        this.server = server;
        this.logger = logger;
    }

    List<Plugin> plugins() {
        return Arrays.stream(server.getPluginManager().getPlugins())
                .sorted(Comparator.comparing(Plugin::getName, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    /** Report the loaded code source, including addons, without scanning the plugins folder or printing local paths. */
    static String jarName(Plugin plugin) {
        try {
            var source = plugin.getClass().getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null && source.getLocation().getProtocol().equals("file")) {
                var name = java.nio.file.Path.of(source.getLocation().toURI()).getFileName();
                if (name != null && name.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) return name.toString();
            }
        } catch (java.net.URISyntaxException | IllegalArgumentException | SecurityException ignored) {
            // Custom loaders need not expose a local archive.
        }
        return "—";
    }

    /** Match canonical names, never a provided alias, partial name or JAR path. */
    Plugin find(String name) {
        for (Plugin plugin : server.getPluginManager().getPlugins()) {
            if (plugin.getName().equalsIgnoreCase(name)) return plugin;
        }
        return null;
    }

    List<String> dependents(Plugin target, boolean soft) {
        return plugins().stream().filter(p -> p != target).filter(p -> {
            var description = p.getDescription();
            var names = soft ? description.getSoftDepend() : description.getDepend();
            return names.stream().anyMatch(name -> name.equalsIgnoreCase(target.getName())
                    || target.getDescription().getProvides().stream().anyMatch(name::equalsIgnoreCase));
        }).map(Plugin::getName).toList();
    }

    Plan plan(Plugin target, ReloadCommands approved) {
        if (!target.isEnabled()) return new Plan(target, null, null, null, Result.DISABLED);
        // The highest-priority provider may belong to an entirely different plugin.
        for (var registration : server.getServicesManager().getRegistrations(PluginReload.class)) {
            if (registration.getPlugin() == target) {
                return new Plan(target, registration.getProvider(), null, null, null);
            }
        }
        var invocation = approved.get(target.getName());
        if (invocation == null) return new Plan(target, null, null, null, Result.NO_HANDLER);
        String label = invocation.label();
        PluginCommand command = server.getPluginCommand(target.getName().toLowerCase(Locale.ROOT) + ":" + label);
        if (command == null) command = server.getPluginCommand(label);
        if (command == null || command.getPlugin() != target || !command.isRegistered()) {
            return new Plan(target, null, invocation, null, Result.UNAVAILABLE);
        }
        return new Plan(target, null, invocation, command, null);
    }

    Result reload(Plugin plugin, ReloadCommands approved) {
        if (find(plugin.getName()) != plugin) return Result.UNAVAILABLE;
        Plan plan = plan(plugin, approved);
        if (!plan.supported()) return plan.refusal();
        try {
            Result result;
            if (plan.handler() != null) {
                result = switch (plan.handler().reload()) {
                    case APPLIED -> Result.APPLIED;
                    case RESTART_REQUIRED -> Result.RESTART_REQUIRED;
                    case REJECTED -> Result.REJECTED;
                };
            } else {
                // Execute the checked object directly. Dispatching the bare label could hit a different
                // plugin or alias. Bukkit's true means "handled", not "settings were applied".
                var invocation = plan.invocation();
                var console = server.getConsoleSender();
                if (!plan.command().testPermissionSilent(console)) return Result.REJECTED;
                boolean handled = plan.command().execute(console, invocation.label(),
                        invocation.arguments().toArray(String[]::new));
                result = handled ? Result.REQUESTED : Result.REJECTED;
            }
            return plugin.isEnabled() && find(plugin.getName()) == plugin ? result : Result.FAILED;
        } catch (Exception | LinkageError failure) {
            logger.log(Level.WARNING, "Reload failed for " + plugin.getName(), failure);
            return Result.FAILED;
        }
    }
}
