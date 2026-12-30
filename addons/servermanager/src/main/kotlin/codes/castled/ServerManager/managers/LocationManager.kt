package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.util.*

class LocationManager(private val plugin: ServerManager) {

    private val locationsFile = File(plugin.dataFolder, "locations.yml")
    private val config: YamlConfiguration = YamlConfiguration.loadConfiguration(locationsFile)
    private val locations = mutableMapOf<String, String>()

    init {
        if (!locationsFile.exists()) {
            try {
                locationsFile.createNewFile()
                saveDefaultLocations()
            } catch (e: Exception) {
                plugin.logger.severe("Could not create locations.yml: ${e.message}")
            }
        }
        loadLocations()
    }

    private fun saveDefaultLocations() {
        config.set("locations", mutableMapOf<String, String>())
        config.save(locationsFile)
    }

    @Synchronized
    fun loadLocations() {
        locations.clear()
        val section = config.getConfigurationSection("locations")
        section?.getKeys(false)?.forEach { key ->
            val path = section.getString(key)
            if (path != null && path.isNotBlank()) {
                locations[key.lowercase()] = path
            }
        }
    }

    @Synchronized
    fun reload() {
        config.load(locationsFile)
        loadLocations()
    }

    @Synchronized
    fun load() {
        reload()
    }

    @Synchronized
    fun getLocation(name: String): String? {
        return locations[name.lowercase()]
    }

    @Synchronized
    fun getAllLocations(): Map<String, String> {
        return locations.toMap()
    }

    @Synchronized
    fun addLocation(name: String, path: String) {
        locations[name.lowercase()] = path
        config.set("locations.${name.lowercase()}", path)
        try {
            config.save(locationsFile)
        } catch (e: Exception) {
            plugin.logger.severe("Could not save locations.yml: ${e.message}")
        }
    }

    @Synchronized
    fun removeLocation(name: String) {
        locations.remove(name.lowercase())
        config.set("locations.${name.lowercase()}", null)
        try {
            config.save(locationsFile)
        } catch (e: Exception) {
            plugin.logger.severe("Could not save locations.yml: ${e.message}")
        }
    }

    @Synchronized
    fun locationExists(name: String): Boolean {
        return locations.containsKey(name.lowercase())
    }
}