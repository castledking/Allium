package codes.castled.ServerManager.editor

import codes.castled.ServerManager.ManagerTasks
import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.ConfigManager
import codes.castled.ServerManager.managers.EditorSessionManager
import codes.castled.ServerManager.managers.FileManager
import codes.castled.ServerManager.web.EditorBackendClient
import org.bukkit.command.ConsoleCommandSender
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import java.util.logging.Logger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EditorLocalRouterTest {
    @TempDir lateinit var root: File
    private val plugin = mock(ServerManager::class.java)
    private val sessions = EditorSessionManager(plugin)
    private val audit = EditorAuditManager(plugin)
    private val client = EditorBackendClient(plugin)
    private val console = mock(ConsoleCommandSender::class.java)
    private val approvals = ArrayDeque<Runnable>()
    private lateinit var id: String
    private val file get() = root.resolve("Project/test.yml")

    @BeforeEach fun setup() {
        val files = mock(FileManager::class.java)
        val config = mock(ConfigManager::class.java)
        val tasks = mock(ManagerTasks::class.java) { call ->
            if (call.method.name == "file") approvals.addLast(call.getArgument<Runnable>(0))
            null
        }
        `when`(console.name).thenReturn("Console")
        `when`(plugin.tasks).thenReturn(tasks)
        `when`(plugin.fileManager).thenReturn(files)
        `when`(plugin.configManager).thenReturn(config)
        `when`(config.editorBranding).thenReturn(EditorBranding("Test Server"))
        `when`(files.baseDirectory).thenReturn(root)
        `when`(plugin.logger).thenReturn(Logger.getLogger("EditorLocalRouterTest"))
        `when`(plugin.editorSessionManager).thenReturn(sessions)
        `when`(plugin.editorAuditManager).thenReturn(audit)
        file.parentFile.mkdirs()
        file.writeText("original")
        id = sessions.create(UUID.randomUUID(), "Alex", "Project", "Project/test.yml", false, "editor").token
    }

    private fun call(type: String, vararg fields: Pair<String, Any>) =
        client.route(id, type, JSONObject(mapOf(*fields))) as JSONObject

    private fun save(value: String) = call("WRITE_FILE", "path" to "Project/test.yml", "content" to value)
    private fun paths(vararg names: String) = "paths" to JSONArray(names.toList())
    private fun approve() {
        audit.applyStaged(id, console)
        approvals.removeFirst().run()
    }

    @Test fun `session exposes branding and scoped opening target and revocation invalidates every call`() {
        val info = call("SESSION_INFO")
        assertEquals("Test Server", info.getJSONObject("branding").getString("name"))
        assertEquals("Project/test.yml", info.getString("openPath"))
        assertTrue(info.getJSONArray("capabilities").toList().contains("session-control"))
        assertTrue(save("pending").getBoolean("staged"))
        assertTrue(call("CLOSE_SESSION").getBoolean("success"))
        assertEquals(0, audit.stagedCount(id))
        assertThrows(SecurityException::class.java) { call("READ_FILE", "path" to "Project/test.yml") }
        assertThrows(SecurityException::class.java) { save("changed") }
        assertEquals("original", file.readText())
    }

    @Test fun `review preserves latest staged text and refuses a stale disk snapshot`() {
        assertTrue(save("first").getBoolean("staged"))
        assertTrue(save("next").getBoolean("staged"))
        assertEquals(1, audit.stagedCount(id))
        assertEquals("next", client.route(id, "READ_FILE", JSONObject().put("path", "Project/test.yml")))
        assertEquals("original", call("FILE_STATE", "path" to "Project/test.yml").getString("content"))
        file.writeText("external")
        approve()
        assertEquals(1, audit.stagedCount(id))
        assertEquals("external", file.readText())
        assertTrue(save("new").getBoolean("conflict"))
        assertEquals(1, audit.discardStaged(id, console))
        save("new")
        approve()
        assertEquals(0, audit.stagedCount(id))
        assertEquals("new", file.readText())
    }

    @Test fun `a queued approval cannot outlive the session or include later saves`() {
        save("first")
        audit.applyStaged(id, console)
        assertFalse(save("replacement").getBoolean("success"))
        sessions.closeSession(id)
        approvals.removeFirst().run()
        assertEquals("original", file.readText())
    }

    @Test fun `mixed text and binary apply validates all revisions before writing`() {
        sessions.trustSessionAsConsole(id)
        val state = call("FILE_STATE", "path" to "Project/test.yml")
        val text = JSONObject().put("path", "Project/test.yml").put("content", "new")
            .put("expectedRevision", state.getString("revision"))
        val image = JSONObject().put("path", "Project/icon.png").put("encoding", "base64")
            .put("data", "AAEC").put("expectedRevision", "stale")
        val edits = JSONArray().put(text).put(image)
        assertTrue(call("APPLY", "edits" to edits).getBoolean("conflict"))
        assertEquals("original", file.readText())
        image.put("expectedRevision", "missing")
        assertTrue(call("APPLY", "edits" to edits).getBoolean("success"))
        assertEquals("new", file.readText())
        assertEquals("AAEC", call("READ_FILE_BYTES", "path" to "Project/icon.png").getString("data"))
        assertArrayEquals(byteArrayOf(0, 1, 2), root.resolve("Project/icon.png").readBytes())
        assertTrue(call("APPLY", "edits" to edits).getBoolean("conflict"))
    }

    @Test fun `folder suggestions include nested unvisited directories and stay inside the scoped session`() {
        root.resolve("Project/config/season #1/events").mkdirs()
        root.resolve("Project/empty").mkdirs()
        val outside = root.resolve("ProjectBackup/private").apply { mkdirs() }
        Files.createSymbolicLink(root.resolve("Project/link").toPath(), outside.toPath())
        val index = call("LIST_FOLDERS")
        assertFalse(index.getBoolean("truncated"))
        assertEquals(setOf("Project/config", "Project/config/season #1", "Project/config/season #1/events", "Project/empty"),
            index.getJSONArray("folders").toList().toSet())
        assertFalse(call("LIST_FOLDERS", "path" to "Project/link").getBoolean("success"))
        assertFalse(call("LIST_FOLDERS", "path" to "").getBoolean("success"))
        assertFalse(call("LIST_FOLDERS", "path" to "ProjectBackup").getBoolean("success"))
    }

    @Test fun `folder suggestions stop at the directory cap`() {
        repeat(EditorLimits.ENTRIES + 1) { root.resolve("Project/sub$it").mkdir() }
        val index = call("LIST_FOLDERS")
        assertTrue(index.getBoolean("truncated"))
        assertEquals(EditorLimits.ENTRIES, index.getJSONArray("folders").length())
    }

    @Test fun `scope covers every destination and recursive operation including upload and archive`() {
        sessions.trustSessionAsConsole(id)
        val other = root.resolve("ProjectBackup").apply { mkdirs() }
        val secret = other.resolve("secret.txt").apply { writeText("private") }
        Files.createSymbolicLink(root.resolve("Project/link").toPath(), other.toPath())
        val uploads = JSONArray().put(JSONObject().put("name", "ok.txt").put("data", "AA=="))
            .put(JSONObject().put("name", "../ProjectBackup/secret.txt").put("data", "AA=="))
        val blocked = listOf(
            call("READ_FILE", "path" to "ProjectBackup/secret.txt"),
            call("LIST_FILES", "path" to ""),
            call("LIST_FILES", "path" to "Project/link"),
            call("WRITE_FILE", "path" to "Project/link/secret.txt", "content" to "changed"),
            call("DELETE_FILES", paths("Project")),
            call("DOWNLOAD_FILES", paths("Project")),
            call("DUPLICATE_FILES", paths("Project")),
            call("ARCHIVE_FILES", paths("Project/test.yml"), "destination" to "ProjectBackup/test.gz"),
            call("RENAME_FILE", "path" to "Project/test.yml", "newPath" to "ProjectBackup/file"),
            call("UPLOAD_FILES", "dir" to "Project", "files" to uploads),
            call("REPLACE_ALL_IN_FILE", "path" to "ProjectBackup/secret.txt", "query" to "private", "replaceWith" to "")
        )
        blocked.forEach { assertFalse(it.getBoolean("success"), it.toString()) }
        assertEquals(0, call("FIND_IN_FILES", "dir" to "Project", "query" to "private").getInt("count"))
        assertEquals("private", secret.readText())
        assertFalse(root.resolve("Project/ok.txt").exists())
        assertTrue(file.exists())
    }

    @Test fun `a staged edit cannot follow a symlink swapped in after review`() {
        val child = root.resolve("Project/child").apply { mkdirs() }
        val other = root.resolve("Other").apply { mkdirs() }
        call("WRITE_FILE", "path" to "Project/child/a.txt", "content" to "unsafe")
        child.delete()
        Files.createSymbolicLink(child.toPath(), other.toPath())
        approve()
        assertEquals(1, audit.stagedCount(id))
        assertFalse(other.resolve("a.txt").exists())
    }

    @Test fun `find and replace agree on mixed case long lines and staged content`() {
        val prefix = "x".repeat(300)
        file.writeText("${prefix}Alpha alpha ALPHA\r\n")
        fun find(exact: Boolean) = call("FIND_IN_FILES", "dir" to "Project", "query" to "alpha", "caseSensitive" to exact)
        fun replace(exact: Boolean) = call("REPLACE_ALL_IN_FILE", "path" to "Project/test.yml",
            "query" to "alpha", "replaceWith" to "beta", "caseSensitive" to exact)
        val results = find(false)
        assertEquals(3, results.getInt("count"))
        val hit = results.getJSONArray("files").getJSONObject(0).getJSONArray("hits").getJSONObject(0)
        assertEquals(300, hit.getInt("col"))
        val offset = hit.getInt("col") - hit.getInt("previewStart")
        assertEquals("Alpha", hit.getString("text").substring(offset, offset + hit.getInt("len")))
        assertEquals(1, find(true).getInt("count"))
        assertEquals(1, replace(true).getInt("count"))
        assertEquals(2, find(false).getInt("count"))
        assertEquals(2, replace(false).getInt("count"))
        assertEquals(0, find(false).getInt("count"))
        assertTrue(file.readText().contains("ALPHA"))
        approve()
        assertEquals("${prefix}beta beta beta\r\n", file.readText())
    }

    @Test fun `replace preserves line endings and invalid or empty searches fail`() {
        file.writeText("alpha\r\nbeta beta\r\n")
        assertFalse(call("REPLACE_ALL_IN_FILE", "path" to "Project/test.yml", "query" to "", "replaceWith" to "a")
            .getBoolean("success"))
        val replace = call("REPLACE_ONE_IN_FILE", "path" to "Project/test.yml", "line" to 1, "start" to 5, "end" to 9,
            "expect" to "beta", "replaceWith" to "gamma")
        assertTrue(replace.getBoolean("staged"))
        assertEquals(1, call("REPLACE_ALL_IN_FILE", "path" to "Project/test.yml", "query" to "beta", "replaceWith" to "delta")
            .getInt("count"))
        approve()
        assertEquals("alpha\r\ndelta gamma\r\n", file.readText())
    }

    @Test fun `archive and download preserve tree names and staged unpack checks overwritten destinations`() {
        val nested = file.parentFile.resolve("nested").apply { mkdir() }
        val contents = nested.resolve("a.txt").apply { writeText("original") }
        sessions.trustSessionAsConsole(id)
        assertTrue(call("ARCHIVE_FILES", paths("Project/nested")).getBoolean("success"))
        val archive = file.parentFile.resolve("archive.tar.gz")
        assertTrue(archive.exists())
        val download = call("DOWNLOAD_FILES", paths("Project/nested"))
        assertTrue(download.getBoolean("archive"))
        assertTrue(Base64.getDecoder().decode(download.getString("data")).isNotEmpty())
        assertTrue(call("DELETE_FILES", paths("Project/nested")).getBoolean("success"))
        assertFalse(contents.exists())
        assertTrue(call("UNARCHIVE_FILE", "path" to "Project/archive.tar.gz").getBoolean("success"))
        assertEquals("original", contents.readText())
        sessions.untrustSession(id)
        assertTrue(call("UNARCHIVE_FILE", "path" to "Project/archive.tar.gz").getBoolean("staged"))
        contents.writeText("recent")
        approve()
        assertEquals("recent", contents.readText())
        assertEquals(1, audit.stagedCount(id))
    }

    @Test fun `a single-volume RAR is extracted only after approval`() {
        // A stored RAR4 member with the canonical ENDARC flags and a binary payload.
        val archive = "UmFyIRoHAM+QcwAADQAAAAAAAAAXanQAgCoAGAAAABgAAAADXMQE5wAAQVgUMAoApIEAAHN0b3JlZC5iaW5FeGFtcGxlIGJpbmFyeSBwYXlsb2FkAP7EPXsAQAcA"
        file.parentFile.resolve("upload.rar").writeBytes(Base64.getDecoder().decode(archive))
        val extracted = file.parentFile.resolve("stored.bin")
        assertTrue(call("UNARCHIVE_FILE", "path" to "Project/upload.rar").getBoolean("staged"))
        assertFalse(extracted.exists())
        approve()
        assertArrayEquals("Example binary payload".toByteArray() + byteArrayOf(0, -2), extracted.readBytes())
    }

    @Test fun `zip rejects traversal links and oversized output before writing any entries`() {
        sessions.trustSessionAsConsole(id)
        val directory = file.parentFile
        Files.createSymbolicLink(directory.resolve("link").toPath(), root.toPath())
        for (unsafe in listOf("../escape", "link/escape", "C:/escape", "/escape", "big")) {
            val zip = ByteArrayOutputStream()
            ZipOutputStream(zip).use { out ->
                out.putNextEntry(ZipEntry("good"))
                out.write(1)
                out.closeEntry()
                out.putNextEntry(ZipEntry(unsafe))
                if (unsafe == "big") repeat(17) { out.write(ByteArray(1024 * 1024)) }
                out.closeEntry()
            }
            directory.resolve("test.zip").writeBytes(zip.toByteArray())
            val result = call("UNARCHIVE_FILE", "path" to "Project/test.zip")
            assertFalse(result.getBoolean("success"), "Unexpectedly extracted $unsafe")
            assertFalse(directory.resolve("good").exists())
            assertFalse(root.resolve("escape").exists())
        }
    }

    @Test fun `move copy upload and disable stay local and preserve file bytes`() {
        sessions.trustSessionAsConsole(id)
        val upload = JSONArray().put(JSONObject().put("name", "folder/raw.bin").put("data", "AAEC"))
        assertTrue(call("UPLOAD_FILES", "dir" to "Project", "files" to upload).getBoolean("success"))
        assertTrue(call("DUPLICATE_FILES", paths("Project/folder")).getBoolean("success"))
        assertTrue(call("RENAME_FILE", "path" to "Project/folder (copy)/raw.bin", "newPath" to "Project/other.bin").getBoolean("success"))
        assertTrue(call("DELETE_FILES", paths("Project/other.bin"), "mode" to "disable").getBoolean("success"))
        assertArrayEquals(byteArrayOf(0, 1, 2), root.resolve("Project/other.bin.disabled").readBytes())
        assertArrayEquals(byteArrayOf(0, 1, 2), root.resolve("Project/folder/raw.bin").readBytes())
    }

    @Test fun `binary disk reads bypass staged bytes and preserving the baseline allows another save`() {
        val name = "Project/image.png"
        val target = root.resolve(name)
        target.writeBytes(byteArrayOf(0))
        val path = "path" to name
        val baseline = call("READ_FILE_BYTES", path).getString("revision")
        assertTrue(call("WRITE_FILE_BYTES", path, "data" to "AQ==", "expectedRevision" to baseline).getBoolean("staged"))
        val staged = call("READ_FILE_BYTES", path)
        assertTrue(staged.getBoolean("staged"))
        assertEquals("AQ==", staged.getString("data"))
        assertEquals(baseline, staged.getString("revision"))
        val disk = call("READ_FILE_BYTES", path, "diskOnly" to "1")
        assertFalse(disk.getBoolean("staged"))
        assertEquals("AA==", disk.getString("data"))
        assertTrue(call("WRITE_FILE_BYTES", path, "data" to "Ag==", "expectedRevision" to baseline).getBoolean("staged"))
        approve()
        assertArrayEquals(byteArrayOf(2), target.readBytes())
    }

    @Test fun `excessive selections and invalid upload data leave the entire batch unchanged`() {
        sessions.trustSessionAsConsole(id)
        val bad = JSONArray().put(JSONObject().put("name", "ok.txt").put("data", "AQ=="))
            .put(JSONObject().put("name", "bad.txt").put("data", "%%%"))
        assertFalse(call("UPLOAD_FILES", "dir" to "Project", "files" to bad).getBoolean("success"))
        assertFalse(root.resolve("Project/ok.txt").exists())
        val many = JSONArray(List(EditorLimits.SELECTION + 1) { "Project/test.yml" })
        assertFalse(call("DELETE_FILES", "paths" to many).getBoolean("success"))
        assertEquals("original", file.readText())
        val large = ByteArray(EditorLimits.BYTES + 1)
        assertFalse(audit.submit(id, EditorOperation.WriteBytes("Project/icon.png", large)).getBoolean("success"))
        assertFalse(root.resolve("Project/icon.png").exists())
    }

    @Test fun `trusted ZIP extraction preserves nested bytes and directories`() {
        sessions.trustSessionAsConsole(id)
        val folder = file.parentFile
        ZipOutputStream(folder.resolve("files.zip").outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("textures/"))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("textures/file.bin"))
            zip.write(byteArrayOf(-1, 2, 3))
            zip.closeEntry()
        }
        val result = call("UNARCHIVE_FILE", "path" to "Project/files.zip")
        assertTrue(result.getBoolean("success"), result.toString())
        assertArrayEquals(byteArrayOf(-1, 2, 3), folder.resolve("textures/file.bin").readBytes())
    }
}
