package codes.castled.ServerManager.plugins.world

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.bukkit.event.player.PlayerEvent
import org.mockito.Mockito.*

class WorldRulesTest {
    private val fixture = """
        debug: true
        worlds:
          enabled: true
          blacklist: false
          async-policy: deny
          no-world-policy: allow
          groups:
            lobby: [world, "g:other"]
            other: ["spawn*", "*_end", world]
          plugins:
            Ex.Ample: ["g:lobby"]
            skipped: [":ignore", "g:missing"]
            empty: []
    """.trimIndent()

    @Test fun nestedGroupsAndPolicies() {
        val rules = WorldRules.read(fixture).snapshot()
        assertTrue(rules.enabled && rules.async)
        assertFalse(rules.blacklist || rules.unknown)
        assertEquals(mapOf("ex.ample" to listOf("world", "spawn*", "*_end")), rules.table)
    }

    @Test fun caseInsensitiveUpdateRoundTripsWithoutTouchingOtherSettings() {
        val rules = WorldRules.read(fixture)
        rules.set("ex.ample", "   two   THREE  ")
        rules.set("New", "w*")
        val saved = rules.text()
        assertTrue(saved.contains("debug: true"))
        assertEquals(mapOf("ex.ample" to listOf("two", "THREE"), "new" to listOf("w*")),
            WorldRules.read(saved).snapshot().table)
        rules.set("Ex.Ample", ":ignore")
        rules.set("New", "")
        assertEquals(emptyMap<String, List<String>>(), WorldRules.read(rules.text()).snapshot().table)
    }

    @Test fun stoppedEmptyListAcceptsTheFirstEdit() {
        val rules = WorldRules.read("worlds:\n  enabled: true\n  groups: []\n  plugins: []\n")
        assertTrue(rules.snapshot().table.isEmpty())
        rules.set("target", "example")
        assertEquals(mapOf("target" to listOf("example")), WorldRules.read(rules.text()).snapshot().table)
        assertThrows(IllegalArgumentException::class.java) {
            WorldRules.read("worlds:\n  plugins: [unexpected]\n").snapshot()
        }
    }

    @Test fun disabledKeepsRulesOnDisk() {
        val rules = WorldRules.read(fixture.replace("enabled: true", "enabled: false"))
        assertFalse(rules.snapshot().enabled)
        assertTrue(rules.snapshot().table.isEmpty())
        assertTrue(rules.text().contains("Ex.Ample"))
    }

    @Test fun rejectsMissingGroupsCyclesBadModesAndMalformedEntries() {
        for (value in listOf("g:lobby", "g:absent", "wo*rld", "*bad*", "**")) {
            assertThrows(IllegalArgumentException::class.java) {
                WorldRules.read(fixture.replace("g:other", value)).snapshot()
            }
        }
        for (input in listOf(fixture.replace("allow", "maybe"), fixture.replace("empty: []", "empty: bad"),
                fixture.replace("empty: []", "EX.AMPLE: []"), fixture.replace("blacklist: false", "blacklist: bad"))) {
            assertThrows(IllegalArgumentException::class.java) { WorldRules.read(input).snapshot() }
        }
    }

    @Test fun rejectsPathSeparators() {
        assertThrows(IllegalArgumentException::class.java) { WorldRules.read(fixture).set("a/b", "*") }
    }

    @Test fun classicAndNativeRulesShareWildcardAndCaseSemantics() {
        val allow = WorldRules.read(fixture).snapshot()
        val deny = WorldRules.read(fixture.replace("blacklist: false", "blacklist: true")).snapshot()
        for (name in listOf("WORLD", "SPAWN-2", "world_the_END")) {
            assertFalse(allow.blocks("ex.ample", name))
            assertTrue(deny.blocks("ex.ample", name))
        }
        assertTrue(allow.blocks("ex.ample", "other"))
        assertFalse(deny.blocks("ex.ample", "other"))
        assertFalse(allow.blocks("unlisted", "other"))
    }

    @Test fun asyncPolicyNeverReadsPlayerOrWorld() {
        val event = mock(PlayerEvent::class.java)
        `when`(event.isAsynchronous).thenReturn(true)
        assertTrue(WorldRules.read(fixture).snapshot().blocks("ex.ample", event))
        assertFalse(WorldRules.read(fixture.replace("policy: deny", "policy: allow"))
            .snapshot().blocks("ex.ample", event))
        verify(event, never()).player
    }

    @Test fun protectedPluginsCannotBeGated() {
        for (name in listOf("Allium", "SERVERMANAGER")) {
            assertThrows(IllegalArgumentException::class.java) {
                WorldRules.read(fixture.replace("Ex.Ample", name)).snapshot()
            }
        }
    }
}
