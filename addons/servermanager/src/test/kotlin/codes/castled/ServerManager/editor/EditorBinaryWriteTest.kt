package codes.castled.ServerManager.editor

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.EditorSessionManager
import codes.castled.ServerManager.managers.FileManager
import codes.castled.ServerManager.ManagerTasks
import java.util.UUID
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.logging.Logger
import javax.imageio.ImageIO

/** The texture editor saves PNGs as raw bytes; these must land exactly, or be staged untouched. */
class EditorBinaryWriteTest {
    @TempDir lateinit var directory: File

    private fun plugin(): ServerManager {
        val owner = mock(ServerManager::class.java)
        val files = mock(FileManager::class.java)
        `when`(owner.fileManager).thenReturn(files)
        `when`(files.baseDirectory).thenReturn(directory)
        `when`(owner.logger).thenReturn(Logger.getLogger("EditorBinaryWriteTest"))
        val sessions = mock(EditorSessionManager::class.java)
        val tasks = mock(ManagerTasks::class.java)
        `when`(owner.tasks).thenReturn(tasks)
        `when`(owner.editorSessionManager).thenReturn(sessions)
        `when`(sessions.getSession("token-1")).thenReturn(EditorSessionManager.EditorSession("token-1", UUID.randomUUID(), ""))
        return owner
    }

    private fun png(width: Int, height: Int, paint: (Int, Int) -> Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, paint(x, y))
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    @Test fun `image bytes are written exactly and new files are not owner-only`() {
        val ops = EditorFileOps(plugin())
        val bytes = png(16, 16) { x, y -> if ((x + y) % 2 == 0) 0x80FF0000.toInt() else 0 }

        val result = ops.execute(EditorOperation.WriteBytes("pack/textures/stone.png", bytes))

        assertTrue(result.getBoolean("success"), result.toString())
        assertArrayEquals(bytes, ops.readBytesOrNull("pack/textures/stone.png"))
        val written = File(directory, "pack/textures/stone.png").toPath()
        runCatching { Files.getPosixFilePermissions(written) }.getOrNull()?.let {
            assertEquals("rw-r--r--", PosixFilePermissions.toString(it))
        }
        assertEquals(listOf("stone.png"), File(directory, "pack/textures").list()!!.toList(), "no temp files left behind")
    }

    @Test fun `overwriting keeps the existing file mode`() {
        val ops = EditorFileOps(plugin())
        val target = File(directory, "icon.png")
        target.writeBytes(byteArrayOf(1, 2, 3))
        runCatching { Files.setPosixFilePermissions(target.toPath(), PosixFilePermissions.fromString("rw-rw----")) }

        assertTrue(ops.execute(EditorOperation.WriteBytes("icon.png", byteArrayOf(9, 8, 7))).getBoolean("success"))

        assertArrayEquals(byteArrayOf(9, 8, 7), target.readBytes())
        runCatching { Files.getPosixFilePermissions(target.toPath()) }.getOrNull()?.let {
            assertEquals("rw-rw----", PosixFilePermissions.toString(it))
        }
    }

    @Test fun `a folder in the way is reported instead of replaced`() {
        val ops = EditorFileOps(plugin())
        File(directory, "taken.png").mkdirs()
        val result = ops.execute(EditorOperation.WriteBytes("taken.png", byteArrayOf(1)))
        assertFalse(result.getBoolean("success"))
        assertTrue(File(directory, "taken.png").isDirectory)
    }

    @Test fun `paths outside the server folder are refused`() {
        val ops = EditorFileOps(plugin())
        val result = ops.execute(EditorOperation.WriteBytes("../escape.png", byteArrayOf(1)))
        assertFalse(result.getBoolean("success"))
        assertFalse(File(directory.parentFile, "escape.png").exists())
    }

    @Test fun `untrusted image saves are staged, shown back to the author and leave the disk alone`() {
        val owner = plugin()
        val audit = EditorAuditManager(owner)
        val original = png(4, 4) { _, _ -> 0xFF00FF00.toInt() }
        val edited = png(4, 4) { x, _ -> if (x == 0) 0xFFFF0000.toInt() else 0xFF00FF00.toInt() }
        File(directory, "grass.png").writeBytes(original)

        val response = audit.submit("token-1", EditorOperation.WriteBytes("grass.png", edited))
        assertTrue(response.getBoolean("staged"), response.toString())
        assertArrayEquals(original, File(directory, "grass.png").readBytes(), "nothing is written before approval")
        assertArrayEquals(edited, audit.stagedBytes("token-1", "grass.png"))
        assertNull(audit.stagedBytes("token-2", "grass.png"), "other sessions do not see it")

        val unchanged = audit.submit("token-1", EditorOperation.WriteBytes("grass.png", original))
        assertTrue(unchanged.optBoolean("unchanged"), "saving the bytes already on disk is a no-op")
        assertEquals(0, audit.stagedCount("token-1"), "reverting also cancels the earlier pending save")
    }
}
