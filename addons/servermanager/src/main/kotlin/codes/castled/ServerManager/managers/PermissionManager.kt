package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import org.bukkit.Bukkit
import org.bukkit.configuration.file.FileConfiguration
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class PermissionManager(private val plugin: ServerManager) {

    private val permissionsFile = File(plugin.dataFolder, "permissions.yml")
    private val config = YamlConfiguration().apply {
        // Dots are literal characters in file names. Older Bukkit saves nested dotted file names.
        options().pathSeparator('\u001f')
        if (permissionsFile.isFile) load(permissionsFile)
    }
    private val playerPermissions = ConcurrentHashMap<UUID, LinkedHashMap<String, PermissionEntry>>()

    init {
        if (!permissionsFile.exists()) {
            try {
                permissionsFile.createNewFile()
            } catch (e: Exception) {
                plugin.logger.severe("Could not create permissions.yml: ${e.message}")
            }
        }
        loadPermissions()
    }

    private fun loadPermissions() {
        config.getKeys(false).forEach { uuidStr ->
            try {
                val uuid = UUID.fromString(uuidStr)
                val section = config.getConfigurationSection(uuidStr)
                val perms = LinkedHashMap<String, PermissionEntry>()
                fun read(parent: org.bukkit.configuration.ConfigurationSection, prefix: String) {
                    for (key in parent.getKeys(false)) {
                        val it = parent.getConfigurationSection(key) ?: continue
                        val path = prefix + key
                        if (!it.isString("permission")) {
                            read(it, "$path.")
                            continue
                        }
                        val entry = PermissionEntry(
                            path = path,
                            permission = it.getString("permission") ?: "*",
                            canEdit = it.getBoolean("edit", false),
                            grantedAt = it.getLong("grantedAt", System.currentTimeMillis()),
                            grantedBy = it.getString("grantedBy")?.let { UUID.fromString(it) }
                        )
                        perms[path] = entry
                    }
                }
                if (section != null) read(section, "")
                playerPermissions[uuid] = perms
            } catch (e: Exception) {
                plugin.logger.warning("Failed to load permissions for $uuidStr: ${e.message}")
            }
        }
    }

    @Synchronized
    fun savePermissions() {
        playerPermissions.forEach { (uuid, perms) ->
            val uuidStr = uuid.toString()
            config.set(uuidStr, null)
            val parent = config.createSection(uuidStr)
            perms.forEach { (path, entry) ->
                val node = parent.createSection(path)
                node.set("permission", entry.permission)
                node.set("edit", entry.canEdit)
                node.set("grantedAt", entry.grantedAt)
                node.set("grantedBy", entry.grantedBy?.toString())
            }
        }
        try {
            config.save(permissionsFile)
        } catch (e: Exception) {
            plugin.logger.severe("Could not save permissions.yml: ${e.message}")
        }
    }

    @Synchronized
    fun reload() {
        config.load(permissionsFile)
        playerPermissions.clear()
        loadPermissions()
    }

    @Synchronized
    fun load() {
        reload()
    }

    @Synchronized
    fun getPlayerPermissions(uuid: UUID): LinkedHashMap<String, PermissionEntry> {
        return LinkedHashMap(playerPermissions[uuid] ?: emptyMap())
    }

    @Synchronized
    fun hasAccess(uuid: UUID, path: String): Boolean {
        val perms = getPlayerPermissions(uuid)
        return perms.keys.any { it == "*" || path == it || path.startsWith("$it/") }
    }

    @Synchronized
    fun canEdit(uuid: UUID, path: String): Boolean {
        val perms = getPlayerPermissions(uuid)
        return perms.entries
            .filter { it.key == "*" || path == it.key || path.startsWith(it.key + "/") }
            .any { it.value.canEdit }
    }

    @Synchronized
    fun grantAccess(uuid: UUID, path: String, permission: String = "*", canEdit: Boolean = false, grantedBy: UUID? = null) {
        val perms = playerPermissions.getOrPut(uuid) { LinkedHashMap() }
        perms[path] = PermissionEntry(
            path = path,
            permission = permission,
            canEdit = canEdit,
            grantedAt = System.currentTimeMillis(),
            grantedBy = grantedBy
        )
        savePermissions()
    }

    @Synchronized
    fun revokeAccess(uuid: UUID, path: String) {
        playerPermissions[uuid]?.remove(path)
        config.set(uuid.toString(), null)
        savePermissions()
    }

    @Synchronized
    fun grantFullAccess(uuid: UUID, grantedBy: UUID? = null) {
        grantAccess(uuid, "*", "*", true, grantedBy)
    }

    @Synchronized
    fun revokeAllAccess(uuid: UUID) {
        playerPermissions.remove(uuid)
        config.set(uuid.toString(), null)
        savePermissions()
    }

    data class PermissionEntry(
        val path: String,
        val permission: String,
        val canEdit: Boolean,
        val grantedAt: Long,
        val grantedBy: UUID?
    )
}