package codes.castled.ServerManager.editor

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.InGameSave.Backup
import codes.castled.ServerManager.managers.FileManager
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.nio.file.Files

class InGameSaveTest {
    @TempDir lateinit var root: File
    private fun ops(): EditorFileOps {
        val plugin = mock(ServerManager::class.java)
        val files = mock(FileManager::class.java)
        `when`(plugin.fileManager).thenReturn(files)
        `when`(files.baseDirectory).thenReturn(root)
        return EditorFileOps(plugin)
    }

    @Test fun backupOrderSelectsTheCorrectRevision() {
        val file = File(root, "motd.txt")
        val ops = ops()
        file.writeText("before\n")
        assertNull(InGameSave(file.name, "before\n", "new\n", Backup.BEFORE).commit(ops))
        assertEquals("new\n", file.readText())
        assertNull(InGameSave(file.name, "new\n", "final\n", Backup.AFTER).commit(ops))
        assertEquals("final\n", file.readText())
        assertEquals(listOf("before\n", "final\n"), root.listFiles()!!.filter { it.extension == "bak" }.map { it.readText() }.sorted())
        assertNull(InGameSave(file.name, "final\n", "other\n", Backup.NONE).commit(ops))
        assertEquals(3, root.listFiles()!!.size)
    }

    @Test fun staleAndLinkedTargetsCannotCreateBackupsOrBeReplaced() {
        val file = File(root, "example.txt").apply { writeText("changed") }
        val link = File(root, "linked.txt")
        Files.createSymbolicLink(link.toPath(), file.toPath())
        val ops = ops()
        for (mode in Backup.entries) {
            assertThrows(IllegalArgumentException::class.java) { InGameSave(file.name, "stale", "replacement", mode).commit(ops) }
            assertThrows(IllegalStateException::class.java) { InGameSave(link.name, "changed", "replacement", mode).commit(ops) }
        }
        assertEquals("changed", file.readText())
        assertEquals(2, root.listFiles()!!.size)
    }
}
