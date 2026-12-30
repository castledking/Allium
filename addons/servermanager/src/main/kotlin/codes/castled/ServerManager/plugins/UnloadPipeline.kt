package codes.castled.ServerManager.plugins

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.plugins.reflect.Reflect
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.command.Command
import org.bukkit.command.CommandMap
import org.bukkit.command.SimpleCommandMap
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.ServicesManager
import org.bukkit.plugin.SimplePluginManager
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale

/**
 * Ordered teardown of a single plugin, with per-step failure isolation.
 *
 * Shape follows the one genuinely well-built lifecycle implementation in
 * existence: numbered steps, each wrapped so that a failure is recorded and the
 * pipeline continues. A step that throws does not abort the ones after it, because
 * the steps are ordered so that each one is *more* important than the last. Losing
 * recipe cleanup is survivable; losing the listener teardown is not.
 *
 * Ordering rationale, which is the whole point of numbering them:
 *
 *  - Services are unregistered explicitly. Bukkit's `disablePlugin` is expected to
 *    do this, but relying on an internal detail of a specific server version means
 *    a server update can silently break unload with no error here.
 *  - Placeholder cleanup runs *after* disable, because PAPI's own
 *    `PluginDisableEvent` hook has already fired and failed to catch expansions
 *    that do not implement `getRequiredPlugin`.
 *  - Threads are drained before the classloader closes, so in-flight work cannot
 *    touch a half-closed loader.
 */
class UnloadPipeline(
    private val plugin: ServerManager,
    private val papiReseat: PapiReseat,
    private val threadDrain: ThreadDrain
) {

    enum class Step {
        SNAPSHOT, DISABLE, SERVICES, PLACEHOLDERS, LISTENERS, COMMANDS,
        PERMISSIONS, RECIPES, DRAIN_THREADS, REMOVE_FROM_REGISTRY,
        SCRUB_LOADER_GROUPS, BREAK_LOADER_CYCLE, CLOSE_LOADER
    }

    data class StepResult(val step: Step, val ok: Boolean, val detail: String?)

    data class Report(
        val plugin: String,
        val results: List<StepResult>,
        val loaderClosed: Boolean,
        val threads: ThreadDrain.Report,
        val papi: PapiReseat.Report
    ) {
        val failures: List<StepResult> get() = results.filterNot { it.ok }
        val ok: Boolean get() = failures.isEmpty()
    }

    private val log = ArrayList<StepResult>()

    private fun debug(msg: () -> String) {
        if (plugin.debugLifecycle) plugin.logger.info("[pipeline] ${msg()}")
    }

    private fun record(step: Step, block: () -> String?) {
        try {
            val detail = block()
            log.add(StepResult(step, true, detail))
            if (plugin.debugLifecycle) {
                plugin.logger.info("[pipeline] step $step ok${detail?.let { ": $it" } ?: ""}")
            }
        } catch (t: Throwable) {
            log.add(StepResult(step, false, "${t.javaClass.simpleName}: ${t.message}"))
            if (plugin.debugLifecycle) {
                plugin.logger.log(
                    java.util.logging.Level.WARNING,
                    "[pipeline] step $step FAILED with ${t.javaClass.simpleName}",
                    t
                )
            }
        }
    }

    fun unload(target: Plugin, snapshot: ServiceReseat.Snapshot): Report {
        check(PluginLifecycle.refusal(plugin, "unload") == null) { "Runtime unload is disabled" }
        check(target !== plugin && !isProtectedPlugin(target.name)) { "Protected plugin" }
        val manager = Bukkit.getPluginManager()
        val loader = target.javaClass.classLoader
        check(manager.plugins.none { it !== target && it.javaClass.classLoader === loader }) {
            "Refusing to close a shared plugin classloader"
        }
        log.clear()

        record(Step.SNAPSHOT) { "captured ${snapshot.providers.size} service type(s)" }

        record(Step.DISABLE) {
            if (target.isEnabled) {
                manager.disablePlugin(target)
                check(!target.isEnabled) { "Plugin is still enabled" }
                "disabled"
            } else {
                "already disabled"
            }
        }

        if (!log.last().ok) return Report(target.name, log.toList(), false,
            ThreadDrain.Report(0, 0, emptyList()), PapiReseat.Report(false, emptyList(), 0))

        // Explicit, because a server implementation that forgets this is exactly
        // the failure mode that leaves a dangling provider behind.
        record(Step.SERVICES) {
            val services = Bukkit.getServicesManager()
            val before = countServiceRegistrations(services)
            services.unregisterAll(target)
            val after = countServiceRegistrations(services)
            "service registrations $before -> $after"
        }

        var papi = PapiReseat.Report(false, emptyList(), 0)
        record(Step.PLACEHOLDERS) {
            papi = papiReseat.sweepOrphans(target)
            "removed ${papi.removed.size} of ${papi.scanned} expansion(s)"
        }

        record(Step.LISTENERS) {
            val before = countRegistered(target)
            org.bukkit.event.HandlerList.unregisterAll(target)
            "listeners $before -> ${countRegistered(target)}"
        }

        record(Step.COMMANDS) { unregisterCommands(target) }

        record(Step.PERMISSIONS) { unregisterPermissions(target) }

        record(Step.RECIPES) { unregisterRecipes(target) }

        var drain = ThreadDrain.Report(0, 0, emptyList())
        record(Step.DRAIN_THREADS) {
            threadDrain.cancelTasks(target)
            drain = threadDrain.drain(loader)
            "found ${drain.found}, interrupted ${drain.interrupted}"
        }

        record(Step.REMOVE_FROM_REGISTRY) {
            val result = removeFromRegistry(target)
            check(manager.getPlugin(target.name) !== target && manager.plugins.none { it === target }) {
                "Server still references this plugin. Restart required."
            }
            result
        }
        if (!log.last().ok) return Report(target.name, log.toList(), false, drain, papi)

        record(Step.SCRUB_LOADER_GROUPS) {
            val n = scrubLoaderFromGroups(manager, loader)
            "scrubbed $n loader reference(s) from internal groups"
        }

        record(Step.BREAK_LOADER_CYCLE) { breakLoaderCycle(target) }

        var closed = false
        record(Step.CLOSE_LOADER) {
            closeLoader(loader)
            closed = true
            "closed $loader"
        }

        return Report(target.name, log.toList(), closed, drain, papi)
    }

    private fun countRegistered(target: Plugin): Int =
        org.bukkit.event.HandlerList.getRegisteredListeners(target).size

    /**
     * The command map is not reachable through public API, and a stale entry means
     * a command that still dispatches into a classloader with no plugin behind it.
     * Matching is done on the owning `PluginCommand`, which is exact, rather than
     * by name prefix, which is not.
     */
    private fun unregisterCommands(target: Plugin): String {
        val commandMap = commandMap() ?: return "command map unavailable"
        val known = knownCommands(commandMap) ?: return "knownCommands unavailable"
        val doomed = known.entries
            .filter { (_, command) -> ownsCommand(command, target) }
            .map { it.key }
            .toList()
        for (key in doomed) {
            known.remove(key)?.let { command ->
                try { command.unregister(commandMap) } catch (_: Throwable) { }
            }
        }
        return "removed ${doomed.size} command(s)"
    }

    private fun ownsCommand(command: Command, target: Plugin): Boolean = try {
        if (command is org.bukkit.command.PluginCommand) {
            command.plugin === target
        } else {
            command.javaClass.classLoader === target.javaClass.classLoader
        }
    } catch (_: Throwable) {
        false
    }

    private fun countServiceRegistrations(services: ServicesManager): Int =
        Bukkit.getPluginManager().plugins.sumOf { services.getRegistrations(it).size }

    /** A colliding permission may belong to a different plugin. Only remove the original object. */
    internal fun unregisterPermissions(target: Plugin): String {
        val manager = Bukkit.getPluginManager()
        var removed = 0
        for (permission in target.description.permissions) {
            if (manager.getPermission(permission.name) !== permission) continue
            manager.removePermission(permission)
            removed++
        }
        return "removed $removed permission(s)"
    }

    /**
     * Recipes are keyed by a namespaced key rather than an owner, so they are
     * matched on the key's namespace. A missing recipe table is normal on older
     * servers and is not an error.
     */
    private fun unregisterRecipes(target: Plugin): String {
        val server = Bukkit.getServer()
        val recipes = server.recipeIterator()
        val namespace = target.name.lowercase(Locale.ROOT)
        var removed = 0
        val iterator = recipes.iterator()
        val doomed = ArrayList<NamespacedKey>()
        while (iterator.hasNext()) {
            val recipe = iterator.next()
            val key = recipeKey(recipe) ?: continue
            if (key.namespace.lowercase(Locale.ROOT) == namespace) {
                doomed.add(key)
            }
        }
        for (key in doomed) {
            try {
                if (server.removeRecipe(key)) removed++
            } catch (_: Throwable) { }
        }
        return "removed $removed recipe(s)"
    }

    private fun recipeKey(recipe: Any): NamespacedKey? = try {
        val m = Reflect.method(recipe.javaClass, "getKey") ?: return null
        m.invoke(recipe) as? NamespacedKey
    } catch (_: Throwable) {
        null
    }

    private fun removeFromRegistry(target: Plugin): String {
        var removed = 0
        val structures = ArrayList<String>()
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

        fun scrubRegistry(obj: Any) {
            if (!seen.add(obj)) return
            for (c in Reflect.hierarchy(obj.javaClass)) {
                if (Reflect.isExcluded(c)) continue
                for (f in c.declaredFields) {
                    if (f.isSynthetic) continue
                    if (!f.trySetAccessible()) continue
                    val value = try { f.get(obj) } catch (_: Throwable) { continue }
                    try {
                        when {
                            value is MutableList<*> -> {
                                @Suppress("UNCHECKED_CAST")
                                val list = value as MutableList<Any?>
                                if (list.remove(target)) {
                                    removed++
                                    structures.add("${c.name}.${f.name}")
                                    debug { "registry: removed ${target.name} from ${c.name}.${f.name}" }
                                }
                            }
                            value is MutableCollection<*> -> {
                                @Suppress("UNCHECKED_CAST")
                                val col = value as MutableCollection<Any?>
                                if (col.remove(target)) {
                                    removed++
                                    structures.add("${c.name}.${f.name}")
                                    debug { "registry: removed ${target.name} from ${c.name}.${f.name}" }
                                }
                            }
                            value is MutableMap<*, *> -> {
                                @Suppress("UNCHECKED_CAST")
                                val map = value as MutableMap<Any?, Any?>
                                // By value identity: Paper's lookupNames is keyed by a
                                // normalized name, and SimplePluginManager's maps may
                                // use either form, so the key rarely equals the
                                // display name we are given.
                                for ((k, v) in map.entries.toList()) {
                                    if (v === target) {
                                        try {
                                            map.remove(k)
                                            removed++
                                            structures.add("${c.name}.${f.name}[$k]")
                                            debug { "registry: removed ${target.name} from ${c.name}.${f.name}[$k]" }
                                        } catch (t: Throwable) {
                                            debug { "registry: map remove failed on ${c.name}.${f.name}[$k]: ${t.message}" }
                                        }
                                    }
                                }
                                // By key name (legacy lookup maps keyed by display name).
                                val name = f.name.lowercase()
                                if ("lookup" in name || name.endsWith("names")) {
                                    for (k in map.keys.filter { it is String && it.equals(target.name, ignoreCase = true) }) {
                                        try {
                                            if (map[k] === target) {
                                                map.remove(k)
                                                removed++
                                                structures.add("${c.name}.${f.name}['$k']")
                                                debug { "registry: removed lookup '$k' from ${c.name}.${f.name}" }
                                            }
                                        } catch (t: Throwable) {
                                            debug { "registry: lookup remove failed on ${c.name}.${f.name}: ${t.message}" }
                                        }
                                    }
                                }
                            }
                            // Paper 26.3 splits the registry across an object graph:
                            // Bukkit's bridge SimplePluginManager forwards through a
                            // `paperPluginManager` field into a PaperPluginManagerImpl
                            // whose `instanceManager` owns the real `plugins` list and
                            // `lookupNames` map. Walk manager-shaped objects rather
                            // than pinning one field name.
                            value.javaClass.name.contains("PluginManager") ||
                                value.javaClass.name.contains("InstanceManager") -> scrubRegistry(value)
                        }
                    } catch (t: Throwable) {
                        debug { "registry: scanning ${c.name}.${f.name} failed: ${t.javaClass.simpleName}: ${t.message}" }
                    }
                }
            }
        }

        scrubRegistry(Bukkit.getPluginManager())
        // The duplicate-identifier check on reload reads the Paper singleton
        // directly, not the Bukkit bridge; scrub it too just in case it is not
        // the same object the bridge forwards to.
        try {
            val impl = Class.forName("io.papermc.paper.plugin.manager.PaperPluginManagerImpl")
            val single = Reflect.method(impl, "getInstance")?.invoke(null)
            if (single != null) scrubRegistry(single)
        } catch (_: Throwable) {
        }

        return if (removed == 0) {
            "found ${target.name} in no registry structure (server internals changed?)"
        } else {
            "removed ${target.name} from ${removed} registry structure(s): " +
                structures.distinct().joinToString(", ")
        }
    }

    /**
     * Paper 26.3 tracks plugin classloaders in internal group registries that the
     * public API never exposes: a `groupsByLoader` map on the manager plus group
     * objects (LockingClassLoaderGroup / SpigotPluginClassLoaderGroup) that list
     * their member loaders. Closing the loader without scrubbing it out of those
     * poisons every later classlookup that routes through the group: the next
     * plugin to enable candidates the closed loader and fails with "zip file
     * closed" forever.
     *
     * Two lines of attack, both non-throwing:
     *
     *  1. The group's own API. Paper's `ClassLoaderGroup` interface exposes
     *     `unregisterClassLoader(loader)` — the same call Paper's own
     *     disablePlugin path performs — which is correct regardless of how the
     *     group stores its loaders. Groups are located through the manager's maps
     *     and the loader's back-reference, so an immutable registry cannot block
     *     the unregister.
     *  2. Reflective removal of the loader from any map/list field reachable from
     *     the manager or the loader. Every mutation is wrapped individually: an
     *     immutable `Map.copyOf`/`List.copyOf` throws `UnsupportedOperationException`
     *     and must fail that one removal, never the whole step.
     */
    private fun scrubLoaderFromGroups(manager: Any, loader: ClassLoader): Int {
        var touched = 0
        val seenGroups = HashSet<Any>()

        fun isGroupLike(value: Any): Boolean {
            val n = value.javaClass.simpleName
            return n.contains("ClassLoaderGroup", ignoreCase = true) ||
                (n.contains("Group") && n.contains("Loader"))
        }

        // The two helpers recurse into each other, which Kotlin local functions
        // cannot do (no forward references), so they live on an anonymous object.
        val ctx = object {
            fun visitGroup(group: Any) {
                if (!seenGroups.add(group)) return
                if (unregisterLoaderFromGroup(group, loader)) {
                    touched++
                    debug { "scrub: unregistered loader from ${group.javaClass.name}" }
                } else {
                    debug { "scrub: no unregisterClassLoader on ${group.javaClass.name}; field-walking group" }
                    scrubObject(group, 1)
                }
            }

            fun scrubObject(obj: Any, d: Int) {
                if (d > 4) return
                for (c in Reflect.hierarchy(obj.javaClass)) {
                    if (Reflect.isExcluded(c)) continue
                    for (f in c.declaredFields) {
                        if (f.isSynthetic) continue
                        if (!f.trySetAccessible()) continue
                        val value = try { f.get(obj) } catch (_: Throwable) { continue }
                        try {
                            when {
                                value is Map<*, *> -> {
                                    @Suppress("UNCHECKED_CAST")
                                    val map = value as MutableMap<Any?, Any?>
                                    for (k in map.keys.filter { it === loader }) {
                                        try {
                                            map.remove(k)
                                            touched++
                                            debug { "scrub: removed map key from ${c.name}.${f.name}" }
                                        } catch (t: Throwable) {
                                            debug { "scrub: map remove failed on ${c.name}.${f.name}: ${t.message}" }
                                        }
                                    }
                                    map.values.filterNotNull().filter { isGroupLike(it) }
                                        .forEach { visitGroup(it) }
                                }
                                value is MutableCollection<*> -> {
                                    @Suppress("UNCHECKED_CAST")
                                    val col = value as MutableCollection<Any?>
                                    for (d2 in col.filter { it === loader }) {
                                        try {
                                            col.remove(d2)
                                            touched++
                                            debug { "scrub: removed element from ${c.name}.${f.name}" }
                                        } catch (t: Throwable) {
                                            debug { "scrub: collection remove failed on ${c.name}.${f.name}: ${t.message}" }
                                        }
                                    }
                                    col.filterNotNull().filter { isGroupLike(it) }
                                        .forEach { visitGroup(it) }
                                }
                                value != null && isGroupLike(value) -> visitGroup(value)
                            }
                        } catch (t: Throwable) {
                            // A map/list whose view or iteration itself throws
                            // (LuckPermsSubscriptionMap.keySet throws on a monkey-
                            // patched manager field) must fail this one field, never
                            // the whole scrub.
                            debug {
                                "scrub: handling ${c.name}.${f.name} failed: " +
                                    "${t.javaClass.simpleName}: ${t.message}"
                            }
                        }
                    }
                }
            }
        }

        debug { "scrub: starting for loader $loader" }
        ctx.scrubObject(manager, 0)
        // The loader itself may hold a back-reference to the group it belongs to;
        // that group still needs the loader unregistered even if the manager's map
        // was immutable and the delete failed.
        ctx.scrubObject(loader, 0)
        debug { "scrub: done (touched $touched reference(s))" }
        return touched
    }

    /**
     * Paper's `ClassLoaderGroup` interface exposes `unregisterClassLoader(loader)`,
     * the same call its own disablePlugin path performs, and it works no matter how
     * the group stores its members. True when the loader was unregistered without
     * throwing. Matching is by name plus arity because the parameter type differs
     * across Paper versions.
     */
    private fun unregisterLoaderFromGroup(group: Any, loader: ClassLoader): Boolean {
        for (c in Reflect.hierarchy(group.javaClass)) {
            for (m in c.declaredMethods) {
                if (m.name != "unregisterClassLoader" || m.parameterCount != 1) continue
                try {
                    if (!m.trySetAccessible()) continue
                    m.invoke(group, loader)
                    return true
                } catch (t: Throwable) {
                    debug { "scrub: unregisterClassLoader threw on ${group.javaClass.name}: ${t.message}" }
                }
            }
        }
        return false
    }

    /**
     * Breaks the `ClassLoader -> Plugin -> ClassLoader` cycle. Without this the
     * loader is reachable from the loader's own parent and never becomes
     * collectable, no matter how much internal state is cleared.
     */
    private fun breakLoaderCycle(target: Plugin): String {
        val loader = target.javaClass.classLoader
        var cleared = 0
        for (name in listOf("plugin", "pluginInit", "pluginInitializationContext")) {
            val f = Reflect.field(loader.javaClass, name) ?: continue
            val current = try { f.get(loader) } catch (_: Throwable) { null } ?: continue
            if (current !== target && name == "plugin") continue
            try {
                f.set(loader, null)
                cleared++
            } catch (_: Throwable) {
                // Java 21 may deny the write on a non-open module; harmless.
            }
        }
        return "cleared $cleared loader back-reference(s)"
    }

    private fun closeLoader(loader: ClassLoader) {
        if (loader is java.net.URLClassLoader) {
            loader.close()
        } else {
            // Paper's plugin loaders are not URLClassLoader in every version; the
            // registry removal above still lets the loader be collected.
            plugin.logger.fine("Loader $loader is not a URLClassLoader; skipping close()")
        }
    }

    fun commandMap(): CommandMap? = try {
        val f = Reflect.fieldOrThrow(Bukkit.getPluginManager().javaClass, "commandMap")
        f.get(Bukkit.getPluginManager()) as? CommandMap
    } catch (t: Throwable) {
        plugin.logger.fine("commandMap unavailable: ${t.message}")
        null
    }

    @Suppress("UNCHECKED_CAST")
    private fun knownCommands(map: CommandMap): MutableMap<String, Command>? {
        if (map !is SimpleCommandMap) return null
        val f = Reflect.field(map.javaClass, "knownCommands") ?: return null
        return f.get(map) as? MutableMap<String, Command>
    }
}
