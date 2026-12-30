package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class FavoriteManager(private val plugin: ServerManager) {

    private val favoritesFile = File(plugin.dataFolder, "favorites.yml")
    private val config: YamlConfiguration = YamlConfiguration.loadConfiguration(favoritesFile)
    private val playerFavorites = ConcurrentHashMap<UUID, MutableList<String>>()

    init {
        if (!favoritesFile.exists()) {
            try {
                favoritesFile.createNewFile()
            } catch (e: Exception) {
                plugin.logger.severe("Could not create favorites.yml: ${e.message}")
            }
        }
        loadFavorites()
    }

    private fun loadFavorites() {
        config.getKeys(false).forEach { uuidStr ->
            if (uuidStr == "favorites") {
                val group = config.getConfigurationSection(uuidStr)
                val names = group?.getKeys(false)
                if (group == null || names.isNullOrEmpty() || names.any { name ->
                        val entry = group.getConfigurationSection(name)
                        entry == null || entry.getKeys(false) != setOf("file", "key") ||
                            !entry.isString("file") || !entry.isString("key") ||
                            entry.getString("file").isNullOrBlank() || entry.getString("key").isNullOrBlank()
                    }) {
                    plugin.logger.warning("Unrecognized legacy favorites section. No entries were imported.")
                } else {
                    plugin.logger.info("Preserved ${names.size} legacy setting bookmarks without assigning them to users.")
                }
                return@forEach
            }
            try {
                val uuid = UUID.fromString(uuidStr)
                val paths = config.getStringList(uuidStr) ?: emptyList()
                playerFavorites[uuid] = paths.toMutableList()
            } catch (e: Exception) {
                plugin.logger.warning("Failed to load favorites for $uuidStr: ${e.message}")
            }
        }
    }

    private fun saveFavorites() {
        playerFavorites.forEach { (uuid, paths) ->
            config.set(uuid.toString(), paths)
        }
        try {
            config.save(favoritesFile)
        } catch (e: Exception) {
            plugin.logger.severe("Could not save favorites.yml: ${e.message}")
        }
    }

    @Synchronized
    fun reload() {
        config.load(favoritesFile)
        playerFavorites.clear()
        loadFavorites()
    }

    @Synchronized
    fun load() {
        reload()
    }

    @Synchronized
    fun getFavorites(uuid: UUID): List<String> {
        return playerFavorites.getOrPut(uuid) { mutableListOf() }.toList()
    }

    @Synchronized
    fun addFavorite(uuid: UUID, path: String) {
        val favorites = playerFavorites.getOrPut(uuid) { mutableListOf() }
        if (path !in favorites) {
            favorites.add(0, path)
            if (favorites.size > 20) favorites.removeAt(favorites.lastIndex)
            saveFavorites()
        }
    }

    @Synchronized
    fun removeFavorite(uuid: UUID, path: String) {
        playerFavorites[uuid]?.remove(path)
        saveFavorites()
    }

    @Synchronized
    fun clearFavorites(uuid: UUID) {
        playerFavorites.remove(uuid)
        config.set(uuid.toString(), null)
        saveFavorites()
    }
}