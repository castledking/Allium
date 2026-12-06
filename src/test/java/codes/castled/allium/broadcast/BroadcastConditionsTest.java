package codes.castled.allium.broadcast;

import codes.castled.allium.condition.Condition;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BroadcastConditionsTest {

    @Test
    void eachBroadcastHasItsConditionAndAMistakeReachesNobody() {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("VipNews", "permission:group.vip");
        section.put("broken", "gamemode:hardcore");
        section.put("list", List.of("afk"));
        List<String> warnings = new ArrayList<>();
        BroadcastConditions conditions = BroadcastConditions.read(section, warnings::add);

        assertEquals("permission:group.vip", conditions.condition("vipnews").source(), "names ignore case");
        assertSame(Condition.ALWAYS, conditions.condition("other"));
        assertSame(Condition.ALWAYS, conditions.condition(null));
        assertEquals("false", conditions.condition("broken").source());
        assertEquals("false", conditions.condition("list").source());
        assertEquals(2, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).startsWith("broadcasts.conditions.broken: Unknown game mode 'hardcore'"), warnings.get(0));
        assertTrue(warnings.get(0).endsWith("; nobody receives that broadcast until it is fixed"), warnings.get(0));
        assertTrue(warnings.get(1).startsWith("broadcasts.conditions.list: Expected the condition as text"), warnings.get(1));
    }

    @Test
    void noSectionIsNone() {
        assertSame(BroadcastConditions.NONE, BroadcastConditions.read(null, line -> { }));
        assertSame(BroadcastConditions.NONE, BroadcastConditions.read(Map.of(), line -> { }));
        assertSame(Condition.ALWAYS, BroadcastConditions.NONE.condition("anything"));
    }
}
