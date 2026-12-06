package codes.castled.allium.condition;

import codes.castled.allium.condition.ConditionContext.Side;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConditionTest {

    /** One player's facts per side, and a record of the placeholders asked for. */
    static class Facts implements ConditionContext {
        final Map<Side, Set<String>> permissions = new EnumMap<>(Side.class);
        final Map<Side, String> worlds = new EnumMap<>(Side.class);
        final Map<Side, String> modes = new EnumMap<>(Side.class);
        final Map<Side, Boolean> afk = new EnumMap<>(Side.class);
        final Map<Side, Boolean> vanished = new EnumMap<>(Side.class);
        final Map<Side, Set<String>> regions = new EnumMap<>(Side.class);
        final Map<String, String> values = new HashMap<>();
        final List<String> asked = new ArrayList<>();

        Facts() {
            for (Side side : Side.values()) {
                permissions.put(side, new HashSet<>());
                regions.put(side, new HashSet<>());
                worlds.put(side, "world");
                modes.put(side, "survival");
                afk.put(side, false);
                vanished.put(side, false);
            }
        }

        @Override public boolean permission(Side side, String node) { return permissions.get(side).contains(node); }
        @Override public String world(Side side) { return worlds.get(side); }
        @Override public String gameMode(Side side) { return modes.get(side); }
        @Override public boolean afk(Side side) { return afk.get(side); }
        @Override public boolean vanished(Side side) { return vanished.get(side); }
        @Override public boolean inRegion(Side side, String region) { return regions.get(side).contains(region); }

        @Override
        public String placeholders(Side side, String text) {
            asked.add(side + " " + text);
            String result = text;
            for (Map.Entry<String, String> value : values.entrySet()) {
                String key = value.getKey();
                boolean viewerKey = key.startsWith("VIEWER ");
                if (viewerKey != (side == Side.VIEWER)) continue;
                result = result.replace(viewerKey ? key.substring(7) : key, value.getValue());
            }
            return result;
        }

        @Override
        public Boolean custom(Side side, String name, String argument) {
            return name.equals("data") ? argument.equals("tutorial=done") : null;
        }
    }

    private static boolean test(String condition, Facts facts) {
        return Condition.parse(condition, List.of("data")).test(facts);
    }

    @Test
    void blankIsAlwaysTrue() {
        assertSame(Condition.ALWAYS, Condition.parse(null));
        assertSame(Condition.ALWAYS, Condition.parse("   "));
        assertTrue(Condition.ALWAYS.test(new Facts()));
    }

    @Test
    void readsThePlayersFacts() {
        Facts facts = new Facts();
        facts.permissions.get(Side.SUBJECT).add("allium.fly");
        facts.worlds.put(Side.SUBJECT, "world_nether");
        facts.modes.put(Side.SUBJECT, "creative");
        facts.regions.get(Side.SUBJECT).add("spawn");

        assertTrue(test("permission:allium.fly", facts));
        assertTrue(test("perm:allium.fly", facts));
        assertFalse(test("permission:allium.god", facts));
        assertTrue(test("world:world,World_Nether", facts), "world names ignore case");
        assertFalse(test("world:world", facts));
        assertTrue(test("gamemode:survival,creative", facts));
        assertTrue(test("region:arena,spawn", facts));
        assertFalse(test("afk", facts));
        facts.afk.put(Side.SUBJECT, true);
        facts.vanished.put(Side.SUBJECT, true);
        assertTrue(test("afk && vanished", facts));
        assertTrue(test("data:tutorial=done", facts));
        assertFalse(test("data:tutorial=started", facts));
        assertTrue(test("TRUE and not false", facts));
    }

    @Test
    void combinesWithNotAndOrInTheUsualOrder() {
        Facts facts = new Facts();
        facts.permissions.get(Side.SUBJECT).add("a");
        assertTrue(test("permission:a || permission:b && permission:c", facts), "&& binds tighter than ||");
        assertFalse(test("(permission:a || permission:b) && permission:c", facts));
        assertTrue(test("!permission:b", facts));
        assertTrue(test("! permission:b", facts));
        assertTrue(test("not not permission:a", facts));
        assertTrue(test("!(permission:b || afk)", facts));
        assertTrue(test("permission:a and (afk or !vanished)", facts));
    }

    @Test
    void comparesNumbersAsNumbersAndTextExactly() {
        Facts facts = new Facts();
        facts.values.put("%balance%", "1,250.50");
        facts.values.put("%level%", "7");
        facts.values.put("%name%", "Steve");
        facts.values.put("%rank%", "Knight of Ni");

        assertTrue(test("%balance% >= 1000", facts));
        assertTrue(test("%balance% > 1250.4", facts));
        assertFalse(test("%balance% < 1000", facts));
        assertTrue(test("%level% == 7.0", facts), "numbers compare by value");
        assertTrue(test("%level% <= 7 && %level% != 8", facts));
        assertTrue(test("%name% == Steve", facts));
        assertFalse(test("%name% == steve", facts), "text compares exactly");
        assertTrue(test("%name% != Alex", facts));
        assertTrue(test("%rank% == \"Knight of Ni\"", facts));
        assertTrue(test("'Knight of Ni' == %rank%", facts));
        assertFalse(test("%name% > 5", facts), "text is not a number");
        assertTrue(test("%level%>=5&&%name%==Steve", facts), "operators also work without spaces");
    }

    @Test
    void aQuotedValueKeepsItsSpaces() {
        Facts facts = new Facts();
        facts.worlds.put(Side.SUBJECT, "my world");
        assertTrue(test("world:'my world'", facts));
        assertTrue(test("world:\"other\",\"my world\"", facts));
        assertTrue(test("!world:\"my\" && world:'my world'", facts));
        Condition data = Condition.parse("data:greeting=\"hi there\"", List.of("data"));
        Facts greeted = new Facts() {
            @Override
            public Boolean custom(Side side, String name, String argument) {
                return argument.equals("greeting=hi there");
            }
        };
        assertTrue(data.test(greeted));
        assertTrue(test("%name%'s == x || true", facts), "a quote inside a word is just a character");
    }

    @Test
    void matchesPatterns() {
        Facts facts = new Facts();
        facts.values.put("%name%", "Steve");
        assertTrue(test("%name% =~ \"^[A-M]|^S\"", facts));
        assertTrue(test("%name% =~ \"(?i)^steve$\"", facts));
        assertTrue(test("%name% !~ \"^Alex\"", facts));
        assertFalse(test("%name% =~ \"^Alex\"", facts));
    }

    @Test
    void aLonePlaceholderReadsAsYesOrNo() {
        Facts facts = new Facts();
        facts.values.put("%flag%", "yes");
        facts.values.put("%other%", "no");
        assertTrue(test("%flag%", facts));
        assertFalse(test("%other%", facts));
        assertFalse(test("%unknown%", facts), "an unanswered placeholder is not true");
        facts.values.put("%flag%", " TRUE ");
        assertTrue(test("%flag%", facts));
        facts.values.put("%flag%", "1");
        assertTrue(test("%flag%", facts));
    }

    @Test
    void viewerChecksReadThePlayerLooking() {
        Facts facts = new Facts();
        facts.permissions.get(Side.VIEWER).add("allium.staff");
        facts.values.put("VIEWER %level%", "30");
        facts.values.put("%level%", "3");

        Condition staff = Condition.parse("viewer:permission:allium.staff");
        assertTrue(staff.relational());
        assertTrue(staff.test(facts));
        assertFalse(Condition.parse("permission:allium.staff").test(facts));
        assertTrue(test("viewer:%level% > %level%", facts));
        assertTrue(Condition.parse("%rel_same_team%").relational());
        assertFalse(Condition.parse("%level% > 3 && afk").relational());
    }

    @Test
    void stopsReadingPlaceholdersOnceTheAnswerIsKnown() {
        Facts facts = new Facts();
        facts.values.put("%a%", "1");
        assertTrue(test("%a% == 1 || %b% == 2", facts));
        assertEquals(List.of("SUBJECT %a%"), facts.asked);
        facts.asked.clear();
        assertFalse(test("afk && %a% == 1", facts));
        assertTrue(facts.asked.isEmpty(), facts.asked.toString());
        facts.asked.clear();
        assertTrue(test("permission:x || world:world", facts));
        assertTrue(facts.asked.isEmpty(), "text without % is not sent for placeholders");
    }

    @Test
    void allAndAnyCombineConditions() {
        Facts facts = new Facts();
        facts.permissions.get(Side.SUBJECT).add("a");
        Condition a = Condition.parse("permission:a");
        Condition b = Condition.parse("permission:b");
        assertFalse(Condition.all(List.of(a, b)).test(facts));
        assertTrue(Condition.any(List.of(a, b)).test(facts));
        assertEquals("(permission:a) && (permission:b)", Condition.all(List.of(a, b)).source());
        assertSame(a, Condition.all(List.of(a)));
        assertSame(Condition.ALWAYS, Condition.any(List.of()));
        assertTrue(Condition.any(List.of(a, Condition.parse("viewer:afk"))).relational());
    }

    @Test
    void numbersAreReadStrictly() {
        assertEquals(0, new java.math.BigDecimal("1234.5").compareTo(Condition.number("1,234.5")));
        assertEquals(0, new java.math.BigDecimal("5").compareTo(Condition.number(" +5 ")));
        assertEquals(0, new java.math.BigDecimal("-0.5").compareTo(Condition.number("-.5")));
        assertEquals(null, Condition.number("NaN"));
        assertEquals(null, Condition.number("1e5"));
        assertEquals(null, Condition.number("12,34"));
        assertEquals(null, Condition.number(""));
        assertEquals(null, Condition.number("0x10"));
    }

    @Test
    void mistakesNameTheProblemAndColumn() {
        assertMistake("permission:a &&", "Expected a check after '&&'", 16);
        assertMistake("permission:a permission:b", "Expected && or || before 'permission:b'", 14);
        assertMistake("(permission:a", "Expected ')' to close the '(' at column 1", 14);
        assertMistake("permission:a)", "Unmatched ')'", 13);
        assertMistake("()", "Empty parentheses", 1);
        assertMistake("flying", "Unknown check 'flying'", 1);
        assertMistake("afk && region:", "region: needs a value", 15);
        assertMistake("world:a,,b", "world: needs a value between commas", 7);
        assertMistake("gamemode:hardcore", "Unknown game mode 'hardcore'", 10);
        assertMistake("%a% =~ \"[\"", "Invalid pattern '['", 8);
        assertMistake("%a% == \"x", "Unclosed \" quote", 8);
        assertMistake("== 5", "Expected a value before '=='", 1);
        assertMistake("%a% >= &&", "Expected a value after '>='", 8);
        assertMistake("stat:x", "Unknown check 'stat:x'", 1);
        assertMistake("viewer:gamemode:x", "Unknown game mode 'x'", 17);
    }

    @Test
    void aContextsOwnCheckCanRefuseItsArgumentWhenRead() {
        Condition.Checks data = new Condition.Checks() {
            @Override
            public boolean has(String name) {
                return name.equals("data");
            }

            @Override
            public void validate(String name, String argument) {
                if (!argument.split("=", 2)[0].matches("[a-z0-9_.-]{1,64}")) {
                    throw new IllegalArgumentException("invalid key in '" + argument + "'");
                }
            }
        };
        assertTrue(Condition.parse("DATA:tutorial=done", data).test(new Facts()), "check names ignore case");
        ConditionSyntaxException refused = assertThrows(ConditionSyntaxException.class,
                () -> Condition.parse("afk || data:Bad Key", data));
        assertEquals("data: invalid key in 'Bad' at column 13", refused.getMessage());
    }

    @Test
    void refusesConditionsTooLongOrTooDeep() {
        String deep = "(".repeat(Condition.MAX_DEPTH + 1) + "afk" + ")".repeat(Condition.MAX_DEPTH + 1);
        ConditionSyntaxException nested = assertThrows(ConditionSyntaxException.class, () -> Condition.parse(deep));
        assertTrue(nested.getMessage().contains("nests at most"), nested.getMessage());
        String nots = "!".repeat(Condition.MAX_DEPTH + 1) + "afk";
        assertThrows(ConditionSyntaxException.class, () -> Condition.parse(nots));
        assertTrue(Condition.parse("(".repeat(Condition.MAX_DEPTH) + "afk" + ")".repeat(Condition.MAX_DEPTH)).test(withAfk()));
        String longText = "afk || ".repeat(400) + "afk";
        assertThrows(ConditionSyntaxException.class, () -> Condition.parse(longText));
    }

    private static Facts withAfk() {
        Facts facts = new Facts();
        facts.afk.put(Side.SUBJECT, true);
        return facts;
    }

    private static void assertMistake(String condition, String problem, int column) {
        ConditionSyntaxException mistake = assertThrows(ConditionSyntaxException.class,
                () -> Condition.parse(condition, List.of("data")), condition);
        assertTrue(mistake.getMessage().startsWith(problem), condition + " -> " + mistake.getMessage());
        assertEquals(column, mistake.column(), condition + " -> " + mistake.getMessage());
    }
}
