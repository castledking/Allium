package codes.castled.ServerManager.editor

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.FileManager
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.nio.file.Path

class FileListingPathsTest {
    @TempDir lateinit var serverRoot: File

    private fun files(): FileManager {
        val plugin = mock(ServerManager::class.java)
        val dataFolder = File(serverRoot, "plugins/ServerManager")
        val relative = Path.of("").toAbsolutePath().relativize(dataFolder.toPath()).toFile()
        `when`(plugin.dataFolder).thenReturn(relative)
        `when`(plugin.config).thenReturn(org.bukkit.configuration.file.YamlConfiguration())
        return FileManager(plugin).apply { load() }
    }

    @Test fun `listing a canonical GUI folder works with a relative plugin data folder`() {
        File(serverRoot, "plugins/Allium/config.yml").apply { parentFile.mkdirs(); writeText("enabled: true\n") }
        val files = files()
        // The GUI resolves its target to an absolute/canonical File before
        // listing. The old FileManager then relativized against a relative root.
        val plugins = EditorPaths.resolve(files.baseDirectory, "")!!
        val rootEntries = assertDoesNotThrow<List<FileManager.FileEntry>> { files.listFiles(plugins) }
        assertEquals(listOf("Allium"), rootEntries.map { it.path })
        assertTrue(rootEntries.single().isDirectory)
        val folder = EditorPaths.resolve(files.baseDirectory, "Allium")!!
        val entries = assertDoesNotThrow<List<FileManager.FileEntry>> { files.listFiles(folder) }
        assertEquals(listOf("Allium/config.yml"), entries.map { it.path })
        assertTrue(entries.single().canEdit)
    }

    @Test fun `relative and absolute listing inputs produce the same plugin-relative paths`() {
        val directory = File(serverRoot, "plugins/Skript/scripts").apply { mkdirs() }
        File(directory, "example.sk").writeText("on load:\n")
        val relative = Path.of("").toAbsolutePath().relativize(directory.toPath()).toFile()
        val files = files()
        assertEquals(listOf("Skript/scripts/example.sk"), files.listFiles(relative).map { it.path })
        assertEquals(files.listFiles(relative), files.listFiles(directory))
        assertTrue(files.baseDirectory.isAbsolute, "the plugin root is normalized when loaded")
    }
}
