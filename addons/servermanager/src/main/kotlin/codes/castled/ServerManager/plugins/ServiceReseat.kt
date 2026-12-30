package codes.castled.ServerManager.plugins

import codes.castled.ServerManager.plugins.reflect.Reflect
import org.bukkit.Bukkit
import org.bukkit.Server
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginManager
import org.bukkit.plugin.RegisteredServiceProvider
import org.bukkit.plugin.ServicesManager
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Repairs cached services after a plugin reload. Each retired registration is
 * replaced by the new registration from the SAME owner, not whichever economy
 * happened to register first. A missing owner is reported, never silently
 * replaced by a different account store.
 *
 * Essentials' selected economy layer is static, and PAPI's external expansions
 * live behind a registry. Both are explicit roots: scanning JavaPlugin fields
 * alone misses them and leaves consumers calling a closed database pool.
 */
class ServiceReseat(private val plugin: Plugin) {
    private val services get() = Bukkit.getServicesManager()

    data class Snapshot(
        val providers: Map<Class<*>, List<Any>>,
        val takenFor: String,
        val registrations: List<RegisteredServiceProvider<*>>
    )

    data class ReseatReport(
        val rewritten: List<String>,
        val inPlaceProviders: Int,
        val scannedPlugins: Int,
        val scannedHolders: Int,
        val unresolved: List<String> = emptyList(),
        val limitedScans: List<String> = emptyList()
    ) {
        val changed: Boolean get() = rewritten.isNotEmpty()
        val complete: Boolean get() = unresolved.isEmpty()
    }

    fun snapshotFor(targetName: String): Snapshot {
        val plugins = Bukkit.getPluginManager().plugins.toList()
        val registrations = plugins.flatMap { services.getRegistrations(it) }.toMutableList()
        val live = registrations.toList()
        val liveLoaders = plugins.filter { it.isEnabled }.map { it.javaClass.classLoader }
        // Recover known integrations already stranded by an earlier reload.
        // A fresh snapshot otherwise cannot name the provider they still hold,
        // because it disappeared from Bukkit's registry several reloads ago.
        for (target in plugins.filter { it.isEnabled }) {
            val roots = try { ServiceConsumerRoots.additional(target) } catch (_: Throwable) { emptyList() }
            for (root in roots) {
                val holders = try { scan(root, emptySet()).holders } catch (_: Throwable) { continue }
                for (holder in holders) {
                    val value = (holder.value as? RegisteredServiceProvider<*>)?.provider ?: holder.value
                    if (registrations.any { it.provider === value }) continue
                    if (liveLoaders.any { it === value.javaClass.classLoader }) continue
                    val matching = live.filter {
                        it.service.isInstance(value) && it.provider.javaClass !== value.javaClass &&
                            it.provider.javaClass.name == value.javaClass.name
                    }
                    // Name alone is insufficient: require a retired classloader,
                    // shared service API and exactly one matching registered owner.
                    val current = matching.singleOrNull() ?: continue
                    @Suppress("UNCHECKED_CAST")
                    registrations.add(RegisteredServiceProvider(current.service as Class<Any>, value,
                        current.priority, current.plugin))
                }
            }
        }
        return Snapshot(registrations.groupBy({ it.service }, { it.provider }), targetName, registrations)
    }

    /** Must run on the server thread, after the replacement plugins enable. */
    fun reseat(snapshot: Snapshot, exclude: Set<Plugin> = emptySet()): ReseatReport {
        val retired = IdentityHashMap<Any, MutableList<RegisteredServiceProvider<*>>>()
        val current = snapshot.providers.keys.associateWith { services.getRegistrations(it).toList() }
        for (old in snapshot.registrations) {
            if (current[old.service].orEmpty().none { it.provider === old.provider }) {
                retired.getOrPut(old.provider) { ArrayList() }.add(old)
            }
        }
        if (retired.isEmpty()) return ReseatReport(emptyList(), 0, 0, 0)

        val rewritten = ArrayList<String>()
        val unresolved = LinkedHashSet<String>()
        val limitedScans = LinkedHashSet<String>()
        var scannedHolders = 0
        var registrationsReplaced = 0
        val targets = Bukkit.getPluginManager().plugins.filter {
            it.isEnabled && it !== plugin && it !in exclude
        }
        // Providers may be adapters themselves, so scan their delegates too.
        val seenFields = IdentityHashMap<Any, MutableSet<Field>>()
        for (target in targets) {
            val roots = arrayListOf<Any>(target)
            roots.addAll(services.getRegistrations(target).map { it.provider })
            try {
                roots.addAll(ServiceConsumerRoots.additional(target))
            } catch (t: Throwable) {
                unresolved.add("${target.name}: cannot inspect service consumers (${t.javaClass.simpleName})")
            }
            for (root in roots) {
                val scan = try {
                    scan(root, retired.keys)
                } catch (t: Throwable) {
                    unresolved.add("${target.name}: service scan failed (${t.javaClass.simpleName})")
                    continue
                }
                if (scan.truncated) limitedScans.add("${target.name} :: ${root.javaClass.simpleName}")
                for (holder in scan.holders) {
                    if (!seenFields.getOrPut(holder.owner) { HashSet() }.add(holder.field)) continue
                    scannedHolders++
                    val value = holder.value
                    val heldRegistration = value as? RegisteredServiceProvider<*>
                    val oldProvider = heldRegistration?.provider ?: value
                    val oldRegistrations = retired[oldProvider] ?: continue
                    val old = oldRegistrations.firstOrNull {
                        if (heldRegistration != null) it.service === heldRegistration.service
                        else it.service.isInstance(value)
                    } ?: continue
                    val path = "${target.name} :: ${holder.field.declaringClass.simpleName}.${holder.field.name}"
                    val replacement = replacement(old, current[old.service].orEmpty())
                    if (replacement == null) {
                        unresolved.add("$path: no unambiguous ${old.service.simpleName} from ${old.plugin.name}")
                        continue
                    }
                    val next = if (heldRegistration != null) replacement else replacement.provider
                    if (!holder.field.type.isInstance(next)) {
                        unresolved.add("$path: replacement is incompatible with ${holder.field.type.name}")
                        continue
                    }
                    // Replace the wrapper, including its owner/priority/type metadata.
                    // Mutating only its final provider field leaves an inconsistent registration.
                    if (replace(holder, next)) {
                        if (heldRegistration != null) registrationsReplaced++
                        rewritten.add("$path -> ${old.service.simpleName} (${replacement.plugin.name})")
                    } else {
                        unresolved.add("$path: cached reference could not be replaced")
                    }
                }
            }
        }
        if (rewritten.isNotEmpty()) plugin.logger.info(
            "Re-seated ${rewritten.size} service reference(s) after reloading ${snapshot.takenFor}: " +
                rewritten.joinToString("; ")
        )
        if (unresolved.isNotEmpty()) plugin.logger.warning(
            "Service repair incomplete after ${snapshot.takenFor}: " + unresolved.joinToString("; ")
        )
        if (limitedScans.isNotEmpty()) plugin.logger.fine(
            "Service scan limits reached for " + limitedScans.joinToString(", ")
        )
        return ReseatReport(rewritten, registrationsReplaced, targets.size, scannedHolders,
            unresolved.toList(), limitedScans.toList())
    }

    private fun replacement(
        old: RegisteredServiceProvider<*>, registrations: List<RegisteredServiceProvider<*>>
    ): RegisteredServiceProvider<*>? {
        val owned = registrations.filter { it.plugin.isEnabled && it.plugin.name.equals(old.plugin.name, true) }
        val sameImplementation = owned.filter { it.provider.javaClass.name == old.provider.javaClass.name }
        return when {
            sameImplementation.size == 1 -> sameImplementation.single()
            sameImplementation.size > 1 -> sameImplementation.singleOrNull { it.priority == old.priority }
            owned.size == 1 -> owned.single()
            else -> null
        }
    }

    private fun replace(holder: Holder, replacement: Any): Boolean = try {
        if (holder.field.get(holder.owner) !== holder.value) false
        else {
            // Use the already-resolved field: caching a plugin class here pins
            // the classloader that this lifecycle operation is trying to unload.
            holder.field.set(holder.owner, replacement)
            holder.field.get(holder.owner) === replacement
        }
    } catch (_: Throwable) { false }

    private data class Holder(val owner: Any, val field: Field, val value: Any)
    private data class Scan(val holders: List<Holder>, val truncated: Boolean)

    /** Bounded traversal; collections are inspected through their APIs, not JDK internals. */
    private fun scan(root: Any, retired: Set<Any>): Scan {
        val found = ArrayList<Holder>()
        val visited = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val queue = ArrayDeque<Pair<Any, Int>>()
        var truncated = false
        fun enqueue(value: Any, depth: Int) {
            if (visited.contains(value) || retired.contains(value)) return
            if (value is Server || value is PluginManager || value is ServicesManager || value is ClassLoader) return
            if (value is Plugin && value !== root) return
            if (depth > MAX_DEPTH || visited.size >= MAX_VISITS) { truncated = true; return }
            val container = value is Map<*, *> || value is Collection<*> || value is Array<*>
            if (!container && Reflect.isExcluded(value.javaClass)) return
            visited.add(value)
            queue.addLast(value to depth)
        }
        // A live provider passed as a root is not retired.
        enqueue(root, 0)
        while (queue.isNotEmpty()) {
            val (instance, depth) = queue.removeFirst()
            if (instance is Map<*, *> || instance is Collection<*> || instance is Array<*>) {
                try {
                    val children = when (instance) {
                        is Map<*, *> -> instance.values
                        is Collection<*> -> instance
                        is Array<*> -> instance.asList()
                        else -> error("Not a container")
                    }
                    val iterator = children.iterator()
                    var count = 0
                    while (count < MAX_CONTAINER_ENTRIES && iterator.hasNext()) {
                        iterator.next()?.let { enqueue(it, depth + 1) }
                        count++
                    }
                    if (iterator.hasNext()) truncated = true
                } catch (_: RuntimeException) {
                    // Some plugin collections do not support enumeration, or
                    // change asynchronously. Keep holders already discovered
                    // and continue the other branches of this root.
                    truncated = true
                }
                continue
            }
            for (field in Reflect.fieldsUncached(instance.javaClass)) {
                if (field.type.isPrimitive || field.type.isEnum) continue
                // Constant infrastructure has no mutable cached service to repair.
                if (Modifier.isStatic(field.modifiers) && Modifier.isFinal(field.modifiers)) continue
                val value = try { field.get(instance) } catch (_: Throwable) { null } ?: continue
                if (found.size >= MAX_HOLDERS) return Scan(found, true)
                found.add(Holder(instance, field, value))
                if (value !is RegisteredServiceProvider<*>) enqueue(value, depth + 1)
            }
        }
        return Scan(found, truncated)
    }

    companion object {
        private const val MAX_DEPTH = 5
        private const val MAX_VISITS = 400
        private const val MAX_HOLDERS = 4000
        private const val MAX_CONTAINER_ENTRIES = 128
    }
}
