package codes.castled.allium.command;

import codes.castled.allium.PluginStart;
import codes.castled.allium.scheduler.TaskScheduler;
import org.bukkit.command.Command;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.PluginIdentifiableCommand;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.HashMap;

/**
 * {@code force-register-commands}: makes each listed label run Allium's command (by default /core from
 * CoreProtect, /god and /heal from WorldGuard, /pt from GriefPrevention's /permissiontrust and /restore
 * from FastAsyncWorldEdit). Bukkit gives a contested label to whichever plugin registered first, so the
 * claim runs once every plugin is enabled and is checked again every two seconds for a short while, in
 * case a plugin registers its commands late. Displaced plugins keep their own names, other aliases, and
 * {@code plugin:label} forms (such as {@code /coreprotect:core} or {@code /worldguard:god}).
 */
public final class CoreLabelClaim {
    public static final String OPTION = ForcedLabels.OPTION;
    static final String LABEL = "core";
    static final int CHECKS = 8;
    static final long PERIOD_MILLIS = 2_000L;

    private CoreLabelClaim() {}

    public static void install(PluginStart plugin) {
        var config = plugin.getConfig();
        Map<String, Boolean> oldSwitches = new LinkedHashMap<>();
        for (String key : ForcedLabels.OLD_SWITCHES.keySet()) {
            if (config.contains(key)) oldSwitches.put(key, config.getBoolean(key, true));
        }
        List<String> labels = ForcedLabels.labels(config.isList(OPTION) ? config.getStringList(OPTION) : null, oldSwitches);
        if (labels.isEmpty()) return;
        TaskScheduler scheduler = plugin.getScheduler();
        if (scheduler == null || plugin.getServer() == null) return;
        var description = plugin.getDescription();
        Map<String, Map<String, Object>> declared = description == null ? Map.of() : description.getCommands();
        Map<String, String> owners = new LinkedHashMap<>();
        for (String label : labels) {
            String owner = ForcedLabels.owner(declared, label);
            if (owner == null) {
                plugin.logger().warning(OPTION + ": /" + label + " is not an Allium command or alias, so it was left alone.");
            } else {
                owners.put(label, owner);
            }
        }
        if (owners.isEmpty()) return;
        final int[] checks = {0};
        final Map<String, boolean[]> reported = new HashMap<>();
        for (String label : owners.keySet()) reported.put(label, new boolean[]{false});
        scheduler.repeatOnServer(() -> {
            checks[0]++;
            owners.forEach((label, owner) -> claimLabel(plugin, OPTION, label, owner, reported.get(label)));
            return checks[0] < CHECKS;
        }, TaskScheduler.MILLIS_PER_TICK, PERIOD_MILLIS);
    }

    /** One check for a configured label: takes it back if needed and logs who held it, once. */
    static void claimLabel(PluginStart plugin, String option, String label, String commandName, boolean[] reported) {
        CommandManager commands = plugin.getCommandManager();
        if (commands != null && (commands.getFamilyPolicy().isDisabled(label)
                || commands.getFamilyPolicy().isDisabled(commandName))) {
            return;
        }
        PluginCommand target = plugin.getCommand(commandName);
        if (target == null) return;
        CommandMapBridge.AliasClaim claim = CommandMapBridge.forceServerAlias(plugin.getServer(), target, label);
        if (!claim.reachable()) {
            if (!reported[0]) {
                reported[0] = true;
                plugin.logger().warning("Could not reach the server's command map, so /" + label
                        + " was left to whoever holds it. Allium is still /allium:" + commandName + ".");
            }
            return;
        }
        if (claim.changed() && claim.previous() != null) {
            plugin.logger().info("/" + label + " now runs Allium (" + option + "); "
                    + describe(claim.previous(), label) + ".");
        }
    }

    /**
     * Where the displaced command is still reachable, for the log: "CoreProtect's is still /coreprotect:core"
     * (CoreProtect declares {@code core} as a command of its own), plus its name and other aliases when
     * {@code core} was only one of its aliases.
     */
    static String describe(Command previous) {
        return describe(previous, LABEL);
    }

    static String describe(Command previous, String label) {
        String owner = previous instanceof PluginIdentifiableCommand identifiable && identifiable.getPlugin() != null
                ? identifiable.getPlugin().getName() : null;
        List<String> labels = new ArrayList<>();
        if (owner != null) labels.add("/" + owner.toLowerCase(Locale.ROOT) + ":" + label);
        if (!label.equalsIgnoreCase(previous.getName())) labels.add("/" + previous.getName().toLowerCase(Locale.ROOT));
        for (String alias : previous.getAliases()) {
            if (!label.equalsIgnoreCase(alias)) labels.add("/" + alias.toLowerCase(Locale.ROOT));
        }
        if (labels.isEmpty()) return "the previous /" + label + " is no longer reachable by that name";
        return (owner == null ? "the previous one" : owner + "'s") + " is still " + String.join(", ", labels);
    }
}
