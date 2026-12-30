package codes.castled.ServerManager.plugins

import org.bukkit.plugin.Plugin
import java.util.Locale

/**
 * Resolves which plugins depend on which, and in what order to load or tear them
 * down.
 *
 * Three separate problems are solved here:
 *
 *  - **Unload has no dependent protection.** Unloading PlaceholderAPI or Vault
 *    leaves every dependent enabled and running against a closed classloader. The
 *    dependent list is computed so a caller can refuse the unload, or cascade.
 *  - **Bulk enable/disable is unordered.** Streaming `getPlugins()` in
 *    server-list order enables a plugin before the thing it hard-depends on. The
 *    planner produces a real topological order instead.
 *  - **`provides` aliases are not hard dependencies.** A plugin that declares
 *    `provides: [VaultAPI]` satisfies a `depend: [VaultAPI]` from another plugin,
 *    and that has to be accounted for or the graph reports a false cycle.
 *
 * All name comparison is `Locale.ROOT` case-folded. Under a Turkish default
 * locale `I`.lowercase() is `ı`, which silently misses and leaves a stale entry
 * behind in every map keyed by plugin name.
 */
class DependencyGraph(plugins: Collection<Plugin>) {

    private val byLowerName: Map<String, Plugin> =
        plugins.associateBy { it.name.lowercase(Locale.ROOT) }

    private val providesIndex: Map<String, Plugin> = buildMap {
        plugins.forEach { plugin ->
            plugin.description.provides.orEmpty().forEach { alias ->
                putIfAbsent(alias.lowercase(Locale.ROOT), plugin)
            }
        }
    }

    private val hardDeps: Map<Plugin, List<String>> = plugins.associate { plugin ->
        plugin to plugin.description.depend.orEmpty().map { it.lowercase(Locale.ROOT) }
    }

    private val softDeps: Map<Plugin, List<String>> = plugins.associate { plugin ->
        plugin to plugin.description.softDepend.orEmpty().map { it.lowercase(Locale.ROOT) }
    }

    private val loadBefore: Map<Plugin, List<String>> = plugins.associate { plugin ->
        plugin to plugin.description.loadBefore.orEmpty().map { it.lowercase(Locale.ROOT) }
    }

    fun resolve(name: String): Plugin? = byLowerName[name.lowercase(Locale.ROOT)]

    fun resolveDependency(name: String): Plugin? =
        byLowerName[name.lowercase(Locale.ROOT)] ?: providesIndex[name.lowercase(Locale.ROOT)]

    /** True when [name] is on the classpath at all, installed or merely provided. */
    fun isPresent(name: String): Boolean = resolveDependency(name) != null

    /** Walk every edge, including provided names. A direct edge can also close a longer chain. */
    fun dependentsOf(target: Plugin, includeSoftDepend: Boolean = true): List<Plugin> {
        val seen = hashSetOf(target)
        val order = mutableListOf<Plugin>()
        fun visit(current: Plugin) {
            for (candidate in byLowerName.values) {
                if (candidate in seen) continue
                val dependent = hardDeps.getValue(candidate).any { resolveDependency(it) === current } ||
                    (includeSoftDepend && (softDeps.getValue(candidate).any { resolveDependency(it) === current } ||
                        loadBefore.getValue(current).any { resolveDependency(it) === candidate }))
                if (dependent) {
                    seen.add(candidate)
                    visit(candidate)
                    order.add(candidate)
                }
            }
        }
        visit(target)
        return order
    }

    fun hardDependentsOf(target: Plugin): List<Plugin> =
        hardDeps.filter { it.key !== target && it.value.any { name -> resolveDependency(name) === target } }
            .keys.sortedBy { it.name }

    /** Never revive a disabled dependency. Bukkit can retain it after closing the underlying jar. */
    fun unavailableDependencies(required: List<String>): Set<String> {
        val visited = hashSetOf<Plugin>()
        val missing = linkedSetOf<String>()
        fun visit(names: List<String>) {
            for (name in names) {
                val provider = resolveDependency(name)
                if (provider == null || !provider.isEnabled) missing.add(name)
                else if (visited.add(provider)) visit(provider.description.depend)
            }
        }
        visit(required)
        return missing
    }

    /**
     * Topological order in which [roots] and their transitive dependents can be
     * loaded: dependencies before dependents. Returns null-safe partial output in
     * [Plan.ordered]; any cycle members are reported separately in [Plan.cycles]
     * rather than throwing, so one bad plugin cannot block the whole operation.
     */
    fun loadOrder(roots: Collection<Plugin>, includeSoftDepend: Boolean = true): Plan {
        val selected = LinkedHashSet<Plugin>()
        val stack = ArrayDeque<Plugin>()
        val cycles = LinkedHashSet<Plugin>()

        fun visit(plugin: Plugin) {
            if (plugin in selected) return
            if (plugin in stack) {
                cycles.add(plugin)
                return
            }
            stack.addLast(plugin)
            val names = hardDeps[plugin].orEmpty() +
                (if (includeSoftDepend) softDeps[plugin].orEmpty() else emptyList())
            for (name in names) {
                resolveDependency(name)?.let { visit(it) }
            }
            stack.removeLast()
            selected.add(plugin)
        }

        roots.forEach { visit(it) }
        return Plan(selected.toList(), cycles.toList())
    }

    data class Plan(val ordered: List<Plugin>, val cycles: List<Plugin>)
}
