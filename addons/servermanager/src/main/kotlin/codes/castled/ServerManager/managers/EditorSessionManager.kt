package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.io.File
import java.security.SecureRandom
import java.util.HexFormat
import java.util.UUID

/** Public session ids are used by staff commands. They never authenticate an HTTP request. */
class EditorSessionManager(private val plugin: ServerManager, private val clock: () -> Long = System::currentTimeMillis) {
    private val random = SecureRandom()
    private var closed = false
    private val sessions = mutableMapOf<String, EditorSession>()
    private val trusted = mutableSetOf<String>()
    private data class Grant(val id: String, val expires: Long)
    private val links = mutableMapOf<String, Grant>()
    private val cookies = mutableMapOf<String, String>()
    @Volatile var ttlMs = 60 * 60 * 1000L

    data class EditorSession(
        val token: String,
        val playerUuid: UUID,
        val basePath: String,
        val playerName: String = playerUuid.toString(),
        val openPath: String? = null,
        val createdAt: Long = System.currentTimeMillis(),
        @Volatile var lastAccessed: Long = createdAt,
        val console: Boolean = false,
        val permission: String = "servermanager.editor"
    )

    private fun randomId(bytes: Int) = HexFormat.of().formatHex(ByteArray(bytes).also(random::nextBytes))

    @Synchronized
    fun create(owner: UUID, name: String, path: String, openPath: String?, console: Boolean, permission: String): EditorSession {
        check(!closed) { "Editor is stopping" }
        pruneExpired()
        require(sessions.size < 64 && sessions.values.count { it.playerUuid == owner } < 8) {
            "Close an old session with /sm session list before opening another."
        }
        val session = EditorSession(randomId(8), owner, path, name, openPath, clock(), console = console, permission = permission)
        sessions[session.token] = session
        return session
    }

    @Synchronized
    fun getSession(token: String): EditorSession? {
        val session = sessions[token] ?: return null
        if (expired(session, clock())) {
            closeSession(token)
            return null
        }
        return session
    }

    private fun expired(session: EditorSession, now: Long) =
        now - session.lastAccessed >= ttlMs || now - session.createdAt >= 8 * 3600000L

    @Synchronized
    fun getEditorPublicUrl(token: String): String {
        requireNotNull(getSession(token)) { "Session expired" }
        val link = randomId(32)
        links.entries.removeIf { it.value.id == token }
        links[link] = Grant(token, clock() + 90_000L)
        return plugin.panel.settings.origin + "/#" + link
    }

    @Synchronized
    fun exchange(link: String): Pair<EditorSession, String>? {
        val grant = links.remove(link) ?: return null
        if (clock() >= grant.expires) return null
        val session = getSession(grant.id) ?: return null
        val cookie = randomId(32)
        cookies[session.token] = cookie
        session.lastAccessed = clock()
        return session to cookie
    }

    @Synchronized
    fun authenticate(token: String, cookie: String): EditorSession? {
        if (cookie.isEmpty() || cookies[token] != cookie) return null
        val session = getSession(token) ?: return null
        session.lastAccessed = clock()
        return session
    }

    fun getPlayerForToken(token: String): Player? = getSession(token)?.playerUuid?.let { Bukkit.getPlayer(it) }
    fun getEditorBasePath(token: String): File? = getSession(token)?.let { File(plugin.fileManager.baseDirectory, it.basePath) }
    fun getEditorBasePathRelative(token: String) = getSession(token)?.basePath
    fun isOwner(token: String, uuid: UUID) = getSession(token)?.playerUuid == uuid

    @Synchronized fun trustSession(token: String, playerUuid: UUID): Boolean =
        isOwner(token, playerUuid) && trustSessionAsConsole(token)
    @Synchronized fun trustSessionAsConsole(token: String): Boolean {
        if (getSession(token) == null) return false
        trusted.add(token)
        return true
    }
    @Synchronized fun untrustSession(token: String) = trusted.remove(token)
    @Synchronized fun isTrusted(token: String) = token in trusted
    @Synchronized fun isTrusted(token: String, playerUuid: UUID) = isOwner(token, playerUuid) && isTrusted(token)
    @Synchronized fun activeSessions(): List<EditorSession> {
        pruneExpired()
        return sessions.values.sortedByDescending { it.createdAt }
    }
    fun getActiveTokens() = activeSessions().map { it.token }

    @Synchronized fun pruneExpired() {
        val now = clock()
        links.entries.removeIf { now >= it.value.expires }
        sessions.values.filter { expired(it, now) }.forEach { closeSession(it.token) }
    }

    @Synchronized fun closeSession(token: String): Boolean {
        if (sessions.remove(token) == null) return false
        links.entries.removeIf { it.value.id == token }
        cookies.remove(token)
        trusted.remove(token)
        plugin.editorAuditManager.clear(token)
        return true
    }

    fun revokeSession(token: String) = closeSession(token)
    @Synchronized fun closeFor(uuid: UUID) {
        sessions.values.filter { it.playerUuid == uuid }.forEach { closeSession(it.token) }
    }

    @Synchronized fun shutdown() {
        closed = true
        sessions.keys.toList().forEach { closeSession(it) }
    }
}
