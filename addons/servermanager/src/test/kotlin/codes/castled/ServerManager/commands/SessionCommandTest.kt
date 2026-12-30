package codes.castled.ServerManager.commands

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.EditorAuditManager
import codes.castled.ServerManager.managers.EditorSessionManager
import codes.castled.allium.api.AddonConnection
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class SessionCommandTest {
    private val plugin = mock(ServerManager::class.java)
    private val manager = mock(EditorSessionManager::class.java)
    private val uuid = UUID.randomUUID()
    init {
        `when`(plugin.editorSessionManager).thenReturn(manager)
        `when`(plugin.editorAuditManager).thenReturn(mock(EditorAuditManager::class.java))
        `when`(plugin.config).thenReturn(YamlConfiguration())
    }
    private fun session(index: Int, owner: UUID = uuid) = EditorSessionManager.EditorSession(
        "token$index", owner, "Plugin$index", playerName = "Alice", createdAt = 1_730_000_000_000L)
    private fun all(component: Component): List<Component> = listOf(component) + component.children().flatMap(::all)

    @Test fun `list matches claim-list paging and includes hover metadata and close actions`() {
        `when`(manager.activeSessions()).thenReturn((1..8).map(::session))
        val console = mock(CommandSender::class.java)
        val command = SessionCommand(plugin)
        command.list(console, 2)
        verify(console, times(6)).sendMessage(anyString())
        val flat = listOf(command.row(console, session(7), 2), command.row(console, session(8), 2), command.pagination(2, 2)).flatMap(::all)
        val clicks = flat.mapNotNull { it.clickEvent()?.value() }
        assertTrue(clicks.contains("/sm session close token7 2"))
        assertTrue(clicks.contains("/sm session close token8 2"))
        assertFalse(clicks.any { it.startsWith("/sm session close token1 ") })
        assertTrue(clicks.contains("/sm session list 1"))
        assertFalse(clicks.contains("/sm session list 3"))
        val hover = flat.mapNotNull { it.hoverEvent()?.value() as? Component }
            .joinToString { PlainTextComponentSerializer.plainText().serialize(it) }
        assertTrue(hover.contains("Created:"))
        assertTrue(hover.contains("Last used:"))
        assertTrue(hover.contains(uuid.toString()))
    }

    @Test fun `players see only their sessions unless they are admins and cannot close another owner's session`() {
        val other = UUID.randomUUID()
        `when`(manager.activeSessions()).thenReturn(listOf(session(1), session(2, other)))
        val player = mock(Player::class.java)
        `when`(player.uniqueId).thenReturn(uuid)
        val command = SessionCommand(plugin)
        assertEquals(listOf("token1"), command.visibleSessions(player).map { it.token })
        command.execute(player, listOf("close", "token2"))
        verify(manager, never()).closeSession("token2")
        `when`(player.hasPermission("servermanager.admin")).thenReturn(true)
        assertEquals(2, command.visibleSessions(player).size)
        command.execute(player, listOf("close", "token2"))
        verify(manager).closeSession("token2")
    }

    @Test fun `owners have trust or review buttons while admins can only revoke a different session`() {
        val command = SessionCommand(plugin)
        val player = mock(Player::class.java)
        `when`(player.uniqueId).thenReturn(uuid)
        `when`(player.hasPermission("servermanager.admin")).thenReturn(true)
        `when`(player.hasPermission("servermanager.editor")).thenReturn(true)
        val own = session(1)
        val other = session(2, UUID.randomUUID())
        fun clicks(c: Component) = all(c).mapNotNull { it.clickEvent()?.value() }
        assertEquals(listOf("/sm trusteditor token1"), clicks(command.reviewActions(own.token)))
        `when`(manager.isTrusted(own.token)).thenReturn(true)
        assertEquals(listOf("/sm untrusteditor token1"), clicks(command.reviewActions(own.token)))
        `when`(manager.isTrusted(own.token)).thenReturn(false)
        `when`(plugin.editorAuditManager.stagedCount(anyString())).thenReturn(2)
        assertEquals(listOf("/sm session open token1", "/sm applyedits token1", "/sm discardedits token1",
            "/sm session close token1 1"), clicks(command.row(player, own, 1)))
        assertEquals(listOf("/sm session close token2 1"), clicks(command.row(player, other, 1)))
        verify(manager, never()).getEditorPublicUrl(anyString())
    }

    @Test fun `reopen and approvals enforce ownership and current permission even for admins`() {
        val command = ServerManagerCommand(plugin)
        val player = mock(Player::class.java)
        val connection = mock(AddonConnection::class.java)
        val bukkit = mock(Command::class.java)
        `when`(plugin.connection).thenReturn(connection)
        `when`(connection.ownsEntity(player)).thenReturn(true)
        `when`(player.uniqueId).thenReturn(uuid)
        `when`(player.hasPermission("servermanager.admin")).thenReturn(true)
        val own = session(1)
        val other = session(2, UUID.randomUUID())
        `when`(manager.activeSessions()).thenReturn(listOf(own, other))
        `when`(manager.getSession(own.token)).thenReturn(own)
        `when`(manager.getSession(other.token)).thenReturn(other)
        fun complete(verb: String) = command.onTabComplete(player, bukkit, "sm", arrayOf("session", verb, ""))
        assertTrue(complete("open").isEmpty())
        command.onCommand(player, bukkit, "sm", arrayOf("applyedits", own.token))
        `when`(player.hasPermission("servermanager.editor")).thenReturn(true)
        assertEquals(listOf(own.token), complete("open"))
        assertEquals(listOf(own.token, other.token), complete("close"))
        command.onCommand(player, bukkit, "sm", arrayOf("session", "open", other.token))
        command.onCommand(player, bukkit, "sm", arrayOf("trusteditor", other.token))
        command.onCommand(player, bukkit, "sm", arrayOf("applyedits", other.token))
        command.onCommand(player, bukkit, "sm", arrayOf("discardedits", other.token))
        verifyNoInteractions(plugin.editorAuditManager)
        verify(manager, never()).getEditorPublicUrl(anyString())
        verify(manager, never()).trustSession(other.token, uuid)
        command.onCommand(player, bukkit, "sm", arrayOf("trusteditor", own.token))
        verify(manager).trustSession(own.token, uuid)
        verify(manager, never()).trustSessionAsConsole(anyString())
        val console = mock(ConsoleCommandSender::class.java)
        command.onCommand(console, bukkit, "sm", arrayOf("trusteditor", other.token))
        verify(manager).trustSessionAsConsole(other.token)
    }

    @Test fun `Skript creates a missing scripts directory and refuses files and links`(@TempDir root: Path) {
        val command = ServerManagerCommand(plugin)
        val target = root.resolve("plugins/Skript/scripts")
        assertEquals(target.toFile(), command.scriptsDirectory(root.toFile(), "plugins/Skript/scripts"))
        assertTrue(Files.isDirectory(target))
        assertEquals(target.toFile(), command.scriptsDirectory(root.resolve("plugins").toFile(), "Skript/scripts"))
        Files.delete(target)
        Files.createFile(target)
        assertThrows(IllegalStateException::class.java) { command.scriptsDirectory(root.toFile(), "plugins/Skript/scripts") }
        Files.delete(target)
        val dir = target.parent
        Files.delete(dir)
        val elsewhere = Files.createDirectory(root.resolve("elsewhere"))
        Files.createSymbolicLink(dir, elsewhere)
        assertThrows(IllegalArgumentException::class.java) { command.scriptsDirectory(root.toFile(), "plugins/Skript/scripts") }
        assertFalse(Files.exists(elsewhere.resolve("scripts")))
    }
}
