package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.EditorBranding
import java.io.File

class ConfigManager(private val plugin: ServerManager) {

    @Volatile var editorBranding = EditorBranding()
        private set

    fun load() {
        val config = plugin.getConfig()
        val dataDirectory = plugin.dataFolder.toPath().toAbsolutePath().normalize()
        val serverRoot = codes.castled.ServerManager.pluginsFolder(plugin.dataFolder).parentFile
        editorBranding = EditorBranding.load(
            serverRoot,
            config.getString("editor.server-name", "YourServerName"),
            config.getString("editor.icon", "server-icon.png"),
            dataDirectory.toFile()
        )
    }

    fun reload() {
        plugin.reloadConfig()
        load()
    }
}
