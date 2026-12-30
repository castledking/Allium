package codes.castled.ServerManager.plugins

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.plugins.reflect.Reflect
import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin

/**
 * Removes PlaceholderAPI expansions left behind by an unloaded plugin.
 *
 * PlaceholderAPI resolves placeholders by pure pass-through. `setPlaceholders`
 * holds no parse cache, so a placeholder that appears frozen is not PAPI serving
 * a memoised value. What is actually happening is that the *old* expansion is
 * still registered:
 *
 * ```
 * // PlaceholderExpansion.java
 * public String getRequiredPlugin() { return getPlugin(); }   // getPlugin() returns null
 *
 * // LocalExpansionManager.java
 * public void onPluginDisable(PluginDisableEvent event) {
 *     for (PlaceholderExpansion e : getExpansions()) {
 *         if (!name.equalsIgnoreCase(e.getRequiredPlugin())) continue;   // equalsIgnoreCase(null) == false
 *         e.unregister();
 *     }
 * }
 * ```
 *
 * An expansion that does not override `getRequiredPlugin` is therefore invisible
 * to PAPI's own cleanup: the comparison is never true, the expansion survives,
 * and it keeps resolving against the outgoing plugin's dead objects. The symptom
 * is a placeholder frozen on its last value. `persist()` returning true makes it
 * worse, because `/papi reload` then skips it as well.
 *
 * Ownership is resolved by classloader rather than by name. Every live plugin
 * classloader is collected, and an expansion whose class came from a loader that
 * is no longer live is orphaned by definition. That does not depend on the
 * plugin having implemented `getRequiredPlugin` correctly.
 */
class PapiReseat(private val plugin: ServerManager) {

    private fun debug(msg: () -> String) {
        if (plugin.debugLifecycle) plugin.logger.info("[papi] ${msg()}")
    }

    private val papi: Plugin? get() = Bukkit.getPluginManager().getPlugin("PlaceholderAPI")

    data class Report(
        val available: Boolean,
        val removed: List<String>,
        val scanned: Int
    )

    /** Expansions currently registered, or empty when PAPI is absent. */
    fun expansions(): List<Any> {
        val target = papi ?: return emptyList()
        val manager = resolveManager(target) ?: return emptyList()
        val map = readExpansionMap(manager) ?: return emptyList()
        return map.values.mapNotNull { it.value }
    }

    /**
     * Unregisters every expansion whose owning classloader is the unloaded
     * plugin's. Runs after the unload, because PAPI's own disable hook has
     * already run and failed to catch expansions that do not implement
     * `getRequiredPlugin`.
     *
     * The sweep is scoped to [target]'s classloader rather than "any loader that
     * is not a live plugin", and the distinction is load-bearing: PAPI loads
     * *external* expansions (plugins/PlaceholderAPI/expansions/Expansion-*.jar)
     * on its own classloader, not on the expansion owner's. A global orphan
     * sweep sees every one of those as orphaned (their loader is not any
     * plugin's) and unregisters healthy expansions server-wide, which turns every
     * placeholder raw. Identity against the target's loader is the only check
     * that cannot produce those false positives.
     */
    fun sweepOrphans(target: Plugin): Report {
        val papi = papi ?: return Report(false, emptyList(), 0)
        if (!papi.isEnabled) return Report(false, emptyList(), 0)
        val ownerLoader = target.javaClass.classLoader ?: return Report(true, emptyList(), 0)

        return try {
            val manager = resolveManager(papi)
            if (manager == null) {
                return Report(true, emptyList(), 0)
            }
            val map = readExpansionMap(manager)
            if (map == null) {
                return Report(true, emptyList(), 0)
            }

            val removed = ArrayList<String>()

            for ((identifier, holder) in map.entries.toList()) {
                val expansion = holder.value ?: continue
                val owner = expansion.javaClass.classLoader
                if (owner !== ownerLoader) {
                    debug { "sweep: keep $identifier (owner $owner, target $ownerLoader)" }
                    continue
                }
                if (!unregister(expansion)) {
                    debug { "sweep: unregister() threw for $identifier" }
                    continue
                }

                removed.add("$identifier (${expansionName(expansion) ?: expansion.javaClass.simpleName})")
            }

            if (removed.isNotEmpty()) {
                plugin.logger.info(
                    "Unregistered ${removed.size} PlaceholderAPI expansion(s) owned by ${target.name}: " +
                        removed.joinToString(", ")
                )
            }
            Report(true, removed, map.size)
        } catch (t: Throwable) {
            plugin.logger.warning("PlaceholderAPI cleanup failed: ${t.message}")
            Report(true, emptyList(), 0)
        }
    }

    /** Extensions in a clear state, registered by a plugin that is still loaded. */
    fun describeLive(): List<String> {
        val live = liveClassLoaders()
        return expansions()
            .filter { it.javaClass.classLoader in live }
            .map { "${expansionName(it) ?: it.javaClass.simpleName}" }
            .sorted()
    }

    private fun liveClassLoaders(): Set<ClassLoader> {
        val set = HashSet<ClassLoader>()
        for (p in Bukkit.getPluginManager().plugins) {
            p.javaClass.classLoader?.let { set.add(it) }
        }
        return set
    }

    private fun expansionName(expansion: Any): String? = try {
        val m = Reflect.method(expansion.javaClass, "getIdentifier")
        m?.invoke(expansion) as? String
    } catch (_: Throwable) {
        null
    }

    /** The singleton `LocalExpansionManager` behind `PlaceholderAPI`. */
    private fun resolveManager(target: Plugin): Any? {
        val m = Reflect.method(target.javaClass, "getLocalExpansionManager")
        if (m != null) {
            try {
                return m.invoke(target)
            } catch (_: Throwable) {
                // fall through to field walk
            }
        }
        return findManagerField(target)
    }

    private fun findManagerField(target: Plugin): Any? {
        for (c in Reflect.hierarchy(target.javaClass)) {
            for (f in c.declaredFields) {
                if (f.type.name.endsWith("ExpansionManager")) {
                    try {
                        f.isAccessible = true
                        return f.get(target)
                    } catch (_: Throwable) {
                        return null
                    }
                }
            }
        }
        return null
    }

    private class MapEntryHolder(val key: Any?, val value: Any?)

    /**
     * The registry is a `Map<String, PlaceholderExpansion>`. Reflection gives it
     * back as a raw [java.util.Map]; each value is wrapped so the identifier and
     * the expansion stay addressable while the map is being iterated.
     */
    private fun readExpansionMap(manager: Any): Map<Any?, MapEntryHolder>? {
        for (c in Reflect.hierarchy(manager.javaClass)) {
            for (f in c.declaredFields) {
                if (!Map::class.java.isAssignableFrom(f.type)) continue
                try {
                    f.isAccessible = true
                    val raw = f.get(manager) as? Map<*, *> ?: continue
                    return raw.entries.associate { e ->
                        e.key to MapEntryHolder(e.key, e.value)
                    }
                } catch (_: Throwable) {
                    // try the next candidate field
                }
            }
        }
        return null
    }

    /** Invokes the expansion's zero-arg `unregister()`. Returns false when it threw. */
    private fun unregister(expansion: Any): Boolean = try {
        val m = Reflect.hierarchy(expansion.javaClass).asSequence()
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == "unregister" && it.parameterCount == 0 } ?: return false
        m.isAccessible = true
        m.invoke(expansion)
        true
    } catch (_: Throwable) {
        false
    }
}
