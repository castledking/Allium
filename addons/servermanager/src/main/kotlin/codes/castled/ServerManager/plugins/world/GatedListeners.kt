package codes.castled.ServerManager.plugins.world

import codes.castled.ServerManager.plugins.reflect.Reflect
import org.bukkit.Bukkit
import org.bukkit.command.CommandMap
import org.bukkit.command.PluginIdentifiableCommand
import org.bukkit.entity.HumanEntity
import org.bukkit.inventory.InventoryView
import org.bukkit.event.Event
import org.bukkit.event.HandlerList
import org.bukkit.event.block.BlockEvent
import org.bukkit.event.entity.EntityEvent
import org.bukkit.event.hanging.HangingEvent
import org.bukkit.event.inventory.InventoryEvent
import org.bukkit.event.player.PlayerEvent
import org.bukkit.event.vehicle.VehicleEvent
import org.bukkit.event.weather.WeatherEvent
import org.bukkit.event.world.WorldEvent
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.RegisteredListener

// InventoryView became an interface in 1.21, so the JVM invocation instruction differs.
private val inventoryPlayer by lazy { InventoryView::class.java.getMethod("getPlayer") }

/** Classic Bukkit only. No entity/world access for asynchronous or off-thread events. */
internal fun WorldRules.Snapshot.blocks(plugin: String, event: Event): Boolean {
    if (plugin !in table) return false
    if (event.isAsynchronous || !Bukkit.isPrimaryThread()) return async
    val world = when (event) {
        is PlayerEvent -> event.player.world
        is EntityEvent -> event.entity.world
        is BlockEvent -> event.block.world
        is WorldEvent -> event.world
        is HangingEvent -> event.entity.world
        is InventoryEvent -> (inventoryPlayer.invoke(event.view) as? HumanEntity)?.world
        is VehicleEvent -> event.vehicle.world
        is WeatherEvent -> event.world
        else -> null
    } ?: return unknown
    return blocks(plugin, world.name)
}

internal fun WorldRules.Snapshot.blocks(plugin: String, world: String): Boolean {
    val patterns = table[plugin] ?: return false
    val matched = patterns.any { pattern ->
        when {
            pattern.endsWith('*') -> world.startsWith(pattern.dropLast(1), true)
            pattern.startsWith('*') -> world.endsWith(pattern.drop(1), true)
            else -> world.equals(pattern, true)
        }
    }
    return matched == blacklist
}

/**
 * Delegate dispatch to the exact registered object (including timed/custom listeners).
 * Remove the wrapper on opt-out and shutdown so it cannot retain this addon across a reload.
 */
internal class GatedListener(val original: RegisteredListener, private val gate: WorldGate) :
    RegisteredListener(original.listener, { _, _ -> }, original.priority, original.plugin, original.isIgnoringCancelled) {
    private val key = original.plugin.name.lowercase()
    override fun callEvent(event: Event) {
        if (gate.current?.blocks(key, event) != true) original.callEvent(event)
    }
}

/** Change only targeted registrations. This runs on the primary thread, never on a Folia region. */
internal fun WorldGate.applyClassic(): Int {
    check(Bukkit.isPrimaryThread())
    val active = current?.table.orEmpty()
    var count = 0
    for (list in HandlerList.getHandlerLists()) synchronized(list) {
        // register() appends within a priority. Re-register the affected suffix in the
        // original order so routing a plugin cannot reorder it relative to its peers.
        for (before in list.registeredListeners.groupBy { it.priority }.values) {
            val after = before.map { listener ->
                val enabled = listener.plugin.name.lowercase() in active
                if (enabled) count++
                when {
                    enabled && listener !is GatedListener -> GatedListener(listener, this)
                    !enabled && listener is GatedListener -> listener.original
                    else -> listener
                }
            }
            val first = before.indices.firstOrNull { before[it] !== after[it] } ?: continue
            val original = before.drop(first)
            val updates = after.drop(first)
            original.forEach(list::unregister)
            try {
                updates.forEach(list::register)
            } catch (failure: Exception) {
                updates.forEach(list::unregister)
                original.forEach(list::register)
                throw failure
            }
        }
    }
    return count
}

/** Resolve aliases and namespaces through the live command map, including custom Bukkit commands. */
internal fun commandOwner(label: String): Plugin? {
    Bukkit.getPluginCommand(label)?.let { return it.plugin }
    val manager = Bukkit.getPluginManager()
    val map = Reflect.getOrNull(manager, "commandMap", CommandMap::class.java) ?: return null
    val command = map.getCommand(label) ?: return null
    if (command is PluginIdentifiableCommand) return command.plugin
    return manager.plugins.singleOrNull { it.javaClass.classLoader === command.javaClass.classLoader }
}
