package codes.castled.ServerManager.web

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.EditorLimits
import codes.castled.ServerManager.editor.EditorLimits.failure
import codes.castled.ServerManager.editor.EditorOperation
import codes.castled.ServerManager.editor.EditorPaths
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Base64

/** Blocking RPCs for the bundled panel. Only the authenticated HTTP worker calls this router. */
class EditorBackendClient(private val plugin: ServerManager) {
    private val audit get() = plugin.editorAuditManager
    private val sessions get() = plugin.editorSessionManager

    fun route(token: String, type: String, payload: JSONObject): Any {
        if (sessions.getSession(token) == null) throw SecurityException("Editor session expired")
        if (type == "CLOSE_SESSION") return JSONObject().put("success", sessions.closeSession(token))
        val ops = audit.fileOps()
        return synchronized(ops) {
            val session = sessions.getSession(token) ?: throw SecurityException("Editor session expired")
            try {
                val scope = EditorPaths.relative(session.basePath)
                fun path(key: String = "path") = ops.scoped(scope, payload.getString(key))
                fun directory(key: String) = ops.scoped(scope, payload.optString(key, scope), allowRoot = true)
                fun selection() = payload.getJSONArray("paths").let { list ->
                    require(list.length() in 1..EditorLimits.SELECTION) { "Invalid number of paths" }
                    List(list.length()) { ops.scoped(scope, list.getString(it), allowRoot = type == "DOWNLOAD_FILES") }
                }
                fun submit(op: EditorOperation) = audit.submit(token, op, revision(payload))
                when (type) {
                    "SESSION_INFO" -> {
                        val brand = plugin.configManager.editorBranding
                        JSONObject().put("basePath", scope)
                            .put("rootPath", plugin.fileManager.baseDirectory.name)
                            .put("trusted", sessions.isTrusted(token, session.playerUuid))
                            .put("capabilities", JSONArray(listOf("binary-files", "session-control", "revisions")))
                            .put("branding", JSONObject().put("name", brand.name).put("icon", brand.icon ?: JSONObject.NULL))
                            .put("pending", audit.stagedCount(token))
                            .apply { session.openPath?.let { put("openPath", ops.scoped(scope, it)) } }
                    }
                    "LIST_FILES" -> ops.listFiles(directory("path"))
                    "LIST_FOLDERS" -> ops.listFolders(directory("path"))
                    "READ_FILE", "READ_FILE_BYTES", "FILE_STATE" -> {
                        val name = path()
                        val binary = type == "READ_FILE_BYTES"
                        val disk = ops.read(name, if (binary) EditorLimits.BYTES else EditorLimits.TEXT)
                        val diskOnly = type == "FILE_STATE" || payload.optBoolean("diskOnly") || payload.optString("diskOnly") == "1"
                        val pending = if (diskOnly) null else audit.stagedBytes(token, name)
                        val data = pending ?: disk
                        val info = JSONObject().put("success", true).put("exists", data != null)
                            .put("revision", EditorLimits.revision(disk))
                        if (binary) {
                            if (data != null) info.put("staged", pending != null).put("size", data.size)
                                .put("data", Base64.getEncoder().encodeToString(data))
                            info
                        } else {
                            val content = data?.decodeToString(throwOnInvalidSequence = true) ?: JSONObject.NULL
                            if (type == "FILE_STATE") info.put("content", content) else content
                        }
                    }
                    "APPLY" -> applyEdits(token, scope, payload.getJSONArray("edits"))
                    "WRITE_FILE" -> submit(EditorOperation.Write(path(), payload.getString("content")))
                    "WRITE_FILE_BYTES" -> submit(EditorOperation.WriteBytes(path(), decode(payload)))
                    "CREATE_FOLDER" -> submit(EditorOperation.CreateFolder(path()))
                    "RENAME_FILE" -> submit(EditorOperation.Rename(path(), path("newPath"), payload.optBoolean("overwrite")))
                    "DELETE_FILES" -> when (payload.optString("mode")) {
                        "disable" -> disable(token, scope, selection())
                        "", "delete" -> {
                            val paths = selection()
                            submit(EditorOperation.Delete(paths)).also { result ->
                                if (!result.optBoolean("success")) {
                                    val locked = paths.filter { ops.resolveUnderBase(it)?.isFile == true }
                                    if (locked.isNotEmpty()) result.put("canDisable", JSONArray(locked))
                                        .put("nextSteps", JSONArray(listOf("Stop the server before removing a locked file.")))
                                }
                            }
                        }
                        else -> failure("Unknown deletion mode")
                    }
                    "DUPLICATE_FILES" -> submit(EditorOperation.Duplicate(selection()))
                    "ARCHIVE_FILES" -> {
                        val paths = selection()
                        val parent = paths.first().substringBeforeLast('/', "")
                        val fallback = if (parent.isEmpty()) "archive.tar.gz" else "$parent/archive.tar.gz"
                        submit(EditorOperation.Archive(paths, ops.scoped(scope, payload.optString("destination", fallback))))
                    }
                    "UNARCHIVE_FILE" -> submit(EditorOperation.Unarchive(path()))
                    "DOWNLOAD_FILES" -> submit(EditorOperation.Download(selection()))
                    "UPLOAD_FILES" -> {
                        val files = payload.getJSONArray("files")
                        require(files.length() in 1..EditorLimits.SELECTION) { "Invalid number of uploads" }
                        var remaining = EditorLimits.BYTES
                        val uploads = List(files.length()) { i ->
                            val item = files.getJSONObject(i)
                            val bytes = decode(item, remaining)
                            remaining -= bytes.size
                            EditorOperation.UploadedFile(EditorPaths.relative(item.getString("name")), bytes)
                        }
                        submit(EditorOperation.Upload(directory("dir"), uploads))
                    }
                    "FIND_IN_FILES" -> ops.findInFiles(directory("dir"), payload.getString("query"),
                        payload.optBoolean("caseSensitive")) { audit.stagedBytes(token, it) }
                    "REPLACE_ALL_IN_FILE" -> submit(EditorOperation.ReplaceAll(path(),
                        payload.getString("query"), payload.getString("replaceWith"), payload.optBoolean("caseSensitive")))
                    "REPLACE_ONE_IN_FILE" -> submit(EditorOperation.ReplaceOne(path(), payload.getInt("line"),
                        payload.getInt("start"), payload.getInt("end"), payload.getString("expect"), payload.getString("replaceWith")))
                    else -> failure("Unknown editor operation")
                }
            } catch (_: JSONException) {
                failure("Missing or invalid editor field")
            } catch (error: IllegalArgumentException) {
                failure(error.message ?: "Invalid editor request")
            } catch (_: java.nio.charset.CharacterCodingException) {
                failure("File is not valid UTF-8")
            } catch (_: java.io.IOException) {
                failure("Unable to access this path")
            }
        }
    }

    /** A locked file can sometimes be disabled for the next startup by renaming it. */
    private fun disable(token: String, scope: String, paths: List<String>): JSONObject {
        val ops = audit.fileOps()
        val renames = paths.map { source ->
            require(ops.resolveUnderBase(source)?.isFile == true) { "Disable requires a regular file" }
            var target = ops.scoped(scope, "$source.disabled")
            if (ops.resolveUnderBase(target)?.exists() == true) {
                target = ops.scoped(scope, "$source.${System.currentTimeMillis()}.disabled")
            }
            EditorOperation.Rename(source, target, false)
        }
        val disabled = JSONArray()
        var staged = false
        for (rename in renames) {
            val result = audit.submit(token, rename)
            if (!result.optBoolean("success")) return result.put("disabled", disabled)
            staged = staged || result.optBoolean("staged")
            disabled.put(JSONObject().put("from", rename.path).put("to", rename.newPath))
        }
        return JSONObject().put("success", true).put("staged", staged).put("disabled", disabled)
    }

    private fun revision(edit: JSONObject) = if (edit.isNull("expectedRevision")) null else edit.getString("expectedRevision")

    private fun decode(file: JSONObject, limit: Int = EditorLimits.BYTES): ByteArray {
        val encoded = file.getString("data")
        require(encoded.length <= (limit + 2) / 3 * 4) { "Upload exceeds 16 MiB" }
        val data = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid base64 file data")
        }
        require(data.size <= limit) { "Upload exceeds 16 MiB" }
        return data
    }

    private fun applyEdits(token: String, scope: String, edits: JSONArray): JSONObject {
        require(edits.length() in 1..EditorLimits.SELECTION) { "Invalid number of edits" }
        val pending = JSONArray()
        val failed = JSONArray()
        var remaining = EditorLimits.BYTES
        val seen = hashSetOf<String>()
        val requests = List(edits.length()) { i ->
            val item = edits.getJSONObject(i)
            val path = audit.fileOps().scoped(scope, item.getString("path"))
            require(seen.add(path)) { "Duplicate edit path" }
            val operation = when (item.optString("encoding")) {
                "base64" -> EditorOperation.WriteBytes(path, decode(item, remaining).also { remaining -= it.size })
                "", "utf-8" -> {
                    val content = item.getString("content")
                    val size = content.encodeToByteArray(throwOnInvalidSequence = true).size
                    require(size <= EditorLimits.TEXT && size <= remaining) { "Edit exceeds size limit" }
                    remaining -= size
                    EditorOperation.Write(path, content)
                }
                else -> throw IllegalArgumentException("Unknown file encoding")
            }
            operation to revision(item)
        }
        // Validate the whole selection first so an invalid path or stale file cannot partially apply the batch.
        for ((operation, expected) in requests) {
            val path = operation.paths.single()
            require(seen.none { other -> other.startsWith("$path/") }) { "Conflicting file and directory paths" }
            val current = audit.fileOps().read(path)
            if (expected != null && expected != EditorLimits.revision(current)) {
                return failure("File changed on disk").put("conflict", true).put("message", "File changed on disk: $path")
            }
        }
        for ((operation, expected) in requests) {
            val path = operation.paths.single()
            val result = audit.submit(token, operation, expected)
            if (!result.optBoolean("success")) failed.put(JSONObject().put("path", path).put("error", result.optString("error")))
            else if (result.optBoolean("staged")) pending.put(path)
        }
        if (failed.length() > 0) return failure("Some edits failed").put("failed", failed).put("pending", pending)
            .put("message", failed.getJSONObject(0).getString("error"))
        return JSONObject().put("success", true).put("staged", pending.length() > 0).put("pending", pending)
            .put("message", if (pending.length() > 0) "Queued for in-game approval." else "Changes saved.")
    }
}
