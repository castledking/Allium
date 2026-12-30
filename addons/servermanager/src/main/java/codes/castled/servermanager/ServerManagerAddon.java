package codes.castled.servermanager;

import codes.castled.ServerManager.plugins.DependencyGraph;
import codes.castled.allium.api.AddonCommands;
import codes.castled.allium.api.AddonConnection;
import codes.castled.allium.api.AlliumAddon;
import codes.castled.allium.api.PluginReload;
import codes.castled.allium.command.spec.CommandMessageKeys;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.servermanager.watch.UpstreamWatches;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public abstract class ServerManagerAddon extends AlliumAddon {
    protected ServerManagerAddon() {
        // Import selected standalone settings without taking the original folder away.
        super(false);
    }

    protected abstract boolean handleExtension(CommandSender sender, String[] args);
    protected abstract List<String> completeExtension(CommandSender sender, String[] args);
    protected abstract boolean reloadExtension();

    private static final String ADMIN = "allium.servermanager.admin";
    private static final String VIEW = "allium.servermanager.pluginmanager.view";
    private static final String MANAGE = "allium.servermanager.pluginmanager.admin";
    private static final String WATCH = "allium.servermanager.watch";
    private static final int PAGE_SIZE = 12;
    private final List<Permission> registered = new ArrayList<>();
    private final Set<String> pending = ConcurrentHashMap.newKeySet();
    private PluginOperations operations;
    private ReloadCommands approved = ReloadCommands.EMPTY;
    private volatile YamlConfiguration messages;
    private YamlConfiguration defaults;
    private volatile UpstreamWatches watches;
    private record PluginChoice(String name, boolean enabled) {}
    private volatile List<PluginChoice> pluginChoices = List.of();

    // A Folia player's tab completion must not walk the global plugin registry.
    protected final void refreshPluginChoices() {
        pluginChoices = operations.plugins().stream()
                .map(plugin -> new PluginChoice(plugin.getName(), plugin.isEnabled())).toList();
    }

    protected final List<String> cachedPluginNames() {
        return pluginChoices.stream().map(PluginChoice::name).toList();
    }

    @Override
    protected void onAddonEnable(AddonConnection connection) {
        operations = new PluginOperations(getServer(), getLogger());
        for (Permission permission : getDescription().getPermissions()) {
            var manager = getServer().getPluginManager();
            if (manager.getPermission(permission.getName()) == null) {
                manager.addPermission(permission);
                registered.add(permission);
            }
        }
        for (String file : List.of("reloads.yml", "messages.yml")) {
            if (!java.nio.file.Files.exists(getDataFolder().toPath().resolve(file))) saveResource(file, false);
        }
        try (var reader = new InputStreamReader(getResource("messages.yml"), StandardCharsets.UTF_8)) {
            defaults = YamlConfiguration.loadConfiguration(reader);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Cannot read bundled messages", failure);
        }
        messages = defaults;
        reloadSettings();
        getServer().getServicesManager().register(PluginReload.class, this::reloadSettings, this, ServicePriority.Normal);
        connection.commands().register(new CommandSpec("sm", "servermanager", "servermanager", List.of("servermanager", "asm", "alliumsm"),
                "Manage files, console, plugins and upstream watches", "/sm <editor|edit|console|pm|watch|reload>",
                "/sm <editor|edit|console|pm|watch|reload>", "allium.servermanager.use", null, List.of(), List.of(),
                CommandMessageKeys.ofOutcomes(Map.of())), this::command, this::complete);
    }

    private PluginReload.Outcome reloadSettings() {
        try {
            var folder = getDataFolder().toPath();
            var next = ReloadCommands.read(folder.resolve("reloads.yml"));
            var text = new YamlConfiguration();
            text.load(folder.resolve("messages.yml").toFile());
            text.setDefaults(defaults);
            boolean restart;
            if (watches == null) {
                var candidate = new UpstreamWatches(this, allium(), allium()::alert);
                try {
                    candidate.start();
                    restart = reloadExtension();
                } catch (RuntimeException failure) {
                    candidate.close();
                    throw failure;
                }
                watches = candidate;
            } else {
                restart = watches.reload(this::reloadExtension);
            }
            approved = next;
            messages = text;
            return restart ? PluginReload.Outcome.RESTART_REQUIRED : PluginReload.Outcome.APPLIED;
        } catch (Exception error) {
            getLogger().warning("Rejected ServerManager settings. Keeping the previous configuration. " + error.getMessage());
            return PluginReload.Outcome.REJECTED;
        }
    }

    @Override
    protected void onAddonDisable() {
        if (watches != null) watches.close();
        watches = null;
        pending.clear();
        registered.forEach(getServer().getPluginManager()::removePermission);
        registered.clear();
        getServer().getServicesManager().unregisterAll(this);
    }

    // Permissions and sender identity belong to the sender. Plugin state, including console
    // commands on Folia, belongs to the global scheduler. AddonText sends replies on the owner.
    private static String[] arguments(AddonCommands.Context context) {
        String[] args = context.args();
        if (args.length < 2 || !args[0].equalsIgnoreCase("pm")) return args;
        String action = switch (args[1].toLowerCase(Locale.ROOT)) {
            case "l" -> "list";
            case "i" -> "info";
            case "re" -> "reload";
            default -> null;
        };
        if (action == null) return args;
        String[] expanded = args.clone();
        expanded[1] = action;
        return expanded;
    }

    private void command(AddonCommands.Context context) {
        CommandSender sender = context.sender();
        String[] args = arguments(context);
        if (handleExtension(sender, args)) return;
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            request(sender, getName());
        } else if (args.length > 0 && args[0].equalsIgnoreCase("watch")) {
            if (!allowed(sender, WATCH)) return;
            String[] tail = Arrays.copyOfRange(args, 1, args.length);
            global(() -> {
                if (watches == null) say(sender, "watches-unavailable");
                else watches.command(sender, tail);
            });
        } else if (args.length >= 2 && args[0].equalsIgnoreCase("pm")) {
            String action = args[1].toLowerCase(Locale.ROOT);
            if (action.equals("reload") && args.length == 3) {
                request(sender, args[2]);
            } else if (action.equals("list") && args.length <= 3) {
                if (allowed(sender, VIEW)) global(() -> list(sender, args.length == 3 ? args[2] : "1"));
            } else if ((action.equals("info") || action.equals("deps")) && args.length == 3) {
                if (allowed(sender, VIEW)) global(() -> info(sender, args[2]));
            } else help(sender);
        } else help(sender);
    }

    private boolean allowed(CommandSender sender, String permission) {
        if (sender.hasPermission(permission)) return true;
        say(sender, "denied");
        return false;
    }

    private void help(CommandSender sender) {
        if (!sender.hasPermission(VIEW) && !sender.hasPermission(WATCH) && !sender.hasPermission(ADMIN)) {
            return;
        }
        if (sender.hasPermission(VIEW)) say(sender, "help-pm");
        if (sender.hasPermission(MANAGE)) say(sender, "help-reload");
        if (sender.hasPermission(WATCH)) say(sender, "help-watch");
        if (sender.hasPermission(ADMIN)) say(sender, "help-settings");
    }

    private boolean global(Runnable work) {
        var scheduler = allium().scheduler();
        if (!scheduler.isServerThread()) return scheduler.runOnServer(work) != TaskHandle.NONE;
        work.run();
        return true;
    }

    protected final void request(CommandSender sender, String name) {
        if (!allowed(sender, name.equalsIgnoreCase(getName()) ? ADMIN : MANAGE)) return;
        String actor = sender.getName();
        String key = name.toLowerCase(Locale.ROOT);
        if (!pending.add(key)) {
            say(sender, "busy");
            return;
        }
        if (!global(() -> {
            try {
                Plugin target = operations.find(name);
                if (target == null) {
                    say(sender, "not-found");
                    return;
                }
                var result = operations.reload(target, approved);
                allium().alert(actor + " requested a reload of " + target.getName() + " · "
                        + result.name().toLowerCase(Locale.ROOT).replace('_', ' '));
                outcome(sender, target, result);
            } finally {
                pending.remove(key);
            }
        })) pending.remove(key);
    }

    private void outcome(CommandSender sender, Plugin target, PluginOperations.Result result) {
        var invocation = approved.get(target.getName());
        say(sender, result.name().toLowerCase(Locale.ROOT), "plugin", target.getName(),
                "command", invocation == null ? "" : invocation.display());
    }

    private String platform() {
        String name = getServer().getName();
        return allium().isFolia() && !name.equalsIgnoreCase("Folia") ? name + " (Folia)" : name;
    }

    private void list(CommandSender sender, String raw) {
        List<Plugin> plugins = operations.plugins();
        int pages = Math.max(1, (plugins.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = raw.matches("[0-9]{1,6}") ? Integer.parseInt(raw) : 0;
        if (page < 1 || page > pages) {
            say(sender, "page", "pages", pages);
            return;
        }
        say(sender, "list", "platform", platform(), "count", plugins.size(), "page", page, "pages", pages);
        var names = new ArrayList<String>();
        var graph = new DependencyGraph(plugins);
        for (var plugin : plugins.subList((page - 1) * PAGE_SIZE, Math.min(page * PAGE_SIZE, plugins.size()))) {
            var plan = operations.plan(plugin, approved);
            String color = !plugin.isEnabled() ? "&c" : plan.handler() != null ? "&a" : plan.supported() ? "&b" : "&7";
            var missing = graph.unavailableDependencies(plugin.getDescription().getDepend());
            names.add(color + plugin.getName() + " &8v" + plugin.getDescription().getVersion()
                    + (missing.isEmpty() ? "" : " &c[" + String.join(", ", missing) + " missing]"));
        }
        allium().text().send(sender, String.join("&8, ", names));
    }

    private void info(CommandSender sender, String name) {
        Plugin target = operations.find(name);
        if (target == null) {
            say(sender, "not-found");
            return;
        }
        var description = target.getDescription();
        say(sender, "info", "plugin", target.getName(), "version", description.getVersion(),
                "platform", platform(), "state", target.isEnabled() ? "&aenabled" : "&cdisabled");
        say(sender, "source", "jar", PluginOperations.jarName(target),
                "loader", target.getClass().getClassLoader().getClass().getSimpleName());
        if (!description.getProvides().isEmpty()) say(sender, "provides", "names", names(description.getProvides()));
        say(sender, "dependencies", "requires", names(description.getDepend()), "optional", names(description.getSoftDepend()));
        var missing = new DependencyGraph(operations.plugins()).unavailableDependencies(description.getDepend());
        if (!missing.isEmpty()) say(sender, "missing", "names", String.join(", ", missing));
        say(sender, "dependents", "hard", names(operations.dependents(target, false)), "soft", names(operations.dependents(target, true)));
        var plan = operations.plan(target, approved);
        if (!plan.supported()) outcome(sender, target, plan.refusal());
        else if (plan.handler() != null) say(sender, "handler", "plugin", target.getName());
        else say(sender, "command", "plugin", target.getName(), "command", plan.invocation().display());
    }

    private static String names(List<String> names) {
        return names.isEmpty() ? "—" : String.join(", ", names);
    }

    private void say(CommandSender sender, String key, Object... replacements) {
        String line = messages.getString("prefix", "") + messages.getString(key, key);
        for (int i = 0; i < replacements.length; i += 2) {
            line = line.replace("{" + replacements[i] + "}", replacements[i + 1].toString());
        }
        allium().text().send(sender, line);
    }

    private List<String> complete(AddonCommands.Context context) {
        String[] args = arguments(context);
        CommandSender sender = context.sender();
        List<String> choices = new ArrayList<>(completeExtension(sender, args));
        if (args.length <= 1) {
            if (sender.hasPermission(VIEW)) choices.add("pm");
            if (sender.hasPermission(WATCH)) choices.add("watch");
            if (sender.hasPermission(ADMIN)) choices.add("reload");
        } else if (args[0].equalsIgnoreCase("watch") && sender.hasPermission(WATCH)) {
            var current = watches;
            return current == null ? List.of() : current.complete(Arrays.copyOfRange(args, 1, args.length));
        } else if (args[0].equalsIgnoreCase("pm") && sender.hasPermission(VIEW)) {
            if (args.length == 2) {
                choices.addAll(List.of("list", "info", "deps"));
                if (sender.hasPermission(MANAGE)) choices.add("reload");
            } else if (args.length == 3) {
                boolean reload = args[1].equalsIgnoreCase("reload") && sender.hasPermission(MANAGE);
                if (reload || args[1].equalsIgnoreCase("info") || args[1].equalsIgnoreCase("deps")) {
                    if (allium().scheduler().isServerThread()) refreshPluginChoices();
                    for (var plugin : pluginChoices) {
                        if (reload && (!plugin.enabled() || plugin.name().equals(getName()) && !sender.hasPermission(ADMIN))) continue;
                        choices.add(plugin.name());
                    }
                }
            }
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return choices.stream().distinct().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
