package codes.castled.ServerManager.plugins

import codes.castled.ServerManager.ServerManager
import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin

/** Never sleep on the tick thread or interrupt a worker just because it ran a shared callback. */
class ThreadDrain(private val plugin: ServerManager) {

    data class Report(val found: Int, val interrupted: Int, val names: List<String>)

    fun drain(loader: ClassLoader): Report {
        val owned = Thread.getAllStackTraces().keys.filter {
            it !== Thread.currentThread() && it.isAlive && it.contextClassLoader === loader
        }
        owned.forEach { it.interrupt() }
        val names = owned.map { it.name }
        if (names.isNotEmpty()) {
            plugin.logger.warning("Requested interruption of ${names.size} plugin thread(s). " +
                "Check that they stop before continuing to use this plugin.")
        }
        return Report(owned.size, names.size, names)
    }

    fun cancelTasks(target: Plugin) {
        Bukkit.getScheduler().cancelTasks(target)
    }
}
