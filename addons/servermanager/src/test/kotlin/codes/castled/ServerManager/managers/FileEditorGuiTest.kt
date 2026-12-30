package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ManagerTasks
import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.EditorAuditManager
import codes.castled.ServerManager.editor.EditorFileOps
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.util.UUID

class FileEditorGuiTest {
    @TempDir lateinit var root: File

    @Test fun `list confirmation returns to the right draft and shift backup copies the saved revision`() {
        val file = File(root, "example.yml")
        val original = "items: [first, second]\n"
        file.writeText(original)
        val plugin = mock(ServerManager::class.java)
        val player = mock(Player::class.java)
        val gui = GuiManager(plugin)
        val files = mock(FileManager::class.java)
        val permissions = mock(PermissionManager::class.java)
        val audit = mock(EditorAuditManager::class.java)
        val id = UUID.randomUUID()
        `when`(player.uniqueId).thenReturn(id)
        `when`(player.isOnline).thenReturn(true)
        `when`(plugin.guiManager).thenReturn(gui)
        `when`(plugin.isEnabled).thenReturn(true)
        `when`(plugin.fileManager).thenReturn(files)
        `when`(files.baseDirectory).thenReturn(root)
        `when`(plugin.permissionManager).thenReturn(permissions)
        `when`(permissions.hasAccess(id, file.name)).thenReturn(true)
        `when`(permissions.canEdit(id, file.name)).thenReturn(true)
        `when`(plugin.editorAuditManager).thenReturn(audit)
        `when`(audit.fileOps()).thenReturn(EditorFileOps(plugin))
        val io = ArrayDeque<Runnable>()
        val owner = ArrayDeque<Runnable>()
        val tasks = mock(ManagerTasks::class.java) { call ->
            when (call.method.name) {
                "file" -> io.add(call.getArgument(0))
                "owner" -> {
                    assertSame(player, call.getArgument<Player>(0))
                    owner.add(call.getArgument(1))
                }
                else -> error("Unexpected scheduler call: ${call.method.name}")
            }
            null
        }
        `when`(plugin.tasks).thenReturn(tasks)
        fun drainOwner() { while (owner.isNotEmpty()) owner.removeFirst().run() }
        fun finishFileTask() { io.removeFirst().run(); drainOwner() }
        fun click(slot: Int, type: ClickType = ClickType.LEFT) {
            gui.getOpenGui(player)!!.click(player, slot, type)
            drainOwner()
        }
        mockStatic(Bukkit::class.java).use { bukkit ->
            bukkit.`when`<Inventory> { Bukkit.createInventory(any(InventoryHolder::class.java), anyInt(), anyString()) }
                .thenAnswer { mock(Inventory::class.java) }
            mockConstruction(ItemStack::class.java).use {
                gui.openFileEditor(player, file.name)
                finishFileTask()
                click(0)
                click(47) // Clear list
                assertEquals("confirmation", gui.getOpenGui(player)?.guiId)
                click(11)
                click(45, ClickType.SHIFT_LEFT)
                assertEquals("confirmation", gui.getOpenGui(player)?.guiId)
                click(11) // Discard list edits
                click(53, ClickType.SHIFT_LEFT)
                assertTrue(io.isEmpty(), "Discard restored the clean draft")
                click(0)
                click(47)
                click(11)
                click(52, ClickType.SHIFT_LEFT)
                assertEquals(original, file.readText(), "Writes must wait for the file executor")
                finishFileTask()
                assertEquals("items: []\n", file.readText())
                assertEquals(file.readText(), root.listFiles()!!.single { it.extension == "bak" }.readText())
                click(53)
                assertEquals("file-editor", gui.getOpenGui(player)?.guiId)
                gui.getOpenGui(player)!!.click(player, 52, ClickType.LEFT)
                `when`(permissions.canEdit(id, file.name)).thenReturn(false)
                drainOwner()
                assertTrue(io.isEmpty(), "Revoked edit access must prevent a queued backup")
            }
        }
    }
}
