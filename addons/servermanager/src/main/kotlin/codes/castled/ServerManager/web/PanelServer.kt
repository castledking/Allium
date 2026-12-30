package codes.castled.ServerManager.web

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.EditorSessionManager.EditorSession
import codes.castled.ServerManager.pluginsFolder
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Only the in-process console and file APIs are exposed. No external registration or proxy is needed. */
internal class PanelServer(private val plugin: ServerManager, val settings: PanelSettings) : AutoCloseable {
    private val sessions get() = plugin.editorSessionManager
    private val console by lazy { ConsoleLog(pluginsFolder(plugin.dataFolder).parentFile.toPath().resolve("logs/latest.log")) }
    private val workers = ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS, ArrayBlockingQueue(24),
        java.util.concurrent.ThreadFactory { job -> Thread(job, "ServerManager panel").apply { isDaemon = true } })
    private var server: HttpServer? = null
    @Volatile private var closed = false
    private val authority = URI(settings.origin).rawAuthority
    private val secure = settings.origin.startsWith("https:")
    private val editor = Regex("/editor/[0-9a-f]{16}")
    private val asset = Regex("/editor/([a-zA-Z0-9._-]+\\.(?:css|js|png|svg|woff2))")
    private val routes = mapOf(
        "GET session" to "SESSION_INFO", "GET files" to "LIST_FILES", "GET folders" to "LIST_FOLDERS",
        "GET file" to "READ_FILE",
        "GET file-state" to "FILE_STATE", "GET file-bytes" to "READ_FILE_BYTES", "POST session/close" to "CLOSE_SESSION",
        "POST apply" to "APPLY", "POST folder" to "CREATE_FOLDER", "POST rename" to "RENAME_FILE",
        "POST delete" to "DELETE_FILES", "POST duplicate" to "DUPLICATE_FILES", "POST archive" to "ARCHIVE_FILES",
        "POST unarchive" to "UNARCHIVE_FILE", "POST upload" to "UPLOAD_FILES", "POST download" to "DOWNLOAD_FILES",
        "POST find" to "FIND_IN_FILES", "POST replace-one" to "REPLACE_ONE_IN_FILE", "POST replace-all" to "REPLACE_ALL_IN_FILE"
    )

    @Synchronized fun start() {
        check(settings.enabled && !closed) { "The panel is disabled. Review config.yml and restart." }
        if (server != null) return
        val listener = HttpServer.create(InetSocketAddress("127.0.0.1", settings.port), 16)
        try {
            listener.executor = workers
            listener.createContext("/", ::handle)
            listener.start()
            server = listener
        } catch (failure: Throwable) {
            listener.stop(0)
            throw failure
        }
    }

    @Synchronized override fun close() {
        closed = true
        server?.stop(0)
        server = null
        workers.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) = with(exchange) {
        try {
            responseHeaders.set("Cache-Control", "no-store")
            responseHeaders.set("X-Content-Type-Options", "nosniff")
            responseHeaders.set("Referrer-Policy", "no-referrer")
            responseHeaders.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
            if (!authority.equals(requestHeaders.getFirst("Host"), true) ||
                requestHeaders.getFirst("Origin")?.let { it != settings.origin } == true ||
                requestHeaders.getFirst("Sec-Fetch-Site") == "cross-site" && requestURI.path.startsWith("/api/")) {
                return@with errorResponse(403, "Wrong panel origin")
            }
            val path = requestURI.rawPath
            if (requestMethod == "GET" && !path.startsWith("/api/")) {
                val resource = when {
                    path == "/" -> "login.html"
                    editor.matches(path) -> "index.html"
                    else -> asset.matchEntire(path)?.groupValues?.get(1)
                } ?: return@with errorResponse(404, "Unknown page")
                val content = plugin.getResource("panel/$resource")?.use { it.readBytes() }
                    ?: return@with errorResponse(404, "Missing resource")
                val mime = when (resource.substringAfterLast('.')) {
                    "html" -> "text/html; charset=utf-8"
                    "js" -> "application/javascript; charset=utf-8"
                    "css" -> "text/css; charset=utf-8"
                    "png" -> "image/png"
                    "svg" -> "image/svg+xml"
                    else -> "font/woff2"
                }
                return@with send(200, mime, content)
            }
            if (requestHeaders.getFirst("X-ServerManager") != "1") return@with errorResponse(403, "Invalid client")
            if (requestMethod == "POST" && path == "/api/login") {
                val (session, cookie) = sessions.exchange(body(1024).getString("link"))
                    ?: return@with errorResponse(401, "This link expired or was already used.")
                responseHeaders.add("Set-Cookie", "sm_${session.token}=$cookie; Path=/api/; SameSite=Strict; HttpOnly" +
                    if (secure) "; Secure" else "")
                return@with json(JSONObject().put("path", "/editor/" + session.token + if (session.console) "#console" else ""))
            }
            val id = requestHeaders.getFirst("X-ServerManager-Session") ?: throw SecurityException()
            val cookie = requestHeaders["Cookie"].orEmpty().flatMap { it.split(';') }.map { it.trim() }
                .firstOrNull { it.startsWith("sm_$id=") }?.substringAfter('=') ?: throw SecurityException()
            val session = sessions.authenticate(id, cookie) ?: throw SecurityException()
            if (!permitted(session)) {
                sessions.closeSession(id)
                throw SecurityException()
            }
            if (path == "/api/console") {
                if (!session.console) return@with errorResponse(403, "Open /sm console to use the console.")
                if (requestMethod == "GET") return@with json(console.read(query().optLong("after", 0)))
                if (requestMethod == "POST" && settings.commands) {
                    val command = body(8192).getString("command").trim().removePrefix("/")
                    require(command.length in 1..512 && command.none { it.isISOControl() })
                    val accepted = CompletableFuture<Boolean>()
                    plugin.tasks.global {
                        if (sessions.getSession(id) !== session || closed || !accepted.complete(true)) return@global
                        plugin.connection.alert("${session.playerName} sent a Minecraft console command")
                        plugin.server.dispatchCommand(plugin.server.consoleSender, command)
                    }
                    if (!accepted.completeOnTimeout(false, 4, TimeUnit.SECONDS).get()) {
                        return@with errorResponse(503, "Command was not dispatched.")
                    }
                    return@with json(JSONObject().put("success", true))
                }
                return@with errorResponse(403, "Console commands are disabled.")
            }
            if (!path.startsWith("/api/editor/")) return@with errorResponse(404, "Unknown endpoint")
            val type = routes[requestMethod + " " + path.removePrefix("/api/editor/")]
                ?: return@with errorResponse(404, "Unknown operation")
            val input = if (requestMethod == "GET") query() else body(24 * 1024 * 1024)
            val result = plugin.editorBackendClient.route(id, type, input)
            if (result == JSONObject.NULL) return@with errorResponse(404, "File not found")
            if (result is JSONObject) {
                if (requestMethod == "GET" && !result.optBoolean("success", true)) return@with json(result, 400)
                if (requestMethod == "POST") result.put("queueSize", plugin.editorAuditManager.stagedCount(id))
                if (type == "SESSION_INFO") result.put("valid", true).put("console", session.console)
                    .put("consoleCommands", settings.commands).put("root", settings.root)
                if (type == "CLOSE_SESSION") responseHeaders.add("Set-Cookie", "sm_$id=; Path=/api/; Max-Age=0; SameSite=Strict; HttpOnly" + if (secure) "; Secure" else "")
                if (type == "READ_FILE_BYTES" || type == "DOWNLOAD_FILES") {
                    if (!result.optBoolean("success", false)) return@with json(result, 400)
                    if (!result.optBoolean("exists", true)) return@with errorResponse(404, "File not found")
                    result.optString("revision").takeIf { it.isNotEmpty() }?.let { responseHeaders.set("X-Editor-Revision", it) }
                    responseHeaders.set("X-Editor-Staged", if (result.optBoolean("staged")) "1" else "0")
                    val filename = URLEncoder.encode(result.optString("filename", "download"), Charsets.UTF_8).replace("+", "%20")
                    responseHeaders.set("Content-Disposition", "attachment; filename=\"$filename\"; filename*=UTF-8''$filename")
                    return@with send(200, "application/octet-stream", Base64.getDecoder().decode(result.getString("data")))
                }
            }
            if (result is String) send(200, "text/plain; charset=utf-8", result.toByteArray()) else json(result)
        } catch (_: SecurityException) { errorResponse(401, "Session closed or expired.")
        } catch (_: TooLarge) { errorResponse(413, "Request too large.")
        } catch (_: IllegalArgumentException) { errorResponse(400, "Invalid request.")
        } catch (_: JSONException) { errorResponse(400, "Invalid request data.")
        } catch (_: TimeoutException) { errorResponse(503, "The server is busy.")
        } catch (_: IOException) { if (responseCode == -1) errorResponse(500, "I/O error")
        } catch (ex: Exception) {
            if (!closed) plugin.logger.warning("Panel request failed (${ex.javaClass.simpleName})")
            errorResponse(500, "Server error")
        } finally { close() }
    }

    private fun permitted(session: EditorSession): Boolean {
        if (session.playerUuid == UUID(0, 0)) return true
        val result = CompletableFuture<Boolean>()
        plugin.tasks.global {
            val owner = plugin.server.getPlayer(session.playerUuid)
            if (owner == null) result.complete(false)
            else plugin.tasks.owner(owner, Runnable {
                result.complete(owner.hasPermission(session.permission) && sessions.getSession(session.token) === session)
            })
        }
        return result.get(4, TimeUnit.SECONDS)
    }

    private fun HttpExchange.query() = JSONObject().also { data ->
        for (pair in requestURI.rawQuery.orEmpty().split('&')) {
            if (pair.isEmpty()) continue
            val key = URLDecoder.decode(pair.substringBefore('='), Charsets.UTF_8)
            val value = URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8)
            if (key == "diskOnly") data.put(key, value == "1" || value == "true") else data.put(key, value)
        }
    }
    private class TooLarge : Exception()
    private fun HttpExchange.body(limit: Int): JSONObject {
        val bytes = requestBody.readNBytes(limit + 1)
        if (bytes.size > limit) throw TooLarge()
        return JSONObject(String(bytes, Charsets.UTF_8))
    }
    private fun HttpExchange.errorResponse(status: Int, message: String) {
        if (responseCode == -1) json(JSONObject().put("success", false).put("error", message), status)
    }
    private fun HttpExchange.json(data: Any, status: Int = 200) =
        send(status, "application/json; charset=utf-8", data.toString().toByteArray())
    private fun HttpExchange.send(status: Int, mime: String, content: ByteArray) {
        responseHeaders.set("Content-Type", mime)
        sendResponseHeaders(status, content.size.toLong())
        responseBody.use { it.write(content) }
    }
}
