package codes.castled.allium.sign;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import codes.castled.allium.placeholder.PlayerPlaceholders;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.text.InteractiveText;
import codes.castled.allium.text.TextFormatter;
import codes.castled.allium.text.TextSender;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static codes.castled.allium.sign.InteractiveCommand.*;

/** Staff edit named action lists. InteractiveTargets owns their independent block and entity bindings. */
public final class InteractiveCommands implements SpecCommandHandler, Listener, AutoCloseable {
    private static final List<String> OPERATIONS = List.of("new", "edit", "list", "add", "set", "remove",
            "line", "public", "permission", "cooldown", "save", "cancel", "bind", "unbind", "delete");
    private static final List<String> ACTION_STARTS = java.util.stream.Stream.concat(TAGS.stream(), LINE_TAGS.stream()).toList();
    private record Draft(InteractiveCommand previous, InteractiveCommand current) {}
    private final Map<UUID, Draft> editors = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, Long>> cooldowns = new ConcurrentHashMap<>();
    private final SignClickBudget clicks = new SignClickBudget();
    private final PluginStart plugin;
    private final InteractiveCommandStore store;
    final InteractiveTargets targets;
    private volatile boolean closed;
    private volatile boolean readable;

    public InteractiveCommands(PluginStart plugin) {
        this.plugin = plugin;
        store = new InteractiveCommandStore(plugin.getDataFolder().toPath().resolve("interactive-commands.yml"));
        targets = new InteractiveTargets(plugin, this);
    }

    public void enable() {
        reload();
        var manager = plugin.getServer().getPluginManager();
        manager.registerEvents(this, PluginStart.bukkitPlugin(plugin));
        manager.registerEvents(targets, PluginStart.bukkitPlugin(plugin));
    }

    public void reload() {
        try {
            store.reload();
            readable = true;
            editors.clear();
        } catch (IOException error) {
            readable = false;
            plugin.logger().warning("Interactive commands kept their previous settings. " + error.getMessage());
        }
    }

    @Override public void close() {
        closed = true;
        editors.clear();
        cooldowns.clear();
        HandlerList.unregisterAll(this);
        HandlerList.unregisterAll(targets);
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        editors.remove(id);
        cooldowns.remove(id);
        clicks.forget(id);
    }

    @Override public CommandSpec spec() { return CoreCommandSpecs.IC; }
    InteractiveCommand find(String name) { return closed ? null : store.commands().get(name); }
    boolean empty() { return closed || store.commands().isEmpty(); }

    static void authorize(Player player, InteractiveCommand command) {
        if (command.privileged() && !player.hasPermission("allium.ic.console")) {
            throw new IllegalArgumentException("Console actions require allium.ic.console.");
        }
    }

    @Override public void execute(BukkitCommandContext context) {
        if (!(context.sender() instanceof Player player)) {
            UtilitySupport.send(plugin, context.sender(), Messages.PLAYER_ONLY);
            return;
        }
        String[] args = context.args();
        UUID owner = player.getUniqueId();
        String op = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        String name = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        try {
            if (!readable || closed) throw new IllegalArgumentException("Check interactive-commands.yml and reload Allium.");
            if (op.equals("list")) {
                player.sendMessage("§dInteractive commands §7• §b/icmd new <name>");
                store.commands().keySet().stream().sorted().forEach(key ->
                        player.spigot().sendMessage(button("[" + key + "]", "edit " + key, false)));
                return;
            }
            if (op.equals("cancel")) {
                editors.remove(owner);
                player.sendMessage("§7Closed the editor.");
                return;
            }
            if (List.of("new", "create", "edit", "delete").contains(op)) {
                if (args.length != 2) throw new IllegalArgumentException("Use /icmd " + op + " <name>.");
                InteractiveCommand existing = find(name);
                if (op.equals("new") || op.equals("create")) {
                    if (existing != null) throw new IllegalArgumentException("Already saved. Use /icmd edit " + name + ".");
                    open(player, new Draft(null, create(name)));
                } else {
                    if (existing == null) throw new IllegalArgumentException("No saved interactive command named " + name + ".");
                    authorize(player, existing);
                    if (op.equals("delete")) {
                        store.save(existing, null);
                        editors.remove(owner);
                        player.sendMessage("§aDeleted " + name + ". Its bindings are inactive.");
                    } else open(player, new Draft(existing, existing));
                }
                return;
            }
            Draft draft = editors.get(owner);
            if (op.equals("unbind")) {
                targets.bind(player, null, name);
                return;
            }
            if (draft == null) throw new IllegalArgumentException("Start with /icmd new <name> or /icmd edit <name>.");
            InteractiveCommand current = draft.current;
            authorize(player, current);
            if (op.equals("bind")) {
                if (current != find(current.name())) throw new IllegalArgumentException("Run /icmd save before binding.");
                targets.bind(player, current, name);
            } else if (op.equals("save")) {
                if (args.length > 2 || !name.isEmpty() && !name.equals(current.name())) {
                    throw new IllegalArgumentException("Use /icmd save " + current.name() + ".");
                }
                if (current.actions().isEmpty()) throw new IllegalArgumentException("Add an action first with /icmd add [msg] Hello!");
                store.save(draft.previous, current);
                player.sendMessage("§aSaved " + current.name() + ".");
                open(player, new Draft(current, current));
            } else if (OPERATIONS.contains(op)) {
                var next = change(current, op, args);
                authorize(player, next);
                open(player, new Draft(draft.previous, next));
            } else context.sendInvalidArgs(spec().selfUsage());
        } catch (IllegalArgumentException invalid) {
            player.sendMessage("§c" + invalid.getMessage());
        } catch (IOException error) {
            plugin.logger().warning("Could not save interactive commands. " + error.getMessage());
            player.sendMessage("§cSave failed. Your draft is still open.");
        }
    }

    static InteractiveCommand change(InteractiveCommand command, String op, String[] args) {
        var actions = new ArrayList<>(command.actions());
        var lines = new ArrayList<>(command.lines());
        boolean published = command.published();
        int cooldown = command.cooldown();
        String permission = command.permission();
        String value = args.length == 2 ? args[1] : "";
        switch (op) {
            case "add" -> actions.add(Action.parse(rest(args, 1)));
            case "set", "remove" -> {
                int index = number(args.length < 2 ? "" : args[1], 1, actions.size(), "Choose an existing action number.") - 1;
                if (op.equals("set")) actions.set(index, Action.parse(rest(args, 2)));
                else actions.remove(index);
            }
            case "line" -> lines.set(number(args.length < 2 ? "" : args[1], 1, 4, "Use /icmd line <1-4> [text].") - 1, rest(args, 2));
            case "public" -> {
                if (!List.of("on", "off").contains(value)) throw new IllegalArgumentException("Use /icmd public <on|off>.");
                published = value.equals("on");
            }
            case "permission" -> {
                if (value.isEmpty()) throw new IllegalArgumentException("Use /icmd permission <node|none>.");
                permission = value.equalsIgnoreCase("none") ? "" : value;
            }
            case "cooldown" -> cooldown = number(value, 0, 1_728_000, "Use /icmd cooldown <ticks>.");
            default -> throw new IllegalArgumentException("Unknown editor action.");
        }
        return new InteractiveCommand(command.name(), command.id(), published, permission, cooldown, lines, actions);
    }

    private static String rest(String[] args, int from) {
        return args.length <= from ? "" : String.join(" ", Arrays.copyOfRange(args, from, args.length));
    }

    private void open(Player player, Draft draft) {
        editors.put(player.getUniqueId(), draft);
        InteractiveCommand entry = draft.current;
        player.sendMessage("§dInteractive command §f" + entry.name() + (draft.previous == entry ? " §a(saved)" : " §e(draft)"));
        int i = 0;
        for (var action : entry.actions()) {
            String line = action.line();
            var row = button("[" + ++i + "] " + line, "set " + i + " " + line, true);
            row.addExtra(button(" §c[–]", "remove " + i, false));
            player.spigot().sendMessage(row);
        }
        player.spigot().sendMessage(button("[+ Action] ", "add ", true),
                button(entry.published() ? "[Public] " : "[Private] ", "public " + (entry.published() ? "off" : "on"), false),
                button("[Cooldown " + entry.cooldown() + "t] ", "cooldown " + entry.cooldown(), true),
                button("[Permission " + (entry.permission().isEmpty() ? "none" : entry.permission()) + "]", "permission " + entry.permission(), true));
        player.spigot().sendMessage(button("[+ Line 1] ", "add [line:1] ", true), button("[+ Line 2] ", "add [line:2] ", true),
                button("[+ Line 3] ", "add [line:3] ", true), button("[+ Line 4]", "add [line:4] ", true));
        if (entry.published()) {
            player.sendMessage("§7Sign header §f[ic:" + entry.name() + "] §7• $1, $2, $3 use the next three lines");
            for (int n = 1; n <= 4; n++) {
                String line = entry.lines().get(n - 1);
                player.spigot().sendMessage(button("[Line " + n + "] " + line, "line " + n + " " + line, true));
            }
        }
        player.spigot().sendMessage(button("[Save] ", "save " + entry.name(), false), button("[Bind block] ", "bind block", false),
                button("[Bind entity] ", "bind entity", false), button("[Unbind] ", "unbind", false), button("[Close]", "cancel", false));
    }

    private static TextComponent button(String label, String action, boolean suggest) {
        var button = new TextComponent(label);
        button.setColor(net.md_5.bungee.api.ChatColor.AQUA);
        button.setClickEvent(new ClickEvent(suggest ? ClickEvent.Action.SUGGEST_COMMAND : ClickEvent.Action.RUN_COMMAND, "/icmd " + action));
        return button;
    }

    @Override public Optional<List<String>> customCompletions(CommandSender sender, String label, String[] args) {
        if (args.length == 0) return Optional.of(OPERATIONS);
        String typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        int tag = args[0].equalsIgnoreCase("add") ? 1 : args[0].equalsIgnoreCase("set") ? 2 : -1;
        if (tag > 0 && args.length > tag) {
            boolean afterLine = args.length == tag + 2 && LINE_TAGS.contains(args[tag].toLowerCase(Locale.ROOT));
            var choices = args.length == tag + 1 ? ACTION_STARTS : afterLine ? TAGS : List.<String>of();
            return Optional.of(choices.stream().filter(o -> o.startsWith(typed)).toList());
        }
        if (args.length > 2) return Optional.of(List.of());
        var options = args.length == 1 ? OPERATIONS : switch (args[0].toLowerCase(Locale.ROOT)) {
            case "edit", "delete" -> store.commands().keySet().stream().sorted().toList();
            case "public" -> List.of("on", "off");
            case "bind", "unbind" -> List.of("block", "entity");
            case "line" -> List.of("1", "2", "3", "4");
            case "set", "remove" -> {
                var draft = sender instanceof Player player ? editors.get(player.getUniqueId()) : null;
                yield draft == null ? List.<String>of() : java.util.stream.IntStream.rangeClosed(1, draft.current.actions().size())
                        .mapToObj(Integer::toString).toList();
            }
            default -> List.<String>of();
        };
        return Optional.of(options.stream().filter(o -> o.startsWith(typed)).toList());
    }

    void click(Player player, InteractiveCommand command, List<String> args, int signLine) {
        List<Action> actions = command.actionsFor(signLine);
        if (actions.isEmpty()) return;
        UUID id = player.getUniqueId();
        if (!canUse(player, command)) {
            player.sendMessage("§cYou do not have permission to use this interaction.");
            return;
        }
        long now = System.nanoTime();
        if (!clicks.admit(id, now, plugin.getConfig().getInt("sign-use-per-second", 4))) return;
        if (command.cooldown() > 0) {
            var times = cooldowns.computeIfAbsent(id, ignored -> new ConcurrentHashMap<>());
            long remaining = times.getOrDefault(command.id(), now) - now;
            if (remaining > 0) {
                player.sendMessage("§7Ready in " + (TimeUnit.NANOSECONDS.toSeconds(remaining) + 1) + "s.");
                return;
            }
            times.put(command.id(), now + TimeUnit.MILLISECONDS.toNanos(command.cooldown() * TaskScheduler.MILLIS_PER_TICK));
        }
        run(player, command, args, actions, 0);
    }

    private boolean canUse(Player player, InteractiveCommand command) {
        return player.isOnline() && player.hasPermission("allium.ic.use")
                && (command.permission().isEmpty() || player.hasPermission(command.permission()));
    }

    private void run(Player player, InteractiveCommand command, List<String> args, List<Action> actions, int start) {
        if (find(command.name()) != command || !canUse(player, command)) return;
        try {
            for (int i = start; i < actions.size(); i++) {
                Action action = actions.get(i);
                int next = i + 1;
                if (action.kind() == Kind.DELAY) {
                    BukkitServerThread.runFor(plugin, plugin.getScheduler(), player, () -> run(player, command, args, actions, next),
                            () -> {}, action.ticks() * TaskScheduler.MILLIS_PER_TICK);
                    return;
                }
                String text = action.render(player.getName(), args, value -> PlayerPlaceholders.fill(plugin, player, value));
                switch (action.kind()) {
                    case CONSOLE -> {
                        Runnable dispatch = () -> {
                            if (find(command.name()) != command || !player.isOnline()) return;
                            plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), text);
                            UtilitySupport.onOwner(plugin, player, () -> run(player, command, args, actions, next));
                        };
                        if (BukkitServerThread.isFolia()) plugin.getScheduler().runOnServer(dispatch);
                        else dispatch.run();
                        return;
                    }
                    case CHAT -> {
                        player.chat(text);
                        if (find(command.name()) != command || !canUse(player, command)) return;
                    }
                    case MSG -> player.spigot().sendMessage(InteractiveText.components(text));
                    case BROADCAST -> {
                        for (Player viewer : plugin.getServer().getOnlinePlayers()) {
                            UtilitySupport.onOwner(plugin, viewer, () -> TextSender.send(viewer, text));
                        }
                    }
                    case ACTIONBAR -> TextSender.sendActionBar(player, TextFormatter.parse(text));
                    case TITLE -> player.sendTitle(TextFormatter.toLegacy(text), "", 10, 60, 10);
                    case SUBTITLE -> player.sendTitle("", TextFormatter.toLegacy(text), 10, 60, 10);
                    case PERM -> { if (!player.hasPermission(text)) return; }
                    case SOUND -> {
                        String key = text.split("\\s+", 2)[0];
                        if (key.indexOf('.') < 0 && key.indexOf(':') < 0) {
                            player.playSound(player.getLocation(), Sound.valueOf(key.toUpperCase(Locale.ROOT)), action.volume(), action.pitch());
                        } else player.playSound(player.getLocation(), key, action.volume(), action.pitch());
                    }
                    default -> throw new IllegalArgumentException("Unsupported action.");
                }
            }
        } catch (RuntimeException error) {
            plugin.logger().warning("Interactive command " + command.name() + " stopped. " + error.getMessage());
        }
    }
}
