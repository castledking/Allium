package codes.castled.ServerManager.commands

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.FileManager
import codes.castled.ServerManager.managers.GuiManager
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.InventoryView
import org.bukkit.inventory.ItemStack
import codes.castled.ServerManager.ManagerTasks
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.util.UUID
import java.nio.file.Path

class FileSeekerGuiTest {
    @TempDir lateinit var root: File
    @Test fun `a relative server instance folder renders real files instead of a path error`() {
        File(root, "plugins/Allium/config.yml").apply { parentFile.mkdirs(); writeText("enabled: true\n") }
        val plugin = mock(ServerManager::class.java)
        val dataFolder = Path.of("").toAbsolutePath().relativize(File(root, "plugins/ServerManager").toPath()).toFile()
        `when`(plugin.dataFolder).thenReturn(dataFolder)
        `when`(plugin.config).thenReturn(YamlConfiguration())
        val files = FileManager(plugin).apply { load() }
        `when`(plugin.fileManager).thenReturn(files)
        `when`(plugin.isEnabled).thenReturn(true)
        val gui = GuiManager(plugin)
        `when`(plugin.guiManager).thenReturn(gui)
        val player = mock(Player::class.java)
        `when`(player.uniqueId).thenReturn(UUID.randomUUID())
        `when`(player.isOnline).thenReturn(true)
        `when`(player.hasPermission("servermanager.admin")).thenReturn(true)
        val inventory = mock(Inventory::class.java)
        val queued = mutableListOf<Runnable>()
        val tasks = mock(ManagerTasks::class.java) { call ->
            when (call.method.name) {
                "file" -> queued.add(call.getArgument<Runnable>(0))
                "owner" -> {
                    org.junit.jupiter.api.Assertions.assertSame(player, call.getArgument<Player>(0))
                    call.getArgument<Runnable>(1).run()
                }
                else -> error("Unexpected scheduler call: ${call.method.name}")
            }
            null
        }
        `when`(plugin.tasks).thenReturn(tasks)
        mockStatic(Bukkit::class.java).use { bukkit ->
            bukkit.`when`<Inventory> { Bukkit.createInventory(any(InventoryHolder::class.java), eq(54), anyString()) }.thenReturn(inventory)
            mockConstruction(ItemStack::class.java) { stack, context ->
                `when`(stack.type).thenReturn(context.arguments()[0] as Material)
            }.use {
                gui.openFileSeeker(player)
                queued.removeFirst().run()
                verify(inventory).setItem(eq(0), argThat { it?.type == Material.CHEST })
                gui.openFileSeeker(player, "Allium")
                queued.removeFirst().run()
                verify(inventory).setItem(eq(0), argThat { it?.type == Material.PAPER })
            }
        }
    }

    @Test fun `the inventory opens before directory IO and a closed inventory is not reopened by a late result`() {
        val plugin = mock(ServerManager::class.java)
        val files = mock(FileManager::class.java)
        `when`(plugin.fileManager).thenReturn(files)
        `when`(files.baseDirectory).thenReturn(root)
        `when`(plugin.isEnabled).thenReturn(true)
        val gui = GuiManager(plugin)
        `when`(plugin.guiManager).thenReturn(gui)
        val player = mock(Player::class.java)
        `when`(player.uniqueId).thenReturn(UUID.randomUUID())
        `when`(player.isOnline).thenReturn(true)
        val inventory = mock(Inventory::class.java)
        val queued = mutableListOf<Runnable>()
        val tasks = mock(ManagerTasks::class.java) { call ->
            when (call.method.name) {
                "file" -> queued.add(call.getArgument<Runnable>(0))
                "owner" -> {
                    org.junit.jupiter.api.Assertions.assertSame(player, call.getArgument<Player>(0))
                    call.getArgument<Runnable>(1).run()
                }
                else -> error("Unexpected scheduler call: ${call.method.name}")
            }
            null
        }
        `when`(plugin.tasks).thenReturn(tasks)
        mockStatic(Bukkit::class.java).use { bukkit ->
            bukkit.`when`<Inventory> { Bukkit.createInventory(any(InventoryHolder::class.java), eq(54), anyString()) }.thenReturn(inventory)
            mockConstruction(ItemStack::class.java).use {
                gui.openFileSeeker(player)
                verify(player).openInventory(inventory)
                verify(files, never()).listFiles(root.canonicalFile)
                assertEquals(1, queued.size)
                val view = mock(InventoryView::class.java)
                `when`(view.player).thenReturn(player)
                `when`(view.topInventory).thenReturn(inventory)
                gui.onInventoryClose(InventoryCloseEvent(view))
                assertNull(gui.getOpenGui(player))
                `when`(files.listFiles(root.canonicalFile)).thenReturn(emptyList())
                queued.single().run()
                verify(player, times(1)).openInventory(inventory)
                assertNull(gui.getOpenGui(player))
            }
        }
    }
}
