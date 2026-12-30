package codes.castled.ServerManager.commands

import codes.castled.ServerManager.ManagerTasks
import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.EditorSessionManager
import codes.castled.ServerManager.managers.FileManager
import codes.castled.ServerManager.managers.GuiManager
import codes.castled.ServerManager.managers.LocationManager
import codes.castled.ServerManager.managers.PermissionManager
import codes.castled.ServerManager.web.PanelServer
import codes.castled.ServerManager.web.PanelSettings
import codes.castled.allium.api.AddonConnection
import org.bukkit.command.Command
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.util.UUID

class FileSeekerCommandTest {
    @Test fun `edit dispatches the file seeker instead of only printing a message`() {
        val plugin = mock(ServerManager::class.java)
        val gui = mock(GuiManager::class.java)
        `when`(plugin.guiManager).thenReturn(gui)
        val player = mock(Player::class.java)

        val connection = mock(AddonConnection::class.java)
        `when`(plugin.connection).thenReturn(connection)
        `when`(connection.ownsEntity(player)).thenReturn(true)
        ServerManagerCommand(plugin).onCommand(player, mock(Command::class.java), "sm", arrayOf("edit"))

        // A working command must actually reach the GUI manager. The old command
        // returned after sending "Opening file seeker...", so waiting never helped.
        verify(gui).openFileSeeker(player, "")
    }

    @Test fun `a foreign player command cannot open an inventory`() {
        val plugin = mock(ServerManager::class.java)
        val gui = mock(GuiManager::class.java)
        `when`(plugin.guiManager).thenReturn(gui)
        `when`(plugin.logger).thenReturn(java.util.logging.Logger.getLogger("test"))
        val player = mock(Player::class.java)
        val connection = mock(AddonConnection::class.java)
        `when`(plugin.connection).thenReturn(connection)
        `when`(connection.ownsEntity(player)).thenReturn(false)
        ServerManagerCommand(plugin).onCommand(player, mock(Command::class.java), "sm", arrayOf("edit"))
        verifyNoInteractions(gui)
    }

    @Test fun `edit resolves supported files and checks access again on the player region`(@TempDir root: File) {
        val plugin = mock(ServerManager::class.java)
        val files = mock(FileManager::class.java)
        val gui = mock(GuiManager::class.java)
        val locations = mock(LocationManager::class.java)
        val grants = mock(PermissionManager::class.java)
        val player = mock(Player::class.java)
        val id = UUID.randomUUID()
        val command = mock(Command::class.java)
        val connection = mock(AddonConnection::class.java)
        val callbacks = ArrayDeque<Runnable>()
        val tasks = mock(ManagerTasks::class.java) {
            when (it.method.name) {
                "file" -> it.getArgument<Runnable>(0).run()
                "owner" -> callbacks.addLast(it.getArgument(1))
            }
            null
        }
        `when`(player.uniqueId).thenReturn(id)
        `when`(plugin.connection).thenReturn(connection)
        `when`(connection.ownsEntity(player)).thenReturn(true)
        `when`(plugin.guiManager).thenReturn(gui)
        `when`(plugin.tasks).thenReturn(tasks)
        `when`(plugin.fileManager).thenReturn(files)
        `when`(plugin.locationManager).thenReturn(locations)
        `when`(plugin.permissionManager).thenReturn(grants)
        `when`(files.baseDirectory).thenReturn(root)
        val file = "Example/config file.yml"
        `when`(files.isSupportedExtension(file)).thenReturn(true)
        `when`(grants.hasAccess(id, file)).thenReturn(true)
        root.resolve("Example").mkdir()
        root.resolve(file).writeText("value: 1")
        root.resolve("Example/binary.dat").writeText("data")
        val handler = ServerManagerCommand(plugin)
        fun edit(path: String) = handler.onCommand(player, command, "sm", ("edit " + path).split(' ').toTypedArray())
        edit(file)
        verifyNoInteractions(gui)
        `when`(grants.hasAccess(id, file)).thenReturn(false)
        callbacks.removeFirst().run()
        verifyNoInteractions(gui)
        `when`(player.hasPermission("servermanager.admin")).thenReturn(true)
        edit("../other.yml")
        assertTrue(callbacks.isEmpty())
        edit("Example/binary.dat")
        callbacks.removeFirst().run()
        verifyNoInteractions(gui)
        edit(file)
        callbacks.removeFirst().run()
        verify(gui).openFileEditor(player, file)
        edit("Example")
        callbacks.removeFirst().run()
        verify(gui).openFileSeeker(player, "Example")
    }

    @Test fun `location editor opens the saved folder only after checking both permissions`(@TempDir root: File) {
        val plugin = mock(ServerManager::class.java)
        val files = mock(FileManager::class.java)
        val panel = mock(PanelServer::class.java)
        val locations = mock(LocationManager::class.java)
        val sender = mock(ConsoleCommandSender::class.java)
        val command = mock(Command::class.java)
        val manager = EditorSessionManager(plugin)
        val tasks = mock(ManagerTasks::class.java) {
            if (it.method.name == "file") it.getArgument<Runnable>(0).run()
            null
        }
        val connection = mock(AddonConnection::class.java) {
            if (it.method.name == "onOwner") it.getArgument<Runnable>(1).run()
            null
        }
        `when`(plugin.tasks).thenReturn(tasks)
        `when`(plugin.connection).thenReturn(connection)
        `when`(plugin.isEnabled).thenReturn(true)
        `when`(plugin.editorSessionManager).thenReturn(manager)
        `when`(plugin.fileManager).thenReturn(files)
        `when`(plugin.panel).thenReturn(panel)
        `when`(plugin.locationManager).thenReturn(locations)
        `when`(locations.getLocation("myproject")).thenReturn("Example/inner folder")
        `when`(panel.settings).thenReturn(PanelSettings(true, 8787, "http://127.0.0.1:8787", "plugins", 60, true))
        `when`(files.baseDirectory).thenReturn(root)
        `when`(sender.name).thenReturn("Console")
        root.resolve("Example/inner folder").mkdirs()
        val handler = ServerManagerCommand(plugin)
        fun open(alias: String) = handler.onCommand(sender, command, "sm", arrayOf("loc", "editor", alias))
        open("myproject")
        `when`(sender.hasPermission("servermanager.admin")).thenReturn(true)
        open("myproject")
        `when`(sender.hasPermission("servermanager.editor")).thenReturn(true)
        open("Example")
        assertTrue(manager.activeSessions().isEmpty())
        open("myproject")
        assertEquals("Example/inner folder", manager.activeSessions().single().basePath)
    }
}
