package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.CommandManager;
import codes.castled.allium.command.CommandMapBridge;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.customtext.CustomTextDocument;
import codes.castled.allium.scheduler.TaskScheduler;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Registers dynamic server commands declared with {@code !#name,alias} headers in {@code custom.txt}.
 *
 * <p>Runs once all plugins are enabled (and again on {@code /allium reload}). When any requested label
 * collides with an existing command in the server's {@link CommandMap}, registration for that section
 * cancels early without modifying the command map and logs an error to the console.
 */
public final class CustomTextCommandRegistry {
    private static final String VALID_LABEL = "[a-z0-9_-]{1,64}";

    private final PluginStart plugin;
    private final TextFileCommand customText;
    private final Map<String, Command> registered = new LinkedHashMap<>();

    public CustomTextCommandRegistry(PluginStart plugin, TextFileCommand customText) {
        this.plugin = plugin;
        this.customText = customText;
    }

    /** Schedules initial registration once all plugins have enabled so collisions are detected reliably. */
    public void install() {
        TaskScheduler scheduler = plugin.getScheduler();
        if (scheduler == null || plugin.getServer() == null) return;
        scheduler.runOnServerLater(this::sync, TaskScheduler.MILLIS_PER_TICK);
    }

    /** Re-reads {@code custom.txt} and reconciles dynamically registered {@code !#} commands. */
    public synchronized void sync() {
        if (plugin.getServer() == null) return;
        CommandMapBridge.AccessReport access = CommandMapBridge.inspectPlatformAccess(
                plugin.getServer(), msg -> plugin.logger().warning(msg));
        if (access == null || access.commandMap() == null || access.knownCommands() == null) {
            plugin.logger().warning("Could not access the server CommandMap to register !# custom.txt commands.");
            return;
        }
        CustomTextDocument doc = customText.sharedDocument();
        CommandManager cm = plugin.getCommandManager();
        Predicate<String> isDisabled = label -> cm != null && cm.getFamilyPolicy().isDisabled(label);
        boolean changed = syncKnownCommands(
                access.knownCommands(),
                access.commandMap(),
                registered,
                doc,
                isDisabled,
                (section, labels) -> createCommand(section, labels),
                msg -> plugin.logger().severe(msg),
                msg -> plugin.logger().info(msg));
        if (changed) {
            CommandMapBridge.syncCommands(plugin.getServer(), msg -> plugin.logger().warning(msg));
        }
    }

    /** Removes all dynamic {@code !#} commands registered by Allium. */
    public synchronized void unregisterAll() {
        if (plugin.getServer() == null || registered.isEmpty()) {
            registered.clear();
            return;
        }
        CommandMapBridge.AccessReport access = CommandMapBridge.inspectPlatformAccess(
                plugin.getServer(), msg -> plugin.logger().warning(msg));
        if (access != null && access.knownCommands() != null) {
            boolean removed = removeRegistered(access.knownCommands(), registered);
            if (removed) {
                CommandMapBridge.syncCommands(plugin.getServer(), msg -> plugin.logger().warning(msg));
            }
        }
        registered.clear();
    }

    @FunctionalInterface
    interface CommandFactory {
        Command create(String section, List<String> labels);
    }

    /** Pure map-level reconciliation (directly testable without a live CraftServer). */
    static boolean syncKnownCommands(Map<String, Command> knownCommands,
                                     @Nullable CommandMap commandMap,
                                     Map<String, Command> tracked,
                                     @Nullable CustomTextDocument document,
                                     Predicate<String> isDisabled,
                                     CommandFactory factory,
                                     Consumer<String> errorLogger,
                                     Consumer<String> infoLogger) {
        boolean changed = removeRegistered(knownCommands, tracked);
        if (document == null || document.commands().isEmpty()) {
            return changed;
        }
        for (Map.Entry<String, List<String>> entry : document.commands().entrySet()) {
            String section = entry.getKey();
            List<String> rawLabels = entry.getValue();
            if (rawLabels == null || rawLabels.isEmpty()) continue;

            List<String> labels = new ArrayList<>();
            boolean invalid = false;
            for (String raw : rawLabels) {
                String label = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
                if (!label.matches(VALID_LABEL)) {
                    errorLogger.accept("Cannot register custom.txt !#" + section + " command: invalid command name '"
                            + raw + "'. Skipping this section's command registration.");
                    invalid = true;
                    break;
                }
                if (!labels.contains(label)) {
                    labels.add(label);
                }
            }
            if (invalid || labels.isEmpty()) continue;

            // Skip if disabled in disabled-commands
            boolean disabled = false;
            for (String label : labels) {
                if (isDisabled.test(label)) {
                    disabled = true;
                    break;
                }
            }
            if (disabled) continue;

            // Collision check: cancel early if ANY requested label already exists in knownCommands.
            String collidingLabel = null;
            Command collidingCommand = null;
            for (String label : labels) {
                Command existing = knownCommands.get(label);
                if (existing == null) existing = knownCommands.get("allium:" + label);
                if (existing != null) {
                    collidingLabel = label;
                    collidingCommand = existing;
                    break;
                }
            }
            // The bundled example is a fallback for servers without Allium's Voting addon.
            if ("vote".equals(collidingLabel) && labels.equals(List.of("vote", "voting"))
                    && collidingCommand instanceof PluginIdentifiableCommand owned
                    && owned.getPlugin().getName().equals("Voting")) continue;
            if (collidingLabel != null) {
                errorLogger.accept("Cannot register custom.txt command /" + collidingLabel + " (from !#"
                        + String.join(",", labels) + "): collides with existing command "
                        + describeOwner(collidingCommand) + ". Cancelled registration for !#" + section + ".");
                continue;
            }

            Command cmd = factory.create(section, labels);
            if (commandMap != null) {
                commandMap.register("allium", cmd);
            }
            for (String label : labels) {
                knownCommands.put(label, cmd);
                knownCommands.put("allium:" + label, cmd);
                tracked.put(label, cmd);
                tracked.put("allium:" + label, cmd);
            }
            changed = true;
            infoLogger.accept("Registered custom.txt command /" + String.join(", /", labels) + " -> section #" + section);
        }
        return changed;
    }

    private static boolean removeRegistered(Map<String, Command> knownCommands, Map<String, Command> tracked) {
        if (tracked.isEmpty()) return false;
        boolean removed = false;
        for (Map.Entry<String, Command> entry : tracked.entrySet()) {
            if (knownCommands.get(entry.getKey()) == entry.getValue()) {
                knownCommands.remove(entry.getKey());
                removed = true;
            }
        }
        tracked.clear();
        return removed;
    }

    private Command createCommand(String section, List<String> labels) {
        String primary = labels.get(0);
        List<String> aliases = labels.size() > 1 ? labels.subList(1, labels.size()) : List.of();
        return new CustomTextSectionCommand(plugin, customText, section, primary, aliases);
    }

    private static String describeOwner(Command command) {
        if (command instanceof PluginIdentifiableCommand identifiable && identifiable.getPlugin() != null) {
            return "/" + command.getName() + " (owned by " + identifiable.getPlugin().getName() + ")";
        }
        return "/" + command.getName() + " (" + command.getClass().getSimpleName() + ")";
    }

    private static final class CustomTextSectionCommand extends Command implements PluginIdentifiableCommand {
        private final PluginStart plugin;
        private final TextFileCommand customText;
        private final String section;

        CustomTextSectionCommand(PluginStart plugin, TextFileCommand customText, String section,
                                 String name, List<String> aliases) {
            super(name, "Displays the '" + section + "' section of custom.txt", "/" + name + " [page]", aliases);
            this.plugin = plugin;
            this.customText = customText;
            this.section = section;
            String permission = CoreCommandSpecs.CUSTOMTEXT.basePermission();
            if (permission != null && !permission.isEmpty()) {
                setPermission(permission);
            }
        }

        @Override
        public Plugin getPlugin() {
            return PluginStart.bukkitPlugin(plugin);
        }

        @Override
        public boolean execute(CommandSender sender, String commandLabel, String[] args) {
            if (!testPermission(sender)) {
                return true;
            }
            customText.showFixedSection(sender, section, commandLabel.toLowerCase(Locale.ROOT), args);
            return true;
        }

        @Override
        public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
            return List.of();
        }
    }
}
