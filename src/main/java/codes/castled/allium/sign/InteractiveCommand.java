package codes.castled.allium.sign;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A saved action list. A new list with the same name never inherits deleted bindings. */
record InteractiveCommand(String name, UUID id, boolean published, String permission, int cooldown,
                          List<String> lines, List<Action> actions) {
    private static final Pattern HEADER = Pattern.compile("(?i)^\\[ic:([a-z0-9_-]{1,32})]$");
    private static final Pattern ARGUMENT = Pattern.compile("\\$([1-3])(?!\\d)");
    private static final Pattern LINE = Pattern.compile("(?i)^\\[line[:= ]([1-4])]\\s*");
    static final List<String> LINE_TAGS = List.of("[line:1]", "[line:2]", "[line:3]", "[line:4]");
    static final List<String> TAGS = List.of("[console]", "[chat]", "[player]", "[msg]", "[sound]",
            "[delay]", "[broadcast]", "[title]", "[subtitle]", "[actionbar]", "[perm]");

    InteractiveCommand {
        name = name.toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9_-]{1,32}")) throw new IllegalArgumentException("Use 1–32 letters, digits, underscores or hyphens.");
        if (!permission.isEmpty() && !permission.matches("[A-Za-z0-9_.-]{1,128}")) throw new IllegalArgumentException("Invalid permission.");
        if (cooldown < 0 || cooldown > 1_728_000) throw new IllegalArgumentException("Cooldown must be 0–1728000 ticks.");
        if (lines.size() != 4 || lines.stream().anyMatch(line -> line.length() > 220)) throw new IllegalArgumentException("Use four lines of up to 220 characters.");
        if (actions.size() > 64) throw new IllegalArgumentException("Use at most 64 actions.");
        lines = List.copyOf(lines);
        actions = List.copyOf(actions);
    }

    static InteractiveCommand create(String name) {
        return new InteractiveCommand(name, UUID.randomUUID(), false, "", 0, List.of("", "", "", ""), List.of());
    }

    static String header(String first) {
        if (first == null) return null;
        Matcher match = HEADER.matcher(first.trim());
        return match.matches() ? match.group(1).toLowerCase(Locale.ROOT) : null;
    }

    boolean hasLineActions() {
        return actions.stream().anyMatch(action -> action.signLine() != 0);
    }

    /** Line zero denotes an ordinary block, an entity, or a hit outside the text surface. */
    List<Action> actionsFor(int signLine) {
        if (!hasLineActions()) return actions;
        return actions.stream().filter(action -> action.signLine() == 0 || action.signLine() == signLine).toList();
    }

    boolean privileged() {
        return actions.stream().anyMatch(a -> a.kind == Kind.CONSOLE);
    }

    /** The sign's three data lines are single arguments, never command names, selectors or markup. */
    static List<String> arguments(String... input) {
        if (input.length != 3) throw new IllegalArgumentException("Use one argument per sign line.");
        for (String value : input) {
            if (!value.isEmpty() && !value.matches("[A-Za-z0-9_][A-Za-z0-9_.+-]{0,63}")) {
                throw new IllegalArgumentException("Use one simple name or number per sign line.");
            }
        }
        return List.of(input);
    }

    static String substitute(String template, List<String> args) {
        return ARGUMENT.matcher(template).replaceAll(match -> {
            String value = args.get(Integer.parseInt(match.group(1)) - 1);
            if (value.isEmpty()) throw new IllegalArgumentException("Missing sign argument $" + match.group(1) + ".");
            return Matcher.quoteReplacement(value);
        });
    }

    enum Kind { CONSOLE, CHAT, MSG, SOUND, DELAY, BROADCAST, TITLE, SUBTITLE, ACTIONBAR, PERM }

    record Action(Kind kind, String text, int ticks, float volume, float pitch, int signLine) {
        static Action parse(String raw) {
            String line = raw.trim();
            int signLine = 0;
            Matcher target = LINE.matcher(line);
            if (target.find()) {
                signLine = Integer.parseInt(target.group(1));
                line = line.substring(target.end());
            }
            if (line.regionMatches(true, 0, "[line", 0, 5) || line.isEmpty() && signLine != 0) {
                throw new IllegalArgumentException("Prefix one action with [line:1] through [line:4], e.g. [line:2] [player] /warp shop.");
            }
            int end = line.indexOf(']');
            if (!line.startsWith("[") || end < 2) throw new IllegalArgumentException("Start with an action tag such as [msg] or [chat].");
            String tag = line.substring(1, end).toUpperCase(Locale.ROOT);
            Kind kind;
            try {
                kind = switch (tag) {
                    case "PLAYER" -> Kind.CHAT;
                    case "MESSAGE" -> Kind.MSG;
                    case "BC" -> Kind.BROADCAST;
                    case "PERMISSION" -> Kind.PERM;
                    default -> Kind.valueOf(tag);
                };
            } catch (IllegalArgumentException unknown) {
                throw new IllegalArgumentException("Unknown action tag. Use " + String.join(" ", TAGS));
            }
            String text = line.substring(end + 1).trim();
            if (kind == Kind.CONSOLE && text.startsWith("/")) text = text.substring(1).stripLeading();
            if (kind == Kind.MSG && text.length() > 1 && text.startsWith("\"") && text.endsWith("\"")) text = text.substring(1, text.length() - 1);
            if (text.isBlank() || text.length() > 1024 || text.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Enter the action on one line.");
            }
            if (kind == Kind.CONSOLE || kind == Kind.CHAT && text.startsWith("/")) {
                String root = text.split("\\s+", 2)[0];
                if (root.equals("/") || root.contains("$") || root.contains("%") || root.contains("[")) {
                    throw new IllegalArgumentException("Write the command name literally.");
                }
            }
            if (kind == Kind.PERM && !text.matches("[A-Za-z0-9_.-]{1,128}")) throw new IllegalArgumentException("Invalid permission.");
            if (kind == Kind.DELAY) {
                String amount = text.replaceFirst("(?i)\\s+ticks?$", "");
                int ticks = number(amount, 1, 72000, "Use [delay] <1-72000> ticks.");
                return new Action(kind, amount, ticks, 1, 1, signLine);
            }
            if (kind == Kind.SOUND) {
                String[] parts = text.split("\\s+");
                if (parts.length > 3 || !parts[0].matches("[a-zA-Z0-9_.:/-]+")) {
                    throw new IllegalArgumentException("Use [sound] <type> [volume] [pitch].");
                }
                return new Action(kind, text, 0, parts.length > 1 ? decimal(parts[1], 16) : 1, parts.length > 2 ? decimal(parts[2], 2) : 1, signLine);
            }
            return new Action(kind, text, 0, 1, 1, signLine);
        }

        private static float decimal(String value, int max) {
            try {
                float decimal = Float.parseFloat(value);
                if (Float.isFinite(decimal) && decimal >= 0 && decimal <= max) return decimal;
            } catch (NumberFormatException ignored) { }
            throw new IllegalArgumentException("Use volume 0–16 and pitch 0–2.");
        }

        String line() {
            String prefix = signLine == 0 ? "" : LINE_TAGS.get(signLine - 1) + " ";
            return prefix + "[" + kind.name().toLowerCase(Locale.ROOT) + "] " + text;
        }

        String render(String player, List<String> args, UnaryOperator<String> expand) {
            String body = substitute(text, args).replace("[playerName]", player)
                    .replace("%player%", player).replace("%player_name%", player);
            String result = expand.apply(body);
            if (result == null || result.isBlank() || result.chars().anyMatch(Character::isISOControl)
                    || kind == Kind.CHAT && !text.startsWith("/") && result.stripLeading().startsWith("/")) {
                throw new IllegalArgumentException("Invalid expanded action.");
            }
            return result;
        }
    }

    static int number(String input, int min, int max, String message) {
        try {
            int value = Integer.parseInt(input);
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException(message);
    }
}
