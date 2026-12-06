package codes.castled.allium.condition;

import codes.castled.allium.condition.ConditionContext.Side;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A check on a player, written as text in a config file: menus' {@code when}, a broadcast's
 * condition, and other places that show something only to some players.
 *
 * <pre>
 * permission:allium.fly                      the player has the permission (also perm:)
 * world:world,world_nether                   the player is in one of these worlds
 * gamemode:survival,adventure                the player's game mode is one of these
 * region:spawn                               the player stands in this WorldGuard region
 * afk / vanished                             the player is away, or vanished
 * %vault_eco_balance% &gt;= 1000                 compare numbers: == != &gt; &gt;= &lt; &lt;=
 * %player_name% == Steve                     compare text exactly: == !=
 * %player_name% =~ "^[A-M]"                  a regular expression finds a match: =~ !~
 * %allium_afk%                               a placeholder that reads true, yes, on or 1
 * viewer:permission:allium.staff             the player looking, for nametags and other relational text
 * !afk &amp;&amp; (world:spawn || permission:x)       not / and / or, also written not, and, or
 * </pre>
 *
 * <p>Quote text that has spaces: {@code %rank% == "Knight of Ni"}, {@code world:'my world'},
 * {@code data:greeting="hi there"}. Inside quotes, a backslash escapes the next character. A mistake is
 * reported when the condition is read, with its column, so a typo shows at load rather than as a
 * check that is always false.
 */
public final class Condition {

    /** True for everyone. */
    public static final Condition ALWAYS = new Condition("true", Constant.TRUE, false);

    static final int MAX_LENGTH = 2048;
    static final int MAX_DEPTH = 32;

    private static final Set<String> GAME_MODES = Collections.unmodifiableSet(new LinkedHashSet<String>(
            java.util.Arrays.asList("survival", "creative", "adventure", "spectator")));
    private static final Pattern GROUPED_NUMBER = Pattern.compile("[+-]?\\d{1,3}(,\\d{3})+(\\.\\d+)?");
    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)");

    private final String source;
    private final Node root;
    private final boolean relational;

    private Condition(String source, Node root, boolean relational) {
        this.source = source;
        this.root = root;
        this.relational = relational;
    }

    /** Reads {@code source}; blank is {@link #ALWAYS}. */
    public static Condition parse(String source) {
        return parse(source, Collections.<String>emptySet());
    }

    /**
     * Reads {@code source}, also accepting {@code name:argument} for each name in
     * {@code customChecks} (answered by {@link ConditionContext#custom}).
     *
     * @throws ConditionSyntaxException naming the mistake and its column
     */
    public static Condition parse(String source, Collection<String> customChecks) {
        final Set<String> names = new HashSet<String>();
        for (String name : customChecks) names.add(name.toLowerCase(Locale.ROOT));
        return parse(source, new Checks() {
            @Override
            public boolean has(String name) {
                return names.contains(name);
            }
        });
    }

    /**
     * Reads {@code source}, also accepting {@code name:argument} for each check {@code customChecks}
     * has, which it can refuse when the condition is read.
     *
     * @throws ConditionSyntaxException naming the mistake and its column
     */
    public static Condition parse(String source, Checks customChecks) {
        if (source == null || source.trim().isEmpty()) return ALWAYS;
        if (source.length() > MAX_LENGTH) {
            throw new ConditionSyntaxException("A condition is limited to " + MAX_LENGTH + " characters", MAX_LENGTH + 1);
        }
        Parser parser = new Parser(tokens(source), customChecks);
        Node root = parser.expression(0);
        Token end = parser.peek();
        if (end.kind != Kind.END) {
            throw new ConditionSyntaxException(end.kind == Kind.CLOSE ? "Unmatched ')'"
                    : "Expected && or || before '" + end.text + "'", end.column);
        }
        return new Condition(source.trim(), root, parser.relational);
    }

    /** A context's own checks, written {@code name:argument}, known when a condition is read. */
    public interface Checks {

        /** Whether {@code name} (lower case) is one of them. */
        boolean has(String name);

        /**
         * Refuses an argument the check cannot use.
         *
         * @throws IllegalArgumentException saying what is wrong with it
         */
        default void validate(String name, String argument) {
        }
    }

    /** True when every one of {@code conditions} is; {@link #ALWAYS} for none. */
    public static Condition all(List<Condition> conditions) {
        return combine(conditions, true);
    }

    /** True when any of {@code conditions} is; {@link #ALWAYS} for none. */
    public static Condition any(List<Condition> conditions) {
        return combine(conditions, false);
    }

    private static Condition combine(List<Condition> conditions, boolean all) {
        if (conditions.isEmpty()) return ALWAYS;
        if (conditions.size() == 1) return conditions.get(0);
        List<Node> nodes = new ArrayList<Node>();
        StringBuilder text = new StringBuilder();
        boolean relational = false;
        for (Condition condition : conditions) {
            nodes.add(condition.root);
            if (text.length() > 0) text.append(all ? " && " : " || ");
            text.append('(').append(condition.source).append(')');
            relational |= condition.relational;
        }
        return new Condition(text.toString(), all ? new And(nodes) : new Or(nodes), relational);
    }

    public boolean test(ConditionContext context) {
        return root.test(context);
    }

    /** The condition as written. */
    public String source() {
        return source;
    }

    /**
     * Whether the result can differ between viewers: it reads {@code viewer:} or a relational
     * placeholder. Otherwise one answer per subject serves every viewer.
     */
    public boolean relational() {
        return relational;
    }

    @Override
    public String toString() {
        return source;
    }

    // ---- evaluation ----

    private interface Node {
        boolean test(ConditionContext context);
    }

    private enum Constant implements Node {
        TRUE, FALSE;

        @Override
        public boolean test(ConditionContext context) {
            return this == TRUE;
        }
    }

    private static final class And implements Node {
        private final List<Node> parts;

        And(List<Node> parts) {
            this.parts = parts;
        }

        @Override
        public boolean test(ConditionContext context) {
            for (Node part : parts) if (!part.test(context)) return false;
            return true;
        }
    }

    private static final class Or implements Node {
        private final List<Node> parts;

        Or(List<Node> parts) {
            this.parts = parts;
        }

        @Override
        public boolean test(ConditionContext context) {
            for (Node part : parts) if (part.test(context)) return true;
            return false;
        }
    }

    private static final class Not implements Node {
        private final Node inner;

        Not(Node inner) {
            this.inner = inner;
        }

        @Override
        public boolean test(ConditionContext context) {
            return !inner.test(context);
        }
    }

    private enum Check { PERMISSION, WORLD, GAME_MODE, REGION, AFK, VANISHED, CUSTOM }

    private static final class Fact implements Node {
        private final Check check;
        private final Side side;
        private final String name;
        private final List<String> values;

        Fact(Check check, Side side, String name, List<String> values) {
            this.check = check;
            this.side = side;
            this.name = name;
            this.values = values;
        }

        @Override
        public boolean test(ConditionContext context) {
            switch (check) {
                case PERMISSION:
                    return context.permission(side, values.get(0));
                case WORLD:
                    return anyIgnoringCase(context.world(side));
                case GAME_MODE:
                    return anyIgnoringCase(context.gameMode(side));
                case REGION:
                    for (String region : values) if (context.inRegion(side, region)) return true;
                    return false;
                case AFK:
                    return context.afk(side);
                case VANISHED:
                    return context.vanished(side);
                default:
                    return Boolean.TRUE.equals(context.custom(side, name, values.get(0)));
            }
        }

        private boolean anyIgnoringCase(String actual) {
            if (actual == null) return false;
            for (String value : values) if (value.equalsIgnoreCase(actual)) return true;
            return false;
        }
    }

    private static final class Operand {
        private final Side side;
        private final String text;
        private final boolean placeholders;

        Operand(Side side, String text) {
            this.side = side;
            this.text = text;
            this.placeholders = text.indexOf('%') >= 0;
        }

        String value(ConditionContext context) {
            if (!placeholders) return text;
            String value = context.placeholders(side, text);
            return value == null ? "" : value;
        }
    }

    private static final class Truthy implements Node {
        private final Operand operand;

        Truthy(Operand operand) {
            this.operand = operand;
        }

        @Override
        public boolean test(ConditionContext context) {
            String value = operand.value(context).trim();
            return value.equalsIgnoreCase("true") || value.equalsIgnoreCase("yes")
                    || value.equalsIgnoreCase("on") || value.equals("1");
        }
    }

    private static final class Comparison implements Node {
        private final Operand left;
        private final String operator;
        private final Operand right;
        private final Pattern pattern;

        Comparison(Operand left, String operator, Operand right, Pattern pattern) {
            this.left = left;
            this.operator = operator;
            this.right = right;
            this.pattern = pattern;
        }

        @Override
        public boolean test(ConditionContext context) {
            String actual = left.value(context);
            if (pattern != null) return pattern.matcher(actual).find() == operator.equals("=~");
            String expected = right.value(context);
            BigDecimal a = number(actual);
            BigDecimal b = number(expected);
            if (operator.equals("==") || operator.equals("!=")) {
                boolean equal = a != null && b != null ? a.compareTo(b) == 0 : actual.equals(expected);
                return equal == operator.equals("==");
            }
            if (a == null || b == null) return false;
            int order = a.compareTo(b);
            if (operator.equals(">")) return order > 0;
            if (operator.equals(">=")) return order >= 0;
            if (operator.equals("<")) return order < 0;
            return order <= 0;
        }
    }

    /** {@code text} as a number: {@code 12}, {@code -3.5}, {@code 1,234.5}; null when it is not one. */
    static BigDecimal number(String text) {
        String trimmed = text.trim();
        if (GROUPED_NUMBER.matcher(trimmed).matches()) trimmed = trimmed.replace(",", "");
        if (!NUMBER.matcher(trimmed).matches()) return null;
        try {
            return new BigDecimal(trimmed.startsWith("+") ? trimmed.substring(1) : trimmed);
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    // ---- reading ----

    private enum Kind { OPEN, CLOSE, AND, OR, NOT, COMPARE, WORD, QUOTED, END }

    private static final class Token {
        final Kind kind;
        final String text;
        final int column;

        Token(Kind kind, String text, int column) {
            this.kind = kind;
            this.text = text;
            this.column = column;
        }
    }

    private static final String[] OPERATORS = {"&&", "||", "==", "!=", ">=", "<=", "=~", "!~", ">", "<"};

    private static String operatorAt(String source, int at) {
        for (String operator : OPERATORS) if (source.startsWith(operator, at)) return operator;
        return null;
    }

    private static List<Token> tokens(String source) {
        List<Token> tokens = new ArrayList<Token>();
        int at = 0;
        int length = source.length();
        while (at < length) {
            char c = source.charAt(at);
            int column = at + 1;
            if (Character.isWhitespace(c)) {
                at++;
            } else if (c == '(' || c == ')') {
                tokens.add(new Token(c == '(' ? Kind.OPEN : Kind.CLOSE, String.valueOf(c), column));
                at++;
            } else if (c == '"' || c == '\'') {
                StringBuilder text = new StringBuilder();
                at = quoted(source, at, text);
                tokens.add(new Token(Kind.QUOTED, text.toString(), column));
            } else {
                String operator = operatorAt(source, at);
                if (operator != null) {
                    Kind kind = operator.equals("&&") ? Kind.AND : operator.equals("||") ? Kind.OR : Kind.COMPARE;
                    tokens.add(new Token(kind, operator, column));
                    at += operator.length();
                } else if (c == '!') {
                    tokens.add(new Token(Kind.NOT, "!", column));
                    at++;
                } else {
                    StringBuilder text = new StringBuilder();
                    int end = at;
                    while (end < length) {
                        char next = source.charAt(end);
                        if (Character.isWhitespace(next) || next == '(' || next == ')' || operatorAt(source, end) != null) break;
                        char before = end > at ? source.charAt(end - 1) : ' ';
                        if ((next == '"' || next == '\'') && (before == ':' || before == '=' || before == ',')) {
                            // world:"a b",'c d' or data:key='some value': the quotes keep the spaces.
                            end = quoted(source, end, text);
                        } else {
                            text.append(next);
                            end++;
                        }
                    }
                    String word = text.toString();
                    String lower = word.toLowerCase(Locale.ROOT);
                    Kind kind = lower.equals("and") ? Kind.AND : lower.equals("or") ? Kind.OR
                            : lower.equals("not") ? Kind.NOT : Kind.WORD;
                    tokens.add(new Token(kind, word, column));
                    at = end;
                }
            }
        }
        tokens.add(new Token(Kind.END, "", length + 1));
        return tokens;
    }

    /** Reads the quoted text starting at {@code start} into {@code text}; returns the index after it. */
    private static int quoted(String source, int start, StringBuilder text) {
        char quote = source.charAt(start);
        int end = start + 1;
        while (true) {
            if (end >= source.length()) throw new ConditionSyntaxException("Unclosed " + quote + " quote", start + 1);
            char next = source.charAt(end);
            if (next == '\\' && end + 1 < source.length()) {
                text.append(source.charAt(end + 1));
                end += 2;
            } else if (next == quote) {
                return end + 1;
            } else {
                text.append(next);
                end++;
            }
        }
    }

    private static final class Parser {
        private final List<Token> tokens;
        private final Checks custom;
        private int position;
        boolean relational;

        Parser(List<Token> tokens, Checks custom) {
            this.tokens = tokens;
            this.custom = custom;
        }

        Token peek() {
            return tokens.get(position);
        }

        private Token take() {
            return tokens.get(position++);
        }

        Node expression(int depth) {
            List<Node> parts = new ArrayList<Node>();
            parts.add(conjunction(depth));
            while (peek().kind == Kind.OR) {
                take();
                parts.add(conjunction(depth));
            }
            return parts.size() == 1 ? parts.get(0) : new Or(parts);
        }

        private Node conjunction(int depth) {
            List<Node> parts = new ArrayList<Node>();
            parts.add(unary(depth));
            while (peek().kind == Kind.AND) {
                take();
                parts.add(unary(depth));
            }
            return parts.size() == 1 ? parts.get(0) : new And(parts);
        }

        private Node unary(int depth) {
            if (peek().kind == Kind.NOT) {
                Token not = take();
                deeper(depth, not);
                return new Not(unary(depth + 1));
            }
            return primary(depth);
        }

        private void deeper(int depth, Token at) {
            if (depth + 1 > MAX_DEPTH) {
                throw new ConditionSyntaxException("A condition nests at most " + MAX_DEPTH + " levels", at.column);
            }
        }

        private Node primary(int depth) {
            Token token = take();
            switch (token.kind) {
                case OPEN: {
                    deeper(depth, token);
                    if (peek().kind == Kind.CLOSE) throw new ConditionSyntaxException("Empty parentheses", token.column);
                    Node inner = expression(depth + 1);
                    Token close = take();
                    if (close.kind != Kind.CLOSE) {
                        throw new ConditionSyntaxException("Expected ')' to close the '(' at column " + token.column, close.column);
                    }
                    return inner;
                }
                case WORD:
                case QUOTED: {
                    if (peek().kind == Kind.COMPARE) return comparison(token, take());
                    if (token.kind == Kind.QUOTED) return new Truthy(operand(token));
                    return check(token);
                }
                case END:
                    throw new ConditionSyntaxException(position == 1 ? "Expected a check" : "Expected a check after '"
                            + tokens.get(position - 2).text + "'", token.column);
                case COMPARE:
                    throw new ConditionSyntaxException("Expected a value before '" + token.text + "'", token.column);
                default:
                    throw new ConditionSyntaxException("Expected a check, not '" + token.text + "'", token.column);
            }
        }

        private Node comparison(Token leftToken, Token operator) {
            Token rightToken = take();
            if (rightToken.kind != Kind.WORD && rightToken.kind != Kind.QUOTED) {
                throw new ConditionSyntaxException("Expected a value after '" + operator.text + "'", rightToken.column);
            }
            Operand left = operand(leftToken);
            if (operator.text.equals("=~") || operator.text.equals("!~")) {
                try {
                    return new Comparison(left, operator.text, null, Pattern.compile(rightToken.text));
                } catch (PatternSyntaxException invalid) {
                    throw new ConditionSyntaxException("Invalid pattern '" + rightToken.text + "': "
                            + invalid.getDescription(), rightToken.column);
                }
            }
            return new Comparison(left, operator.text, operand(rightToken), null);
        }

        private Operand operand(Token token) {
            Side side = Side.SUBJECT;
            String text = token.text;
            if (token.kind == Kind.WORD && startsWithIgnoringCase(text, "viewer:")) {
                side = Side.VIEWER;
                text = text.substring("viewer:".length());
                relational = true;
            }
            if (text.toLowerCase(Locale.ROOT).contains("%rel_")) relational = true;
            return new Operand(side, text);
        }

        private Node check(Token token) {
            String word = token.text;
            Side side = Side.SUBJECT;
            if (startsWithIgnoringCase(word, "viewer:")) {
                side = Side.VIEWER;
                word = word.substring("viewer:".length());
                relational = true;
            }
            if (word.indexOf('%') >= 0) return new Truthy(operand(token));
            String lower = word.toLowerCase(Locale.ROOT);
            if (lower.equals("true")) return Constant.TRUE;
            if (lower.equals("false")) return Constant.FALSE;
            if (lower.equals("afk")) return new Fact(Check.AFK, side, "afk", Collections.<String>emptyList());
            if (lower.equals("vanished")) return new Fact(Check.VANISHED, side, "vanished", Collections.<String>emptyList());
            int colon = word.indexOf(':');
            if (colon > 0) {
                String name = lower.substring(0, colon);
                String argument = word.substring(colon + 1);
                int column = token.column + token.text.length() - word.length() + colon + 1;
                if (name.equals("permission") || name.equals("perm")) {
                    return new Fact(Check.PERMISSION, side, name, one(name, argument, column));
                }
                if (name.equals("world")) return new Fact(Check.WORLD, side, name, list(name, argument, column));
                if (name.equals("gamemode")) {
                    List<String> modes = list(name, argument, column);
                    for (String mode : modes) {
                        if (!GAME_MODES.contains(mode.toLowerCase(Locale.ROOT))) {
                            throw new ConditionSyntaxException("Unknown game mode '" + mode + "' (use "
                                    + String.join(", ", GAME_MODES) + ")", column);
                        }
                    }
                    return new Fact(Check.GAME_MODE, side, name, modes);
                }
                if (name.equals("region")) return new Fact(Check.REGION, side, name, list(name, argument, column));
                if (custom.has(name)) {
                    List<String> value = one(name, argument, column);
                    try {
                        custom.validate(name, argument);
                    } catch (IllegalArgumentException refused) {
                        throw new ConditionSyntaxException(name + ": " + refused.getMessage(), column);
                    }
                    return new Fact(Check.CUSTOM, side, name, value);
                }
            }
            throw new ConditionSyntaxException("Unknown check '" + token.text + "'", token.column);
        }

        private List<String> one(String name, String argument, int column) {
            if (argument.isEmpty()) throw new ConditionSyntaxException(name + ": needs a value", column);
            return Collections.singletonList(argument);
        }

        private List<String> list(String name, String argument, int column) {
            List<String> values = new ArrayList<String>();
            for (String value : argument.split(",", -1)) {
                if (value.isEmpty()) throw new ConditionSyntaxException(name + ": needs a value between commas", column);
                values.add(value);
            }
            return Collections.unmodifiableList(values);
        }

        private static boolean startsWithIgnoringCase(String text, String prefix) {
            return text.regionMatches(true, 0, prefix, 0, prefix.length());
        }
    }
}
