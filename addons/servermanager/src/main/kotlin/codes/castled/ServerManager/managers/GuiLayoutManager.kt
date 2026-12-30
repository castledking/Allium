package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File

class GuiLayoutManager(private val plugin: ServerManager) {

    private val layoutsFile = File(plugin.dataFolder, "gui_layouts.yml")
    private var config = YamlConfiguration()

    fun reload() {
        config = YamlConfiguration.loadConfiguration(if (layoutsFile.isFile) layoutsFile else File(plugin.dataFolder, "gui.yml"))
    }

    fun load() {
        reload()
    }

    fun getLayout(id: String): YamlConfiguration? {
        return config.getConfigurationSection(id)?.let { section ->
            val layoutConfig = YamlConfiguration()
            section.getKeys(true).forEach { key ->
                layoutConfig.set(key, section.get(key))
            }
            layoutConfig
        }
    }

    fun saveLayout(id: String, layoutConfig: YamlConfiguration) {
        layoutConfig.getKeys(true).forEach { key ->
            config.set("$id.$key", layoutConfig.get(key))
        }
        try {
            config.save(layoutsFile)
        } catch (e: Exception) {
            plugin.logger.severe("Could not save layout $id: ${e.message}")
        }
    }
}