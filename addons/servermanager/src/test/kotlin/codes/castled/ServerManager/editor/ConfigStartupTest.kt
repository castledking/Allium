package codes.castled.ServerManager.editor

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.ConfigManager
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.nio.file.Path
import java.util.Base64

class ConfigStartupTest {
    @TempDir lateinit var root: File

    @Test fun `branding loads when Paper supplies a relative plugins data folder`() {
        val plugin = mock(ServerManager::class.java)
        val config = YamlConfiguration().apply {
            set("editor.server-name", "Relative Path Server")
            set("editor.icon", "")
        }
        // This exact relative path caused the enable-time NPE: its parent is
        // "plugins", and that relative File has no parent of its own.
        `when`(plugin.dataFolder).thenReturn(File("plugins/ServerManager"))
        `when`(plugin.config).thenReturn(config)
        val manager = ConfigManager(plugin)

        assertDoesNotThrow { manager.load() }
        assertEquals(EditorBranding("Relative Path Server"), manager.editorBranding)
    }

    @Test fun `relative and absolute plugin folders load the icon from the same server root`() {
        val bytes = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aOxkAAAAASUVORK5CYII=")
        File(root, "server-icon.png").writeBytes(bytes)
        val absolute = File(root, "plugins/ServerManager").absoluteFile
        val relative = Path.of("").toAbsolutePath().relativize(absolute.toPath()).toFile()
        for (folder in listOf(relative, absolute)) {
            val plugin = mock(ServerManager::class.java)
            `when`(plugin.dataFolder).thenReturn(folder)
            `when`(plugin.config).thenReturn(YamlConfiguration())
            val manager = ConfigManager(plugin)
            manager.load()
            assertEquals("YourServerName", manager.editorBranding.name)
            assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(bytes), manager.editorBranding.icon)
        }
    }

    @Test fun `startup does not try to re-save existing default resources`() {
        val resources = listOf("config.yml", "locations.yml", "messages.yml", "gui.yml", "plugins.yml")
        resources.forEach { File(root, it).writeText("existing configuration") }
        val plugin = mock(ServerManager::class.java)
        `when`(plugin.dataFolder).thenReturn(root)
        doCallRealMethod().`when`(plugin).onLoad()

        plugin.onLoad()

        verify(plugin, never()).saveResource(anyString(), eq(false))
        assertTrue(File(root, "icon").isDirectory, "the plugin-local icon folder is available after startup")
        resources.forEach { assertEquals("existing configuration", File(root, it).readText()) }
    }

    @Test fun `configuration selects a plugin-local icon for relative and absolute data folders`() {
        val bytes = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aOxkAAAAASUVORK5CYII=")
        val absolute = File(root, "plugins/ServerManager").absoluteFile
        File(absolute, "icon/custom.png").apply { parentFile.mkdirs(); writeBytes(bytes) }
        val relative = Path.of("").toAbsolutePath().relativize(absolute.toPath()).toFile()
        for (folder in listOf(relative, absolute)) {
            val plugin = mock(ServerManager::class.java)
            `when`(plugin.dataFolder).thenReturn(folder)
            `when`(plugin.config).thenReturn(YamlConfiguration().apply { set("editor.icon", "icon/custom.png") })
            val manager = ConfigManager(plugin)
            manager.load()
            assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(bytes), manager.editorBranding.icon)
        }
    }

    @Test fun `missing default resources are created only once`() {
        File(root, "config.yml").writeText("custom config")
        val plugin = mock(ServerManager::class.java)
        `when`(plugin.dataFolder).thenReturn(root)
        doCallRealMethod().`when`(plugin).onLoad()
        doAnswer { invocation ->
            File(root, invocation.getArgument<String>(0)).writeText("resource default")
            null
        }.`when`(plugin).saveResource(anyString(), eq(false))

        plugin.onLoad()
        plugin.onLoad()

        verify(plugin, times(4)).saveResource(anyString(), eq(false))
        assertEquals("custom config", File(root, "config.yml").readText())
    }
}
