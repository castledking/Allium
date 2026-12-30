package codes.castled.ServerManager.editor

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

class EditorPathsTest {
    @TempDir lateinit var root: File
    @Test fun `completion stops at each folder until a slash is supplied`() {
        File(root, "Allium/harvest/crops").mkdirs()
        File(root, "Skript/scripts").mkdirs()
        File(root, "Allium.jar").writeText("not a folder")
        assertEquals(listOf("Allium", "Skript"), EditorPaths.completeDirectories(root, ""))
        assertEquals(listOf("Allium"), EditorPaths.completeDirectories(root, "all"))
        assertEquals(listOf("Allium"), EditorPaths.completeDirectories(root, "Allium"))
        assertEquals(listOf("Allium/harvest"), EditorPaths.completeDirectories(root, "Allium/"))
        assertEquals(listOf("Allium/harvest"), EditorPaths.completeDirectories(root, "Allium/h"))
        assertEquals(listOf("Allium/harvest/crops"), EditorPaths.completeDirectories(root, "Allium/harvest/"))
    }
    @Test fun `traversal absolute paths and links outside the root are rejected`() {
        assertNull(EditorPaths.resolve(root, "../outside"))
        assertNull(EditorPaths.resolve(root, "/etc"))
        assertTrue(EditorPaths.completeDirectories(root, "../").isEmpty())
        val outside = Files.createTempDirectory("editor-outside-")
        try {
            Files.createSymbolicLink(File(root, "escape").toPath(), outside)
            assertNull(EditorPaths.resolve(root, "escape"))
            assertFalse(EditorPaths.completeDirectories(root, "").contains("escape"))
        } finally { Files.deleteIfExists(outside) }
    }
}
