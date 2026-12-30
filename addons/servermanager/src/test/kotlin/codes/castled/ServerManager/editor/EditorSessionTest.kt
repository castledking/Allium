package codes.castled.ServerManager.editor

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.EditorSessionManager
import codes.castled.ServerManager.web.PanelServer
import codes.castled.ServerManager.web.PanelSettings
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import java.util.UUID

class EditorSessionTest {
    private val plugin = mock(ServerManager::class.java)
    private val owner = UUID.randomUUID()
    private val audit = mock(EditorAuditManager::class.java)
    private var time = 0L
    private val sessions = EditorSessionManager(plugin) { time }
    init {
        val panel = mock(PanelServer::class.java)
        `when`(plugin.panel).thenReturn(panel)
        `when`(panel.settings).thenReturn(PanelSettings(true, 8787, "http://127.0.0.1:8787", "plugins", 60, true))
        `when`(plugin.editorAuditManager).thenReturn(audit)
    }
    private fun create() = sessions.create(owner, "Alice", "Plugin", "Plugin/config.yml", false, "servermanager.editor")
    private fun link(id: String) = sessions.getEditorPublicUrl(id).substringAfter('#')

    @Test fun `command handles cannot log in and closing revokes the browser and queue`() {
        val id = create().token
        assertNull(sessions.exchange(id))
        assertFalse(sessions.trustSession(id, UUID.randomUUID()))
        assertTrue(sessions.trustSession(id, owner))
        val key = link(id)
        val (session, cookie) = sessions.exchange(key)!!
        assertNull(sessions.exchange(key))
        assertEquals("Alice", session.playerName)
        assertEquals("Plugin/config.yml", session.openPath)
        assertNull(sessions.authenticate(id, key))
        assertSame(session, sessions.authenticate(id, cookie))
        assertTrue(sessions.closeSession(id))
        assertNull(sessions.authenticate(id, cookie))
        assertFalse(sessions.isTrusted(id))
        assertFalse(sessions.closeSession(id))
        verify(audit).clear(id)
    }

    @Test fun `listing and building links cannot extend idle lifetime`() {
        val id = create().token
        val key = link(id)
        time += 91_000L
        assertNull(sessions.exchange(key))
        assertEquals(0, sessions.activeSessions().single().lastAccessed)
        val fresh = link(id)
        time += sessions.ttlMs
        assertTrue(sessions.activeSessions().isEmpty())
        assertNull(sessions.exchange(fresh))
    }

    @Test fun `replacement login invalidates the previous browser and quit revokes every session`() {
        val id = create().token
        val first = sessions.exchange(link(id))!!.second
        val second = sessions.exchange(link(id))!!.second
        assertNull(sessions.authenticate(id, first))
        assertNotNull(sessions.authenticate(id, second))
        val pending = link(create().token)
        sessions.closeFor(owner)
        assertNull(sessions.exchange(pending))
        assertNull(sessions.authenticate(id, second))
        assertTrue(sessions.activeSessions().isEmpty())
    }
}
