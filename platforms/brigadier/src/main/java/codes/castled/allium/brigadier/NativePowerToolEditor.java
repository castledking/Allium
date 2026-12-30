package codes.castled.allium.brigadier;

import codes.castled.allium.tool.powertool.PowerToolAction;
import codes.castled.allium.tool.powertool.PowerToolBinding;
import codes.castled.allium.tool.powertool.PowerToolCodec.DecodedInline;
import codes.castled.allium.tool.powertool.PowerToolCooldownScope;
import codes.castled.allium.tool.powertool.PowerToolDurations;
import codes.castled.allium.tool.powertool.PowerToolSecurity;
import codes.castled.allium.tool.powertool.PowerToolTrigger;
import codes.castled.allium.tool.powertool.PowerToolUses;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Pure edits to a held tool. The command authorizes the complete result before writing it. */
final class NativePowerToolEditor {
    static final List<String> TRIGGERS = List.of("right", "left", "shift-right", "shift-left", "on-interact-entity", "on-hit");
    static final List<String> ACTIONS = List.of("command", "console", "message", "actionbar", "sound");
    private static final Set<String> ACTION_FLAGS = Set.of("--t", "--as", "--cd", "--scope", "--cdid",
            "--delay", "--perm", "--required", "--cancel", "--sneak", "--hand");

    private NativePowerToolEditor() {}

    static DecodedInline edit(DecodedInline current, String[] args) {
        if (args.length == 0) throw new IllegalArgumentException("Choose a powertool edit.");
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.startsWith("/")) return action(current, args, 0, -1);
        return switch (sub) {
            case "add" -> action(current, args, 1, -1);
            case "set" -> {
                if (args.length < 3) throw new IllegalArgumentException("Use /pt set <index> [flags] <action> <value>.");
                yield action(current, args, 2, index(args[1]));
            }
            case "remove", "rm" -> remove(current, args);
            case "uses" -> uses(current, args);
            case "cooldown", "cd", "permission", "perm", "cancel", "sneak", "hand" -> setting(current, sub, args);
            default -> throw new IllegalArgumentException("Unsupported powertool edit '" + sub + "'.");
        };
    }

    private static DecodedInline action(DecodedInline current, String[] args, int from, int replace) {
        Options options = parse(args, from, ACTION_FLAGS, true);
        List<String> text = options.words();
        if (text.isEmpty()) throw new IllegalArgumentException("Expected an action and its value.");
        boolean shorthand = text.get(0).startsWith("/");
        String type = shorthand ? "command" : PowerToolAction.normalizeType(text.get(0));
        if (!ACTIONS.contains(type)) {
            throw new IllegalArgumentException("Supported actions are " + String.join(", ", ACTIONS) + ".");
        }
        String value = String.join(" ", shorthand ? text : text.subList(1, text.size())).trim();
        Map<String, String> flags = options.flags();
        boolean console = type.equals("console");
        if (flags.containsKey("--as")) {
            if (!type.equals("command") && !console) throw new IllegalArgumentException("--as only applies to commands.");
            String actor = choice("--as", flags.get("--as"), "player", "p", "console", "c");
            boolean asConsole = actor.equals("console") || actor.equals("c");
            if (console && !asConsole) throw new IllegalArgumentException("A console command cannot run as a player.");
            console = asConsole;
        }
        if (type.equals("command") || console) {
            value = PowerToolSecurity.cleanCommand(value);
            String unknown = PowerToolSecurity.firstUnknownPlaceholder(value);
            if (unknown != null) throw new IllegalArgumentException("Unknown command placeholder {" + unknown + "}.");
        }
        if (value.isBlank()) throw new IllegalArgumentException("Action '" + type + "' requires a value.");
        long delay = PowerToolDurations.millisToTicks(duration(flags.getOrDefault("--delay", "0")));
        boolean required = bool(flags.getOrDefault("--required", "false"), "--required");
        if (required && delay > 0) throw new IllegalArgumentException("A required action cannot have a delay.");
        PowerToolAction action = new PowerToolAction(type, value, console, duration(flags.getOrDefault("--cd", "0")),
                options.scope(), flags.get("--cdid"), delay, permission(flags.get("--perm")), Map.of(), required);

        PowerToolTrigger trigger = options.trigger();
        PowerToolBinding binding = current.parameters().binding(trigger);
        if (binding == null) binding = PowerToolBinding.empty(trigger);
        if (flags.containsKey("--sneak")) binding = binding.withSneak(sneak(flags.get("--sneak")));
        if (flags.containsKey("--hand")) binding = binding.withHand(hand(flags.get("--hand")));
        if (flags.containsKey("--cancel")) binding = binding.withCancelInteraction(bool(flags.get("--cancel"), "--cancel"));
        if (replace >= 0) checkIndex(binding, replace);
        return update(current, replace < 0 ? binding.withActionAdded(action) : binding.withActionReplaced(replace, action));
    }

    private static DecodedInline remove(DecodedInline current, String[] args) {
        if (args.length > 3) throw new IllegalArgumentException("Use /pt remove [trigger] [index].");
        PowerToolTrigger trigger = args.length > 1 ? parseTrigger(args[1]) : PowerToolTrigger.RIGHT;
        PowerToolBinding binding = existing(current, trigger);
        if (args.length == 3) {
            int index = index(args[2]);
            checkIndex(binding, index);
            return update(current, binding.withActionRemoved(index));
        }
        return new DecodedInline(current.parameters().withBinding(trigger, null), current.usePermission());
    }

    private static DecodedInline setting(DecodedInline current, String sub, String[] args) {
        Set<String> allowed = switch (sub) {
            case "cooldown", "cd" -> Set.of("--t", "--scope", "--cdid");
            case "permission", "perm" -> Set.of("--t", "--tool");
            default -> Set.of("--t");
        };
        Options options = parse(args, 1, allowed, false);
        String value = options.value(sub);
        if (sub.equals("permission") || sub.equals("perm")) {
            if (!options.flags().containsKey("--t")) {
                if (!current.parameters().hasBindings()) throw new IllegalArgumentException("Add an action first.");
                return new DecodedInline(current.parameters(), permission(value));
            }
            if (options.flags().containsKey("--tool")) throw new IllegalArgumentException("Choose either --tool or --trigger.");
        }
        PowerToolBinding binding = existing(current, options.trigger());
        return update(current, switch (sub) {
            case "cooldown", "cd" -> binding.withCooldown(duration(value), options.scope(), options.flags().get("--cdid"), false);
            case "permission", "perm" -> binding.withPermission(permission(value));
            case "cancel" -> binding.withCancelInteraction(bool(value, "cancel"));
            case "sneak" -> binding.withSneak(sneak(value));
            case "hand" -> binding.withHand(hand(value));
            default -> throw new IllegalArgumentException("Unknown setting '" + sub + "'.");
        });
    }

    private static DecodedInline uses(DecodedInline current, String[] args) {
        Options options = parse(args, 1, Set.of("--consume", "--bypassable", "--recharge"), false);
        Map<String, String> flags = options.flags();
        String value = options.value("uses");
        if (value.equalsIgnoreCase("unlimited") || value.equals("-1")) {
            if (!flags.isEmpty()) throw new IllegalArgumentException("Unlimited uses take no extra flags.");
            return new DecodedInline(current.parameters().withUses(PowerToolUses.UNLIMITED), current.usePermission());
        }
        int max;
        try {
            max = Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Uses must be a number or 'unlimited'.");
        }
        if (max < 1 || max > 10_000) throw new IllegalArgumentException("Use a limit from 1 to 10000, or 'unlimited'.");
        boolean consume = bool(flags.getOrDefault("--consume", "false"), "--consume");
        boolean bypassable = bool(flags.getOrDefault("--bypassable", "true"), "--bypassable");
        long recharge = duration(flags.getOrDefault("--recharge", "0"));
        if (recharge > 86_400_000L || recharge % 1_000 != 0) {
            throw new IllegalArgumentException("Use whole seconds up to one day for --recharge.");
        }
        PowerToolUses uses = new PowerToolUses(max, consume, (int) (recharge / 1_000), !consume, bypassable);
        return new DecodedInline(current.parameters().withUses(uses), current.usePermission());
    }

    private static DecodedInline update(DecodedInline current, PowerToolBinding binding) {
        return new DecodedInline(current.parameters().withBinding(binding.trigger(), binding), current.usePermission());
    }

    private static PowerToolBinding existing(DecodedInline current, PowerToolTrigger trigger) {
        PowerToolBinding binding = current.parameters().binding(trigger);
        if (binding == null) throw new IllegalArgumentException("No action is bound to '" + trigger.id() + "'.");
        return binding;
    }

    /** Flags precede an action. Once the action starts, even --words are part of its value. */
    private static Options parse(String[] args, int start, Set<String> allowed, boolean action) {
        Map<String, String> flags = new HashMap<>();
        List<String> words = new ArrayList<>();
        for (int i = start; i < args.length; i++) {
            String token = args[i];
            if (!token.startsWith("--")) {
                if (action) {
                    words.addAll(Arrays.asList(args).subList(i, args.length));
                    break;
                }
                words.add(token);
                continue;
            }
            String flag = switch (token.toLowerCase(Locale.ROOT)) {
                case "--trigger" -> "--t";
                case "--cooldown" -> "--cd";
                case "--cooldown-id", "--id" -> "--cdid";
                case "--permission" -> "--perm";
                default -> token.toLowerCase(Locale.ROOT);
            };
            if (!allowed.contains(flag)) throw new IllegalArgumentException("Unsupported flag '" + token + "'.");
            if (flags.containsKey(flag)) throw new IllegalArgumentException("Duplicate flag '" + token + "'.");
            if (flag.equals("--tool")) {
                flags.put(flag, "true");
            } else {
                if (++i >= args.length || args[i].isBlank() || args[i].startsWith("--")) {
                    throw new IllegalArgumentException("Missing value for " + token + ".");
                }
                flags.put(flag, args[i]);
            }
        }
        return new Options(flags, words);
    }

    private record Options(Map<String, String> flags, List<String> words) {
        String value(String sub) {
            if (words.size() != 1) throw new IllegalArgumentException("Expected one value for " + sub + ".");
            return words.get(0);
        }

        PowerToolTrigger trigger() {
            return parseTrigger(flags.getOrDefault("--t", "right"));
        }

        PowerToolCooldownScope scope() {
            PowerToolCooldownScope scope = PowerToolCooldownScope.parse(flags.getOrDefault("--scope", "player"));
            if (scope == null) throw new IllegalArgumentException("--scope must be player, item or global.");
            return scope;
        }
    }

    private static PowerToolTrigger parseTrigger(String raw) {
        PowerToolTrigger trigger = PowerToolTrigger.parse(raw);
        if (trigger == null || !TRIGGERS.contains(trigger.id())) {
            throw new IllegalArgumentException("Supported triggers are " + String.join(", ", TRIGGERS) + ".");
        }
        return trigger;
    }

    private static int index(String raw) {
        try {
            int number = Integer.parseInt(raw);
            if (number >= 1) return number - 1;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException("Action numbers start at 1.");
    }

    private static void checkIndex(PowerToolBinding binding, int index) {
        if (index >= binding.actions().size()) {
            throw new IllegalArgumentException("Trigger '" + binding.trigger().id() + "' has " + binding.actions().size() + " actions.");
        }
    }

    private static long duration(String raw) {
        try {
            long millis = PowerToolDurations.parseMillis(raw);
            Math.addExact(System.currentTimeMillis(), millis);
            return millis;
        } catch (ArithmeticException | NumberFormatException overflow) {
            throw new IllegalArgumentException("Duration '" + raw + "' is too large.");
        }
    }

    private static String permission(String raw) {
        return raw == null || raw.equalsIgnoreCase("none") || raw.equalsIgnoreCase("clear") ? null : raw.toLowerCase(Locale.ROOT);
    }

    private static boolean bool(String raw, String setting) {
        return Boolean.parseBoolean(choice(setting, raw, "true", "false"));
    }

    private static String sneak(String raw) {
        return choice("sneak", raw, "any", "require", "disallow");
    }

    private static String hand(String raw) {
        return choice("hand", raw, "main", "off", "both");
    }

    private static String choice(String name, String raw, String... options) {
        String normalized = raw.toLowerCase(Locale.ROOT);
        if (!Arrays.asList(options).contains(normalized)) {
            throw new IllegalArgumentException("Expected " + name + " to be one of " + String.join(", ", options) + ".");
        }
        return normalized;
    }
}
