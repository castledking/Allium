package codes.castled.allium.economy;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandCostRulesTest {

    private static CommandActionPolicy.Rule costs(long minor) {
        return new CommandActionPolicy.Rule(new Money(minor), 0L);
    }

    @Test
    void theEntryWithTheMostWordsWinsAndAnyNameOfTheCommandMatches() {
        Map<String, CommandActionPolicy.Rule> config = new LinkedHashMap<>();
        config.put("kit", costs(100));
        config.put("/Essentials:Kit  Starter", costs(500));
        config.put("warp spawn now", costs(900));
        CommandCostRules rules = CommandCostRules.of(config);
        List<String> kit = List.of("kits", "kit");

        assertEquals("kit starter", rules.match(kit, new String[]{"STARTER", "extra"}).orElseThrow().key());
        assertEquals(500, rules.match(kit, new String[]{"starter"}).orElseThrow().rule().cost().minor());
        assertEquals("kit", rules.match(kit, new String[]{"tools"}).orElseThrow().key());
        assertEquals("kit", rules.match(kit, new String[0]).orElseThrow().key());
        assertTrue(rules.match(List.of("warp"), new String[]{"spawn"}).isEmpty(), "too few words");
        assertTrue(rules.match(List.of("home"), new String[0]).isEmpty());
        assertTrue(rules.names(List.of("other", "warp")));
        assertEquals(3, rules.size());
    }

    @Test
    void keysAreNormalisedAndCheckedOnRead() {
        assertEquals("kit starter", CommandCostRules.normalize("  //Essentials:KIT   starter "));
        assertEquals("", CommandCostRules.normalize("/"));

        Map<String, CommandActionPolicy.Rule> twice = new LinkedHashMap<>();
        twice.put("kit", costs(1));
        twice.put("/KIT", costs(2));
        IllegalArgumentException duplicate = assertThrows(IllegalArgumentException.class, () -> CommandCostRules.of(twice));
        assertTrue(duplicate.getMessage().contains("name the same command"), duplicate.getMessage());
        assertThrows(IllegalArgumentException.class, () -> CommandCostRules.of(Map.of(" / ", costs(1))));
        assertThrows(IllegalArgumentException.class, () -> CommandCostRules.of(Map.of("x".repeat(101), costs(1))));
        assertSame(CommandCostRules.EMPTY, CommandCostRules.of(Map.of("kit", CommandActionPolicy.Rule.FREE)));
    }

    @Test
    void cooldownKeysFitTheTableAndNeverMeetAnAction() {
        Map<String, CommandActionPolicy.Rule> config = new LinkedHashMap<>();
        config.put("kit starter", costs(1));
        config.put("someplugin command with many arguments one", costs(1));
        config.put("someplugin command with many arguments two", costs(1));
        CommandCostRules rules = CommandCostRules.of(config);

        CommandCostRules.Match shortOne = rules.match(List.of("kit"), new String[]{"starter"}).orElseThrow();
        assertEquals("/kit starter", shortOne.cooldownKey());
        assertEquals("/kit starter", shortOne.display());
        assertEquals("kit.starter", shortOne.permissionSuffix());

        String one = rules.match(List.of("someplugin"), "command with many arguments one".split(" ")).orElseThrow().cooldownKey();
        String two = rules.match(List.of("someplugin"), "command with many arguments two".split(" ")).orElseThrow().cooldownKey();
        assertEquals(CommandCostRules.MAX_STORAGE_KEY_LENGTH, one.length());
        assertTrue(one.startsWith("/someplugin command"), one);
        assertNotEquals(one, two);
        assertEquals(one, CommandCostRules.storageKey("someplugin command with many arguments one"), "stable across reads");
    }
}
