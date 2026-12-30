package codes.castled.ServerManager.commands

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.plugins.PluginLifecycle
import codes.castled.ServerManager.plugins.world.WorldGate
import codes.castled.allium.api.AddonConnection
import org.bukkit.Bukkit
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*

class PluginManagerCommandTest {
    private val owner = mock(ServerManager::class.java)
    private val sender = mock(ConsoleCommandSender::class.java)
    private val lifecycle = mock(PluginLifecycle::class.java)
    private val connection = mock(AddonConnection::class.java)
    private val config = YamlConfiguration()
    private val manager = PluginManagerCommand(owner)

    init {
        `when`(owner.config).thenReturn(config)
        `when`(owner.pluginLifecycle).thenReturn(lifecycle)
        `when`(owner.connection).thenReturn(connection)
        `when`(sender.name).thenReturn("Console")
    }

    @Test fun `lifecycle and jar replay require separate grants and explicit opt in`() {
        mockStatic(Bukkit::class.java).use { server ->
            server.`when`<Boolean> { Bukkit.isPrimaryThread() }.thenReturn(true)
            val args = arrayOf("reloadjar", "Sample")
            assertTrue(manager.complete(sender, arrayOf("")).isEmpty())
            `when`(sender.hasPermission("allium.servermanager.lifecycle")).thenReturn(true)
            manager.execute(sender, arrayOf("unload", "Sample"))
            config.set("plugin-manager.lifecycle-enabled", true)
            manager.execute(sender, args)
            `when`(sender.hasPermission("allium.servermanager.reloadjar")).thenReturn(true)
            manager.execute(sender, args)
            assertFalse("reloadjar" in manager.complete(sender, arrayOf("")))
            config.set("plugin-manager.reloadjar-enabled", true)
            assertTrue("reloadjar" in manager.complete(sender, arrayOf("")))
            manager.execute(sender, arrayOf("reload", "Sample"))
            manager.execute(sender, arrayOf("re", "Sample"))
            manager.execute(sender, arrayOf("reloadjar", "Sample", "--jar"))
            manager.execute(sender, arrayOf("unload", "Sample", "--typo"))
            verifyNoInteractions(lifecycle)
            val outcome = PluginLifecycle.Outcome("Sample", true, "reloaded")
            `when`(lifecycle.reload("Sample", false, "Upgrade.jar")).thenReturn(outcome)
            manager.execute(sender, arrayOf("reloadjar", "Sample", "--jar", "Upgrade.jar", "--keep-dependents"))
            verify(lifecycle).reload("Sample", false, "Upgrade.jar")
            verify(connection).alert("Console requested reloadjar for Sample (completed).")
        }
    }

    @Test fun `regionized servers deny runtime changes and avoid registry access even for completions`() {
        `when`(sender.hasPermission(anyString())).thenReturn(true)
        `when`(owner.regionMode).thenReturn(true)
        config.set("plugin-manager.lifecycle-enabled", true)
        config.set("plugin-manager.reloadjar-enabled", true)
        mockStatic(Bukkit::class.java).use { server ->
            for (action in listOf("load", "enable", "disable", "unload", "remove", "reloadjar")) {
                manager.execute(sender, arrayOf(action, "Sample"))
                assertTrue(manager.complete(sender, arrayOf(action, "")).isEmpty())
            }
            assertEquals(listOf("status", "reload"), manager.complete(sender, arrayOf("world", "")))
            assertEquals(listOf("status", "Sample"), manager.complete(sender, arrayOf("world", "S"),
                listOf("ServerManager", "Sample", "Allium")))
            server.verifyNoInteractions()
            verifyNoInteractions(lifecycle)
        }
    }

    @Test fun `world administration is independent of risky plugin operations`() {
        val gate = mock(WorldGate::class.java)
        `when`(owner.worldGate).thenReturn(gate)
        val args = arrayOf("world", "A.Plugin", "g:lobby", "event_*")
        manager.execute(sender, args)
        verifyNoInteractions(gate)
        `when`(sender.hasPermission("allium.servermanager.worlds")).thenReturn(true)
        manager.execute(sender, args)
        verify(gate).update(sender, "A.Plugin", "g:lobby event_*")
        verifyNoInteractions(lifecycle)
    }
}
