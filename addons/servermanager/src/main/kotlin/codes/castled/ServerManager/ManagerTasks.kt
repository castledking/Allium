package codes.castled.ServerManager

import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.plugin.IllegalPluginAccessException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** Never issue an inventory operation or read a permission on a foreign player. */
internal class ManagerTasks(private val plugin: ServerManager) {
    @Volatile private var closing = false
    private val files = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(128), java.util.concurrent.ThreadFactory { work ->
        Thread(work, "ServerManager editor I/O").apply { isDaemon = true }
    })

    fun global(action: Runnable) {
        if (!closing && plugin.isEnabled) plugin.connection.scheduler().runOnServer {
            if (!closing && plugin.isEnabled) action.run()
        }
    }

    fun owner(player: Player, action: Runnable, delay: Long = 1L) {
        if (closing || !plugin.isEnabled) return
        try {
            plugin.connection.runForEntity(player, Runnable {
                if (!closing && plugin.isEnabled && player.isOnline && Bukkit.getPlayer(player.uniqueId) === player) {
                    check(plugin.connection.ownsEntity(player)) { "Editor callback outside the player region" }
                    action.run()
                }
            }, null, delay * 50L)
        } catch (ex: IllegalPluginAccessException) {
            if (!closing && plugin.isEnabled) throw ex
        }
    }

    // Serialize file reads, baseline checks and commits without blocking either player region.
    fun file(action: Runnable) {
        try {
            files.execute {
                try {
                    action.run()
                } catch (ex: Exception) {
                    plugin.logger.log(java.util.logging.Level.SEVERE, "Editor file operation failed", ex)
                }
            }
        } catch (ex: RejectedExecutionException) {
            if (!closing) throw ex
            plugin.logger.warning("Editor operation declined during shutdown")
        }
    }

    fun close() {
        closing = true
        files.shutdown()
        try {
            if (!files.awaitTermination(10, TimeUnit.SECONDS))
                plugin.logger.severe("Pending editor file operations did not finish before shutdown")
        } catch (ex: InterruptedException) {
            Thread.currentThread().interrupt()
            plugin.logger.severe("Interrupted while waiting for editor writes")
        }
    }
}
