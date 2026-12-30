package codes.castled.ServerManager.plugins.world

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.plugins.isProtectedPlugin
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.server.PluginEnableEvent
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.nio.file.Files
import java.util.Locale

/** Parse off the event path. The fork copies the resulting strings before publication. */
internal class WorldRules private constructor(private val file: YamlConfiguration) {
    companion object {
        fun read(text: String): WorldRules {
            val config = YamlConfiguration()
            // Periods can be part of a plugin's name.
            config.options().pathSeparator('/')
            config.loadFromString(text)
            return WorldRules(config)
        }
    }

    internal data class Snapshot(val enabled: Boolean, val blacklist: Boolean,
                                 val async: Boolean, val unknown: Boolean,
                                 val table: Map<String, List<String>>, val lobby: List<String>)

    private val worlds = requireNotNull(file.getConfigurationSection("worlds")) { "Expected worlds section" }

    private fun entries(key: String): Map<String, List<String>> {
        // Older ServerManager files use [] for an empty table.
        if (!worlds.contains(key) || worlds.getList(key)?.isEmpty() == true) return emptyMap()
        val section = requireNotNull(worlds.getConfigurationSection(key)) { "Expected $key section" }
        return section.getKeys(false).associateWith { name ->
            val list = requireNotNull(section.getList(name)) { "Expected world list for $name" }
            list.map { require(it is String); it.trim() }.filter { it.isNotEmpty() }
        }
    }

    fun set(name: String, value: String) {
        require(name.matches(Regex("[A-Za-z0-9_.-]+"))) { "Invalid plugin name" }
        val previous = entries("plugins").keys.singleOrNull { it.equals(name, true) }
        worlds.set("plugins/${previous ?: name}", value.trim().split(Regex("\\s+")).filter { it.isNotEmpty() })
    }

    fun text(): String = file.saveToString()

    fun snapshot(): Snapshot {
        fun flag(key: String): Boolean {
            require(!worlds.contains(key) || worlds.isBoolean(key)) { "Expected boolean for $key" }
            return worlds.getBoolean(key, key != "enabled")
        }
        fun deny(key: String): Boolean = when (worlds.getString(key, "allow")!!.lowercase(Locale.ROOT)) {
            "allow" -> false
            "deny" -> true
            else -> throw IllegalArgumentException("Expected allow or deny for $key")
        }

        val groups = entries("groups")
        val table = LinkedHashMap<String, List<String>>()
        val seen = HashSet<String>()
        val cache = HashMap<String, Set<String>>()
        val stack = HashSet<String>()
        fun expand(items: List<String>): Set<String> {
            val result = LinkedHashSet<String>()
            for (item in items) {
                if (item.startsWith("g:")) {
                    val name = item.substring(2)
                    require(stack.size < 32 && stack.add(name)) { "Cyclic or excessively nested world group" }
                    val nested = cache.getOrPut(name) {
                        expand(requireNotNull(groups[name]) { "Unknown world group $name" })
                    }
                    stack.remove(name)
                    require(nested.isNotEmpty()) { "Empty world group $name" }
                    result.addAll(nested)
                } else {
                    require(item != ":ignore" && ('*' !in item ||
                        (item.count { it == '*' } == 1 && (item.startsWith('*') || item.endsWith('*'))))) {
                        "Invalid world pattern"
                    }
                    result.add(item)
                }
            }
            return result
        }

        for ((name, list) in entries("plugins")) {
            val key = name.lowercase(Locale.ROOT)
            require(seen.add(key)) { "Conflicting rules for $name" }
            if (list.isEmpty() || ":ignore" in list) continue
            require(!isProtectedPlugin(key)) { "Cannot route ServerManager or Allium" }
            table[key] = expand(list).toList()
        }
        val enabled = flag("enabled")
        return Snapshot(enabled, flag("blacklist"), deny("async-policy"), deny("no-world-policy"),
            if (enabled) table else emptyMap(), groups["lobby"].orEmpty())
    }
}

/** Sugarcane publishes immutable policy data. Only classic servers use listener wrappers. */
class WorldGate(private val plugin: ServerManager) : Listener {
    @Volatile internal var current: WorldRules.Snapshot? = null
        private set
    @Volatile private var status: String? = null
    private var classic = false
    private var wrapped = 0

    private val prepare by lazy {
        Class.forName("io.papermc.paper.sugarcane.compat.WorldRouting").getMethod(
            "prepare", Plugin::class.java, Map::class.java, Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
    }

    fun load() {
        classic = !plugin.regionMode
        reload()
    }

    fun reload(): Boolean = try {
        commit(null, null)
        reapply()
        true
    } catch (error: Exception) {
        report(error)
        false
    }

    fun reapply(): Int {
        if (!classic) return current?.table?.size ?: 0
        if (wrapped > 0 || !current?.table.isNullOrEmpty()) wrapped = applyClassic()
        return wrapped
    }

    fun shutdown() {
        current = null
        reapply()
        // Sugarcane closes its router when the provider's enable session ends.
    }

    /** This is the only call into the fork. An absent or mismatched pin must never trigger the classic fallback. */
    private fun nativePolicy(snapshot: WorldRules.Snapshot): Runnable {
        try {
            return prepare.invoke(null, plugin, snapshot.table, snapshot.blacklist, snapshot.async,
                snapshot.unknown) as Runnable
        } catch (error: ReflectiveOperationException) {
            throw IllegalStateException("Check Sugarcane's bridge.world-router=${plugin.name}:<jar fingerprint> " +
                "for this native build.", error)
        } catch (error: LinkageError) {
            throw IllegalStateException("The installed Sugarcane world router is incompatible.", error)
        }
    }

    private fun commit(name: String?, worlds: String?): String {
        val io = plugin.editorAuditManager.fileOps()
        synchronized(io) {
            val path = plugin.dataFolder.resolve("plugins.yml").toPath()
            require(!Files.isSymbolicLink(path) && Files.isRegularFile(path)) { "Missing or linked plugins.yml" }
            val old = Files.readString(path)
            val rules = WorldRules.read(old)
            if (name != null) rules.set(name, requireNotNull(worlds))
            val snapshot = rules.snapshot()
            val publish = if (classic || (!snapshot.enabled && current?.enabled != true)) null else nativePolicy(snapshot)
            if (name != null) {
                check(Files.readString(path) == old) { "World configuration changed while editing" }
                check(io.atomicWriteText(path.toFile(), rules.text())) { "Unable to save plugins.yml" }
            }
            try {
                publish?.run()
            } catch (e: Exception) {
                if (name != null && !io.atomicWriteText(path.toFile(), old))
                    plugin.logger.severe("World routing commit failed and plugins.yml needs manual recovery")
                throw e
            }
            current = snapshot
            status = null
            return when {
                !snapshot.enabled -> "World routing is disabled. Set worlds.enabled in plugins.yml and reload it."
                name == null -> "World routing reapplied (${snapshot.table.size} plugins)."
                else -> "Updated world policy for $name."
            }
        }
    }

    private fun report(error: Exception): String {
        val detail = when (error) {
            is IllegalArgumentException, is IllegalStateException -> error.message
            else -> error.javaClass.simpleName
        }
        status = "World routing error. Check plugins.yml. $detail"
        plugin.logger.warning(status)
        return "§c$status"
    }

    fun update(sender: CommandSender, name: String? = null, worlds: String? = null) {
        if (sender !is Player && sender !is ConsoleCommandSender) {
            sender.sendMessage("§cOnly players and the server console can change world routing.")
            return
        }
        val actor = sender.name
        fun respond(message: String) {
            if (sender is Player) plugin.tasks.owner(sender, Runnable { sender.sendMessage(message) })
            else plugin.tasks.global { sender.sendMessage(message) }
        }
        plugin.tasks.file {
            try {
                val message = commit(name, worlds)
                plugin.tasks.global {
                    try {
                        reapply()
                        plugin.connection.alert("$actor updated world routing${name?.let { " for $it" }.orEmpty()}.")
                        respond("§a$message")
                    } catch (error: Exception) {
                        respond(report(error))
                    }
                }
            } catch (error: Exception) {
                respond(report(error))
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onEnable(event: PluginEnableEvent) {
        if (classic && event.plugin !== plugin && current?.table?.containsKey(event.plugin.name.lowercase()) == true)
            reapply()
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onCommand(event: PlayerCommandPreprocessEvent) {
        if (!classic) return
        val snapshot = current ?: return
        if (snapshot.table.isEmpty()) return
        val label = event.message.removePrefix("/").substringBefore(' ').lowercase()
        val owner = commandOwner(label) ?: return
        if (snapshot.blocks(owner.name.lowercase(), event.player.world.name)) event.isCancelled = true
    }

    fun gateStatus(): List<String> {
        val active = current
        return buildList {
            status?.let { add(it) }
            if (active == null) {
                add("Per-world gate unavailable")
                return@buildList
            }
            val mode = if (classic) "Bukkit, $wrapped listeners" else "Sugarcane"
            add("Per-world gate: ${if (active.enabled) "enabled" else "disabled"} (${active.table.size} plugins, $mode)")
            if (active.lobby.isNotEmpty()) add("  groups.lobby: ${active.lobby.joinToString(", ")}")
            add("  blacklist: ${active.blacklist}")
            add("  async-policy: ${if (active.async) "deny" else "allow"}")
            add("  no-world-policy: ${if (active.unknown) "deny" else "allow"}")
        }
    }
}
