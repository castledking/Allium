package codes.castled.ServerManager.plugins.world

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.EditorAuditManager
import codes.castled.ServerManager.editor.EditorFileOps
import org.bukkit.Bukkit
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.RegisteredListener
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.util.logging.Logger

class WorldGateTest {
    @TempDir lateinit var directory: File
    private val rules = """
        worlds:
          enabled: true
          async-policy: deny
          plugins:
            Managed: [world]
    """.trimIndent()

    private fun gate(region: Boolean): WorldGate {
        val owner = mock(ServerManager::class.java)
        val audit = mock(EditorAuditManager::class.java)
        val ops = mock(EditorFileOps::class.java)
        `when`(owner.editorAuditManager).thenReturn(audit)
        `when`(audit.fileOps()).thenReturn(ops)
        `when`(owner.name).thenReturn("ServerManager")
        `when`(owner.logger).thenReturn(Logger.getLogger("WorldGateTest"))
        `when`(owner.dataFolder).thenReturn(directory)
        `when`(owner.regionMode).thenReturn(region)
        directory.resolve("plugins.yml").writeText(rules)
        return WorldGate(owner)
    }

    @Test fun classicRoutingPreservesPriorityOrderAndRestoresOriginalRegistrations() {
        val gate = gate(false)
        val list = HandlerList()
        val seen = mutableListOf<String>()
        fun register(name: String): RegisteredListener {
            val plugin = mock(Plugin::class.java)
            `when`(plugin.name).thenReturn(name)
            return RegisteredListener(object : Listener {}, { _, _ -> seen.add(name) },
                EventPriority.HIGH, plugin, false).also(list::register)
        }
        val original = register("Managed")
        val peer = register("Peer")
        val event = mock(Event::class.java)
        `when`(event.isAsynchronous).thenReturn(true)
        mockStatic(Bukkit::class.java).use { server ->
            server.`when`<Boolean> { Bukkit.isPrimaryThread() }.thenReturn(true)
            try {
                gate.load()
                val first = list.registeredListeners.first()
                assertInstanceOf(GatedListener::class.java, first)
                assertSame(peer, list.registeredListeners.last())
                gate.reload()
                assertSame(first, list.registeredListeners.first())
                list.registeredListeners.forEach { it.callEvent(event) }
                assertEquals(listOf("Peer"), seen)
                directory.resolve("plugins.yml").writeText("worlds: invalid")
                gate.reload()
                assertSame(first, list.registeredListeners.first())
                directory.resolve("plugins.yml").writeText(rules.replace("deny", "allow"))
                gate.reload()
                seen.clear()
                list.registeredListeners.forEach { it.callEvent(event) }
                assertEquals(listOf("Managed", "Peer"), seen)
                gate.shutdown()
                assertArrayEquals(arrayOf(original, peer), list.registeredListeners)
            } finally {
                list.registeredListeners.forEach(list::unregister)
            }
        }
    }

    @Test fun regionServersWithoutRouterNeverInstallClassicWrappers() {
        val gate = gate(true)
        mockStatic(Bukkit::class.java).use { server ->
            gate.load()
            assertNull(gate.current)
            assertTrue(gate.gateStatus().any { "bridge.world-router=ServerManager" in it })
            gate.shutdown()
            server.verifyNoInteractions()
        }
    }
}
