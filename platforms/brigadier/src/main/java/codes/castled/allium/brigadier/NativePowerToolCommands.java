package codes.castled.allium.brigadier;

import codes.castled.allium.brigadier.NativePowerToolStore.Definition;
import codes.castled.allium.brigadier.NativePowerToolStore.Tool;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.tool.powertool.*;
import codes.castled.allium.tool.powertool.PowerToolCodec.DecodedInline;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.io.IOException;
import java.util.*;
import java.util.function.Predicate;

/** Brigadier adapter for signed, stack-specific interactive tools on the modern loaders. */
public final class NativePowerToolCommands<S, P> {
    private static final String BASE = "allium.powertool";
    private static final List<String> SUBS = List.of("add", "set", "remove", "clear", "cooldown", "uses", "perm",
            "cancel", "sneak", "hand", "info", "save", "bind", "unbind", "delete", "get", "give", "enable",
            "disable", "list", "toggle", "reload", "help");
    private final NativePlatform<S, P> platform;
    private final NativePowerToolStore store;
    private final NativePowerTools<S, P> runtime;
    private final boolean supported;

    private NativePowerToolCommands(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) throws IOException {
        this.platform = platform;
        store = new NativePowerToolStore(platform.dataDirectory(null));
        var tree = NativeCommandTree.of(dispatcher);
        runtime = new NativePowerTools<>(platform, store, tree == null ? null : tree.policy, System::currentTimeMillis);
        supported = platform.installPowerTools(runtime);
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> online) throws IOException {
        var commands = new NativePowerToolCommands<>(dispatcher, platform);
        Predicate<S> base = platform.operatorPermission(BASE);
        var root = LiteralArgumentBuilder.<S>literal("allium:powertool").requires(base)
                .executes(ctx -> commands.help(ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("action", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String[] args = builder.getRemaining().toLowerCase(Locale.ROOT).split(" +", -1);
                            String last = args[args.length - 1];
                            var part = builder.createOffset(builder.getInput().length() - last.length());
                            if (args.length == 2 && args[0].equals("give") && commands.permitted(ctx.getSource(), "give"))
                                return online.getSuggestions(ctx, part);
                            for (String choice : commands.choices(ctx.getSource(), args))
                                if (choice.startsWith(last)) part.suggest(choice);
                            return part.buildFuture();
                        })
                        .executes(ctx -> commands.execute(ctx.getSource(), StringArgumentType.getString(ctx, "action"))));
        NativeCommandTree.register(dispatcher, root, "powertool", "pt", "tool", "powertools");
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:ptlist").requires(base)
                .executes(ctx -> commands.execute(ctx.getSource(), "info")), "ptlist", "powertoollist");
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:tools").requires(base)
                .executes(ctx -> commands.execute(ctx.getSource(), "list")), "tools");
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:ptt")
                .requires(source -> commands.permitted(source, "toggle"))
                .executes(ctx -> commands.execute(ctx.getSource(), "toggle")), "ptt", "pttoggle", "powertooltoggle");
    }

    private boolean permitted(S source, String sub) {
        P player = platform.playerOrNull(source);
        if (sub.equals("toggle")) return player != null && NativePermissions.has(platform.id(player), BASE + ".toggle", true);
        String suffix = switch (sub) {
            case "info", "list", "help" -> "";
            case "get", "give" -> ".give";
            case "save", "delete", "del", "enable", "disable" -> ".save";
            case "bind", "unbind" -> ".bind";
            case "reload" -> ".reload";
            default -> ".edit";
        };
        return NativeHelpCommands.permitted(platform, source, BASE + suffix);
    }

    private Collection<String> choices(S source, String[] args) {
        int n = args.length;
        if (n == 1) return SUBS.stream().filter(s -> permitted(source, s)).toList();
        if (!permitted(source, args[0])) return List.of();
        if (n == 2 && Set.of("get", "bind", "enable", "disable", "delete", "save").contains(args[0])
                || n == 3 && args[0].equals("give")) return store.names();
        return switch (args[n - 2]) {
            case "remove", "rm", "--t", "--trigger" -> NativePowerToolEditor.TRIGGERS;
            case "--hand", "hand" -> List.of("main", "off", "both");
            case "--sneak", "sneak" -> List.of("any", "require", "disallow");
            case "--consume", "--cancel", "--required", "--bypassable", "cancel" -> List.of("true", "false");
            case "--scope" -> List.of("global", "item", "player");
            case "--as" -> NativeHelpCommands.permitted(platform, source, BASE + ".console") ? List.of("player", "console") : List.of("player");
            default -> {
                if (!args[0].equals("add") && !args[0].equals("set")) yield List.of();
                var choices = new ArrayList<>(NativePowerToolEditor.ACTIONS);
                if (!NativeHelpCommands.permitted(platform, source, BASE + ".console")) choices.remove("console");
                choices.addAll(List.of("--t", "--cd", "--scope", "--cdid", "--as", "--hand", "--sneak",
                        "--cancel", "--delay", "--perm", "--required"));
                yield choices;
            }
        };
    }

    private int help(S source) {
        NativeMessages.say(platform, source, "tool.powertool.native-help",
                "{prefix} &f/pt /command &7· &f/pt add --t right message Hello {player} &7· &f/pt info &7· &f/pt clear");
        return 1;
    }

    private int execute(S source, String input) {
        String[] args = input.trim().split(" +");
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (!supported || !runtime.enabled(source)) return fail(source, "unavailable", "PowerTools are not available right now.");
        if (!permitted(source, sub)) return denied(source);
        try {
            switch (sub) {
                case "help" -> { return help(source); }
                case "list" -> {
                    if (store.names().isEmpty()) return ok(source, "list-empty", "No saved tools found.");
                    return ok(source, "list", "Saved tools ({count}): {tools}", "{count}", Integer.toString(store.names().size()),
                            "{tools}", String.join(", ", store.names()));
                }
                case "reload" -> {
                    store.reload();
                    return ok(source, "native-reloaded", "Reloaded {count} powertools.", "{count}", Integer.toString(store.names().size()));
                }
                case "give", "get", "delete", "del", "enable", "disable", "bind" -> { return saved(source, sub, args); }
            }
            P player = NativeCommands.requirePlayer(platform, source);
            if (player == null) return 0;
            if (sub.equals("toggle")) {
                boolean enabled = runtime.toggle(platform.id(player));
                return enabled ? ok(source, "toggle-on", "PowerTools enabled for you.") : ok(source, "toggle-off", "PowerTools disabled for you.");
            }
            var stack = platform.heldTool(player);
            if (stack == null) return fail(source, "hold-item", "Hold an item in your main hand.");
            Tool current = store.read(stack);
            if (sub.equals("clear") || sub.equals("unbind")) {
                if (stack.binding() == null) return noTool(source);
                stack.bind(null);
                return ok(source, "cleared", "Cleared all powertool bindings from your held item.");
            }
            if (sub.equals("info")) return current == null ? noTool(source) : info(source, stack, current);
            if (sub.equals("save")) {
                if (current == null) return noTool(source);
                if (!authorized(source, current.actions())) return 0;
                if (args.length < 2 || args.length > 3 || args.length == 3 && !args[2].equals("--overwrite"))
                    throw new IllegalArgumentException("/pt save <name> [--overwrite]");
                String name = NativePowerToolStore.name(args[1]);
                store.save(name, new Definition(stack.itemId(), current.actions(), true), args.length == 3);
                return ok(source, "saved", "Saved {name} to {file}.", "{name}", name, "{file}", "tools/powertools/" + name + ".json");
            }
            if (current != null && !authorized(source, current.actions())) return 0;
            var before = current == null ? new DecodedInline(PowerToolParameters.EMPTY, null) : current.actions();
            var edited = NativePowerToolEditor.edit(before, args);
            if (!authorized(source, edited)) return 0;
            if (!edited.parameters().hasBindings()) {
                stack.bind(null);
                return ok(source, "cleared", "Cleared all powertool bindings from your held item.");
            }
            if (edited.parameters().uses().requireSingleItem() && stack.count() > 1)
                return fail(source, "single-item", "Hold a single item.");
            var fresh = NativePowerToolStore.fresh(null, edited);
            String data = store.encode(stack.itemId(), fresh);
            // Reject definitions outside the same parser limits used when the item is activated.
            PowerToolCodec.decodeInlineJson(PowerToolCodec.encodeInlineJson(edited.parameters(), edited.usePermission()));
            stack.bind(data);
            if (sub.equals("add") || sub.startsWith("/") || sub.equals("set")) {
                for (var b : edited.parameters().bindings().values()) {
                    if (b.equals(before.parameters().binding(b.trigger()))) continue;
                    boolean set = sub.equals("set");
                    int index = set ? Integer.parseInt(args[1]) : b.actions().size();
                    return ok(source, set ? "action-set" : "action-added", "Action #{index} on &f{trigger}&a: {action}",
                            "{trigger}", b.trigger().id(), "{index}", Integer.toString(index), "{action}", b.actions().get(index-1).describe());
                }
            }
            return ok(source, "updated", "Set &f{setting} &ato &f{value}&a.", "{setting}", sub, "{value}", String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return fail(source, "invalid-value", "Invalid powertool setting: {reason}", "{reason}", invalid.getMessage());
        } catch (IOException failed) {
            return fail(source, "save-failed", "Could not save powertool: {reason}", "{reason}", failed.getMessage());
        }
    }

    private int saved(S source, String sub, String[] args) throws IOException {
        int pos = sub.equals("give") ? 2 : 1;
        boolean give = sub.equals("give") || sub.equals("get");
        if (args.length <= pos || args.length > pos + (give ? 2 : 1))
            throw new IllegalArgumentException("/pt " + sub + (pos == 2 ? " <player>" : "") + " <name>" + (give ? " [amount]" : ""));
        String name = NativePowerToolStore.name(args[pos]);
        Definition def = store.get(name);
        if (def == null) return fail(source, "not-found", "No saved tool named {name}.", "{name}", name);
        if (!authorized(source, def.actions())) return 0;
        if (sub.equals("delete") || sub.equals("del")) {
            store.delete(name);
            return ok(source, "deleted", "Deleted powertool {name}.", "{name}", name);
        }
        if (sub.equals("enable") || sub.equals("disable")) {
            store.save(name, new Definition(def.item(), def.actions(), sub.equals("enable")), true);
            return ok(source, sub + "d", sub.equals("enable") ? "Enabled {name}." : "Disabled {name}.", "{name}", name);
        }
        if (!def.enabled()) return fail(source, "disabled", "Disabled tool {name}.", "{name}", name);
        P player = pos == 2 ? NativeCommands.resolvePlayer(platform, source, args[1]) : NativeCommands.requirePlayer(platform, source);
        if (player == null) return 0;
        if (sub.equals("bind")) {
            var stack = platform.heldTool(player);
            if (stack == null) return fail(source, "hold-item", "Hold an item in your main hand.");
            if (stack.count() > 1 && def.actions().parameters().uses().requireSingleItem())
                return fail(source, "single-item", "Hold a single item.");
            stack.bind(store.encode(stack.itemId(), NativePowerToolStore.fresh(name, def.actions())));
            return ok(source, "bound", "Bound {name} to your held item.", "{name}", name);
        }
        int amount = args.length == pos + 2 ? Integer.parseInt(args[pos+1]) : 1;
        if (amount < 1 || amount > 64) throw new IllegalArgumentException("amount must be 1–64");
        int sent = 0;
        while (sent < amount && platform.giveTool(player, def.item(), store.encode(def.item(), NativePowerToolStore.fresh(name, def.actions())))) sent++;
        if (sent != amount) {
            NativeMessages.say(platform, source, "item.give.partial", "{prefix} &eGave {given} of {amount} to {player}.",
                    "{given}", Integer.toString(sent), "{amount}", Integer.toString(amount), "{player}", platform.name(player));
            return sent;
        }
        return ok(source, pos == 2 ? "given-other" : "given-self", "Gave {amount}x {name} to {player}.",
                "{amount}", Integer.toString(sent), "{name}", name, "{player}", platform.name(player));
    }

    private boolean authorized(S source, DecodedInline actions) {
        if (!actions.parameters().hasConsoleActions()) return true;
        if (!NativeHelpCommands.permitted(platform, source, BASE + ".console")) { denied(source); return false; }
        for (var b : actions.parameters().bindings().values()) for (var action : b.actions()) {
            if (action.isConsoleExecution() && !NativePowerTools.allowedConsole(platform.config(source), action.value())) {
                fail(source, "console-blocked", "Console command {command} is blocked.", "{command}", action.value());
                return false;
            }
        }
        return true;
    }

    private int info(S source, NativePlatform.ToolStack stack, Tool tool) {
        ok(source, "info-header", "PowerTool &f{name} &7({id})", "{name}", NativeNames.title(stack.itemId()),
                "{id}", tool.name() == null ? "inline" : tool.name());
        if (tool.actions().usePermission() != null) ok(source, "info-perm", "Use permission: {permission}",
                "{permission}", tool.actions().usePermission());
        var uses = tool.actions().parameters().uses();
        if (uses.isLimited()) ok(source, "info-uses", "Uses: {max}, recharge: {recharge}, used up when empty: {consume}",
                "{max}", tool.remaining() + "/" + uses.max(), "{recharge}", PowerToolDurations.formatMillis(uses.rechargeMillis()),
                "{consume}", Boolean.toString(uses.consumeOnEmpty()));
        for (var b : tool.actions().parameters().bindings().values()) {
            String meta = b.hand() + ", sneak=" + b.sneak() + ", cancel=" + b.cancelInteraction()
                    + (b.hasPermission() ? ", perm=" + b.requirePermission() : "")
                    + (b.hasCooldown() ? ", cd=" + PowerToolDurations.formatMillis(b.cooldownMillis()) : "");
            ok(source, "info-binding", "Trigger &f{trigger} &7({meta}):", "{trigger}", b.trigger().id(), "{meta}", meta);
            int i = 0;
            for (var a : b.actions()) ok(source, "info-action", "  &8{index}. &f{action}", "{index}", Integer.toString(++i), "{action}", a.describe());
        }
        return 1;
    }

    private int noTool(S source) { return fail(source, "not-a-powertool", "This item has no powertool bindings."); }
    private int denied(S source) {
        NativeMessages.say(platform, source, "error.no-permission", "{prefix} &cNo permission.", "{cmd}", "powertool");
        return 0;
    }
    private int ok(S source, String key, String fallback, String... args) {
        NativeMessages.say(platform, source, "tool.powertool." + key, "{prefix} &a" + fallback, args);
        return 1;
    }
    private int fail(S source, String key, String fallback, String... args) {
        NativeMessages.say(platform, source, "tool.powertool." + key, "{prefix} &c" + fallback, args);
        return 0;
    }
}
