package codes.castled.ServerManager.plugins

import codes.castled.ServerManager.ServerManager
import org.bukkit.Bukkit

/** A plugin callback during unload must not start another operation against a half-mutated registry. */
class LifecycleLock(private val plugin: ServerManager) {
    private var busy = false

    fun <T> runExclusive(action: () -> T): T {
        check(!plugin.regionMode && Bukkit.isPrimaryThread()) { "Lifecycle changes require a classic server thread" }
        check(!busy) { "A plugin lifecycle change is already running" }
        busy = true
        return try {
            action()
        } finally {
            busy = false
        }
    }
}
