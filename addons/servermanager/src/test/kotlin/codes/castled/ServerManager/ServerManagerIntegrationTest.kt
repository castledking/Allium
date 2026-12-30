package codes.castled.ServerManager

import codes.castled.ServerManager.managers.FileManager
import codes.castled.ServerManager.managers.PermissionManager
import codes.castled.ServerManager.web.ConsoleLog
import codes.castled.ServerManager.web.PanelSettings
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.md_5.bungee.chat.ComponentSerializer
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.nio.file.Files
import java.util.UUID

class ServerManagerIntegrationTest {
    @TempDir lateinit var root: File
    private val data get() = root.resolve("plugins/Allium/addons/ServerManager").apply { mkdirs() }

    @Test fun importsOnlySettingsAndKeepsOriginalsAndLocalChanges() {
        val standalone = root.resolve("plugins/ServerManager").apply { mkdirs() }
        val preview = data.parentFile.resolve("AlliumServerManager").apply { mkdirs() }
        standalone.resolve("icon").mkdir()
        standalone.resolve("icon/server.png").writeText("icon")
        standalone.resolve("config.yml").writeText("standalone")
        standalone.resolve("permissions.yml").writeText("staff")
        standalone.resolve("license.yml").writeText("private")
        preview.resolve("watches.yml").writeText("watch")
        Files.createSymbolicLink(standalone.resolve("favorites.yml").toPath(), standalone.resolve("license.yml").toPath())
        data.resolve("config.yml").writeText("current")
        repeat(2) { importSettings(data) }
        assertEquals("current", data.resolve("config.yml").readText())
        assertEquals("standalone", standalone.resolve("config.yml").readText())
        assertEquals("staff", data.resolve("permissions.yml").readText())
        assertEquals("watch", data.resolve("watches.yml").readText())
        assertEquals("icon", data.resolve("icon/server.png").readText())
        assertFalse(data.resolve("favorites.yml").exists())
        assertFalse(data.resolve("license.yml").exists())
    }

    @Test fun legacyInstallationGetsPanelDefaultsWithoutCopyingCredentials() {
        val legacy = root.resolve("plugins/ServerManager/config.yml")
        legacy.parentFile.mkdirs()
        legacy.writeText("license:\n  key: example-secret\neditor:\n  server-name: Example\n")
        importSettings(data) { requireNotNull(javaClass.getResourceAsStream("/config.yml")).bufferedReader().use { it.readText() } }
        val config = YamlConfiguration().apply { load(data.resolve("config.yml")) }
        assertEquals("Example", config.getString("editor.server-name"))
        assertTrue(config.isBoolean("plugin-manager.lifecycle-enabled"))
        assertEquals(8787, config.getInt("panel.port"))
        assertFalse(config.contains("license"))
        assertTrue(legacy.readText().contains("example-secret"))
    }

    @Test fun browserRootIsIndependentOfTheAddonFolder() {
        val plugin = mock(ServerManager::class.java)
        val config = YamlConfiguration()
        `when`(plugin.dataFolder).thenReturn(data)
        `when`(plugin.config).thenReturn(config)
        val files = FileManager(plugin)
        files.load()
        assertEquals(root.resolve("plugins"), files.baseDirectory)
        config.set("panel.root", "server")
        config.set("supportedExtensions", listOf(".TOML", "sk"))
        files.reloadExtensions()
        assertTrue(files.isSupportedExtension("Example.toml"))
        assertFalse(files.isSupportedExtension("server.yml"))
        assertEquals(root.resolve("plugins"), files.baseDirectory)
        files.load()
        assertEquals(root, files.baseDirectory)
        assertEquals(root.resolve("plugins"), files.pluginsDirectory)
    }

    @Test fun literalDotsAndDirectoryGrantsSurviveRestartWithoutPrefixLeakage() {
        val plugin = mock(ServerManager::class.java)
        `when`(plugin.dataFolder).thenReturn(data)
        val uuid = UUID.randomUUID()
        data.resolve("permissions.yml").writeText("$uuid:\n  Legacy/config:\n    yml:\n      permission: view\n")
        val permissions = PermissionManager(plugin)
        assertTrue(permissions.hasAccess(uuid, "Legacy/config.yml"))
        permissions.grantAccess(uuid, "Example.file/config.yml", "edit", true)
        permissions.grantAccess(uuid, "Read", "view", false)
        val restarted = PermissionManager(plugin)
        assertTrue(restarted.canEdit(uuid, "Example.file/config.yml"))
        assertFalse(restarted.hasAccess(uuid, "Example.file/config.yml.bak"))
        assertTrue(restarted.hasAccess(uuid, "Read/plugin.yml"))
        assertFalse(restarted.canEdit(uuid, "Read/plugin.yml"))
        assertFalse(restarted.hasAccess(uuid, "ReadOther/plugin.yml"))
        restarted.revokeAllAccess(uuid)
        assertFalse(PermissionManager(plugin).hasAccess(uuid, "Read/plugin.yml"))
    }

    @Test fun invalidPanelOptionsAreRejected() {
        fun settings(key: String, value: Any) = PanelSettings.parse(YamlConfiguration().apply { set("panel.$key", value) })
        assertEquals("http://127.0.0.1:8787", PanelSettings.parse(YamlConfiguration()).origin)
        assertEquals("https://sm.example.org", settings("public-url", "https://SM.example.org:443/").origin)
        for ((key, value) in listOf("port" to 0, "port" to "abc", "session-minutes" to 481,
            "console-commands" to "nope", "enabled" to 1, "root" to "../", "public-url" to "http://panel",
            "public-url" to "https://sm:0", "public-url" to "https://user@sm", "public-url" to "https://sm/path")) {
            assertThrows(IllegalArgumentException::class.java) { settings(key, value) }
        }
    }

    @Test fun logTailFollowsAppendsAndRotationAndDoesNotReturnLoginLinks() {
        val file = root.resolve("latest.log")
        val tail = ConsoleLog(file.toPath())
        file.writeText("first\r\npart")
        val page = tail.read(0)
        assertEquals(1, page.getJSONArray("lines").length())
        file.appendText("ial\nhttp://127.0.0.1/#" + "f".repeat(64) + "\npassword = hidden-value\n")
        val more = tail.read(page.getLong("last"))
        assertEquals("partial", more.getJSONArray("lines").getJSONObject(0).getString("text"))
        assertFalse(more.toString().contains("/#"))
        assertFalse(more.toString().contains("hidden-value"))
        assertTrue(file.renameTo(root.resolve("previous.log")))
        file.writeText("rotated\n")
        assertEquals("rotated", tail.read(more.getLong("last")).getJSONArray("lines").getJSONObject(0).getString("text"))
        file.appendText("line\n".repeat(600))
        assertEquals(500, tail.read(0).getJSONArray("lines").length())
    }

    @Test fun spigotChatParserKeepsOpenUrlAndRunCommandActions() {
        for (event in listOf(ClickEvent.openUrl("http://127.0.0.1:8787/#link"), ClickEvent.runCommand("/sm active"))) {
            val json = chatSerializer.serialize(Component.text("Open").clickEvent(event))
            assertEquals(event.value(), ComponentSerializer.parse(json).single().clickEvent.value)
        }
    }
}
