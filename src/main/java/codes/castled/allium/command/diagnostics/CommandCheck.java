package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.CommandMapBridge;
import codes.castled.allium.command.spec.CommandFamilyPolicy;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.core.AbstractModule;
import codes.castled.allium.message.Messages;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * {@code /checkcommand [player] <command>} (and {@code /core perm [player] /<command>}): who answers a
 * command, its permission and whether a player may run it; and {@code /core commands [module]}:
 * Allium's commands by module, with those that are off or answered by another plugin.
 */
public final class CommandCheck {

    /** What answers a label: its owner (a plugin, {@code Minecraft} or the server), name, permission and aliases. */
    record Answer(String owner, boolean allium, String name, @Nullable String permission, List<String> aliases) {}

    /** Whether one of Allium's commands answers here. */
    enum State { ON, DISABLED, MODULE_OFF, TAKEN }

    record Entry(CommandSpec spec, State state, @Nullable String owner) {}

    /** Resolves a message to its text, for lines that join several resolved messages. */
    @FunctionalInterface
    interface Resolver {
        String resolve(Messages message, String... replacements);
    }

    private CommandCheck() {
    }

    static State state(boolean disabled, boolean moduleOff, @Nullable Answer answer) {
        if (disabled) return State.DISABLED;
        if (moduleOff) return State.MODULE_OFF;
        if (answer != null && !answer.allium()) return State.TAKEN;
        return State.ON;
    }

    /** {@code /Fly now} and {@code fly} are both {@code fly}; {@code allium:fly} stays as written. */
    static String label(String raw) {
        String label = CommandFamilyPolicy.normalizeEntry(raw);
        int space = label.indexOf(' ');
        return space < 0 ? label : label.substring(0, space);
    }

    @Nullable
    static Command lookup(Server server, String label) {
        CommandMap map = CommandMapBridge.resolveCommandMapDirect(server);
        if (map != null) return map.getCommand(label);
        return server.getPluginCommand(label);
    }

    @Nullable
    static Answer answer(PluginStart plugin, @Nullable Command command) {
        if (command == null) return null;
        // PluginStart stands in for the loaded plugin object, so compare by name (unique among loaded plugins).
        boolean allium = command instanceof PluginIdentifiableCommand owned && owned.getPlugin().getName().equals(plugin.getName());
        String owner;
        if (command instanceof PluginIdentifiableCommand owned) owner = owned.getPlugin().getName();
        else if (command.getClass().getName().contains("VanillaCommandWrapper")) owner = "Minecraft";
        else owner = plugin.getServer().getName();
        String permission = command.getPermission();
        return new Answer(owner, allium, command.getName(), permission == null || permission.isEmpty() ? null : permission,
                List.copyOf(command.getAliases()));
    }

    @Nullable
    private static String moduleOff(PluginStart plugin, CommandSpec spec) {
        String module = spec.moduleName();
        if (module == null) return null;
        AbstractModule found = plugin.getModuleManager().getModule(module);
        return found != null && !found.isEnabled() ? module : null;
    }

    /**
     * The lines for one command. {@code may} is null without a player; {@code spec} is Allium's family for
     * the label, if it has one.
     */
    static List<Line> lines(@Nullable String player, @Nullable Boolean may, String label, @Nullable Answer answer,
                            @Nullable CommandSpec spec, boolean disabled, @Nullable String moduleOff, boolean namespacedAllium) {
        List<Line> lines = new ArrayList<>();
        if (player == null || may == null) lines.add(new Line(Messages.CHECK_COMMAND_HEADER, "{command}", label));
        else lines.add(new Line(may ? Messages.CHECK_COMMAND_MAY : Messages.CHECK_COMMAND_MAY_NOT, "{player}", player, "{command}", label));
        boolean alliumAnswers = answer == null || answer.allium();
        if (answer != null) {
            lines.add(new Line(Messages.CHECK_COMMAND_OWNER, "{owner}", answer.owner(), "{name}", answer.name()));
        }
        List<String> aliases = answer != null && !answer.aliases().isEmpty() ? answer.aliases()
                : alliumAnswers && spec != null ? spec.aliases() : List.of();
        if (!aliases.isEmpty()) lines.add(new Line(Messages.CHECK_COMMAND_ALIASES, "{aliases}", String.join(", ", aliases)));
        String permission = alliumAnswers && spec != null && spec.basePermission() != null && !spec.basePermission().isEmpty()
                ? spec.basePermission() : answer == null ? null : answer.permission();
        if (permission != null) lines.add(new Line(Messages.CHECK_COMMAND_PERMISSION, "{permission}", permission));
        else if (answer != null) lines.add(new Line(Messages.CHECK_COMMAND_NO_PERMISSION, "{owner}", answer.owner()));
        if (spec != null) {
            String name = spec.canonicalName();
            switch (state(disabled, moduleOff != null, answer)) {
                case DISABLED -> lines.add(new Line(Messages.CHECK_COMMAND_DISABLED, "{command}", name));
                case MODULE_OFF -> lines.add(new Line(Messages.CHECK_COMMAND_MODULE_OFF, "{command}", name, "{module}", moduleOff));
                case TAKEN -> {
                    lines.add(new Line(Messages.CHECK_COMMAND_TAKEN, "{command}", name, "{owner}", answer.owner()));
                    if (namespacedAllium) lines.add(new Line(Messages.CHECK_COMMAND_NAMESPACED, "{command}", name));
                }
                case ON -> {
                }
            }
        }
        return lines;
    }

    /** Answers {@code /checkcommand} for {@code target} (null: the command alone). */
    static void run(PluginStart plugin, CommandSender sender, @Nullable Player target, String raw) {
        String label = label(raw);
        Command command = label.isEmpty() ? null : lookup(plugin.getServer(), label);
        Answer answer = answer(plugin, command);
        CommandFamilyPolicy policy = plugin.getCommandManager().getFamilyPolicy();
        CommandSpec spec = label.isEmpty() ? null : policy.findSpec(label).orElse(null);
        if (answer == null && spec == null) {
            Line.sendAll(plugin, sender, List.of(new Line(Messages.CHECK_COMMAND_UNKNOWN, "{command}", label)));
            return;
        }
        boolean disabled = spec != null && policy.isDisabled(spec.canonicalName());
        String moduleOff = spec == null ? null : moduleOff(plugin, spec);
        Boolean may = null;
        if (target != null) {
            if (answer == null) may = false;
            else if (answer.allium() && spec != null) {
                String permission = spec.basePermission();
                may = !disabled && moduleOff == null && (permission == null || permission.isEmpty() || target.hasPermission(permission));
            } else may = command.testPermissionSilent(target);
        }
        boolean namespaced = false;
        if (spec != null && answer != null && !answer.allium()) {
            Answer own = answer(plugin, lookup(plugin.getServer(), spec.namespace() + ":" + spec.canonicalName()));
            namespaced = own != null && own.allium();
        }
        Line.sendAll(plugin, sender, lines(target == null ? null : target.getName(), may, label, answer, spec, disabled, moduleOff, namespaced));
    }

    /** Every Allium command family by module (sorted), each with whether it answers here. */
    static Map<String, List<Entry>> overview(PluginStart plugin) {
        CommandFamilyPolicy policy = plugin.getCommandManager().getFamilyPolicy();
        Map<String, List<Entry>> byModule = new TreeMap<>();
        for (CommandSpec spec : policy.registeredSpecs().values()) {
            boolean disabled = policy.isDisabled(spec.canonicalName());
            Answer answer = answer(plugin, lookup(plugin.getServer(), spec.canonicalName()));
            State state = state(disabled, moduleOff(plugin, spec) != null, answer);
            String module = spec.moduleName() == null ? "core" : spec.moduleName().toLowerCase(Locale.ROOT);
            byModule.computeIfAbsent(module, ignored -> new ArrayList<>())
                    .add(new Entry(spec, state, state == State.TAKEN ? answer.owner() : null));
        }
        Map<String, List<Entry>> sorted = new LinkedHashMap<>();
        byModule.forEach((module, entries) -> sorted.put(module,
                entries.stream().sorted(Comparator.comparing(entry -> entry.spec().canonicalName())).toList()));
        return sorted;
    }

    /** {@code /core commands}: the totals, each module (click to list it), and what is off or taken. */
    static List<Line> summary(Map<String, List<Entry>> byModule, Set<String> modulesOff, Resolver resolver) {
        int total = 0, on = 0;
        List<String> disabled = new ArrayList<>(), taken = new ArrayList<>(), modules = new ArrayList<>();
        for (var module : byModule.entrySet()) {
            for (Entry entry : module.getValue()) {
                total++;
                if (entry.state() == State.ON) on++;
                if (entry.state() == State.DISABLED) disabled.add("/" + entry.spec().canonicalName());
                if (entry.state() == State.TAKEN) taken.add("/" + entry.spec().canonicalName() + " (" + entry.owner() + ")");
            }
            modules.add(modulesOff.contains(module.getKey())
                    ? resolver.resolve(Messages.COMMANDS_MODULE_OFF, "{module}", module.getKey())
                    : resolver.resolve(Messages.COMMANDS_MODULE, "{module}", module.getKey(), "{count}", String.valueOf(module.getValue().size())));
        }
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(Messages.COMMANDS_HEADER, "{total}", String.valueOf(total), "{on}", String.valueOf(on)));
        lines.add(new Line(Messages.COMMANDS_MODULES, "{modules}", String.join("&7, ", modules)));
        if (!disabled.isEmpty()) lines.add(new Line(Messages.COMMANDS_DISABLED, "{commands}", String.join(", ", disabled)));
        if (!taken.isEmpty()) lines.add(new Line(Messages.COMMANDS_TAKEN, "{commands}", String.join(", ", taken)));
        return lines;
    }

    /** {@code /core commands <module>}: one module's commands, each with its state. */
    static List<Line> module(String module, List<Entry> entries, boolean off, Resolver resolver) {
        List<String> shown = new ArrayList<>();
        for (Entry entry : entries) {
            String name = entry.spec().canonicalName();
            shown.add(switch (entry.state()) {
                case ON -> resolver.resolve(Messages.COMMANDS_ENTRY, "{command}", name, "{usage}", entry.spec().selfUsage(),
                        "{permission}", entry.spec().basePermission() == null || entry.spec().basePermission().isEmpty() ? "-" : entry.spec().basePermission());
                case DISABLED -> resolver.resolve(Messages.COMMANDS_ENTRY_DISABLED, "{command}", name);
                case MODULE_OFF -> resolver.resolve(Messages.COMMANDS_ENTRY_OFF, "{command}", name);
                case TAKEN -> resolver.resolve(Messages.COMMANDS_ENTRY_TAKEN, "{command}", name, "{owner}", entry.owner());
            });
        }
        return List.of(new Line(off ? Messages.COMMANDS_MODULE_HEADER_OFF : Messages.COMMANDS_MODULE_HEADER,
                        "{module}", module, "{count}", String.valueOf(entries.size())),
                new Line(Messages.COMMANDS_LIST, "{commands}", String.join("&8, ", shown)));
    }

    /** Answers {@code /core commands [module]}. */
    static void overview(PluginStart plugin, CommandSender sender, @Nullable String module) {
        Map<String, List<Entry>> byModule = overview(plugin);
        Set<String> off = byModule.keySet().stream().filter(key -> {
            AbstractModule found = plugin.getModuleManager().getModule(key);
            return found != null && !found.isEnabled();
        }).collect(Collectors.toCollection(TreeSet::new));
        Resolver resolver = plugin.getMessageManager()::resolve;
        if (module == null) {
            Line.sendAll(plugin, sender, summary(byModule, off, resolver));
            return;
        }
        String key = module.toLowerCase(Locale.ROOT);
        List<Entry> entries = byModule.get(key);
        if (entries == null) {
            Line.sendAll(plugin, sender, List.of(new Line(Messages.COMMANDS_UNKNOWN_MODULE, "{module}", module)));
            return;
        }
        Line.sendAll(plugin, sender, module(key, entries, off.contains(key), resolver));
    }
}
