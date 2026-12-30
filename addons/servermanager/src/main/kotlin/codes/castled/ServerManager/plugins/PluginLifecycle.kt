package codes.castled.ServerManager.plugins

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.plugins.world.WorldGate
import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.Locale

/** Classic-server plugin management. Reject unsupported operations before touching any service or loader. */
class PluginLifecycle(
    private val plugin: ServerManager,
    private val lock: LifecycleLock,
    private val pipeline: UnloadPipeline,
    private val reseat: ServiceReseat,
    private val worldGate: WorldGate
) {

    data class Outcome(
        val plugin: String,
        val ok: Boolean,
        val summary: String,
        val pipelineReport: UnloadPipeline.Report? = null,
        val reseatReport: ServiceReseat.ReseatReport? = null,
        val reloaded: List<String> = emptyList(),
        val blockedDependents: List<String> = emptyList()
    )

    companion object {
        internal fun refusal(plugin: ServerManager, operation: String): String? = when {
            plugin.regionMode -> "Plugin $operation requires a restart on region threads. No changes applied."
            !Bukkit.isPrimaryThread() -> "Lifecycle changes require the primary server thread."
            !plugin.config.getBoolean("plugin-manager.lifecycle-enabled", false) ->
                "Runtime lifecycle changes are disabled. Check plugin-manager.lifecycle-enabled."
            operation == "reloadjar" && !plugin.config.getBoolean("plugin-manager.reloadjar-enabled", false) ->
                "Risky JAR replacement is disabled. Use /sm pm reload or check plugin-manager.reloadjar-enabled."
            else -> null
        }
    }

    // Paper's SingularRuntimePluginProviderStorage calls onLoad while Spigot leaves it to the caller.
    private val invokesOnLoad by lazy {
        try {
            Class.forName("io.papermc.paper.plugin.manager.PaperPluginManagerImpl", false, javaClass.classLoader)
            true
        } catch (_: ClassNotFoundException) {
            false
        }
    }

    private fun loadJar(file: File, expected: String): Plugin? {
        val manager = Bukkit.getPluginManager()
        val loaded = manager.loadPlugin(file) ?: return null
        check(loaded.name == expected && !protected(loaded)) { "Unexpected plugin registration" }
        if (!invokesOnLoad) loaded.onLoad()
        // CraftServer registers plugin.yml permissions at boot. Runtime enablePlugin skips this step.
        for (permission in loaded.description.permissions) {
            if (manager.getPermission(permission.name) == null) manager.addPermission(permission)
        }
        return loaded
    }

    private fun checkDependencies(graph: DependencyGraph, name: String, required: List<String>): Outcome? {
        val missing = graph.unavailableDependencies(required)
        if (missing.isEmpty()) return null
        return Outcome(name, false, "Required plugins are missing or disabled: ${missing.joinToString()}. " +
            "Load missing plugins or restart before retrying.")
    }

    private val jars get() = PluginJars(plugin.fileManager.pluginsDirectory)

    private fun protected(target: Plugin) = target === plugin || isProtectedPlugin(target.name)

    private fun blocked(name: String) =
        Outcome(name, false, "ServerManager and Allium require a restart, including dependent changes.")

    private fun invalidJar(name: String) =
        Outcome(name, false, "Expected a matching, unlinked Bukkit plugin jar directly in plugins/.")

    // Separate unload/load and disable/reloadjar commands must retain retired service identities.
    private val pendingServiceRepairs = HashMap<String, ServiceReseat.Snapshot>()

    private fun rememberServices(target: Plugin, snapshot: ServiceReseat.Snapshot) {
        val registrations = snapshot.registrations.filter { it.plugin === target }
        if (registrations.isEmpty()) return
        pendingServiceRepairs[target.name.lowercase(Locale.ROOT)] = ServiceReseat.Snapshot(
            registrations.groupBy({ it.service }, { it.provider }), target.name, registrations)
    }

    private fun reloadSnapshot(target: Plugin): ServiceReseat.Snapshot {
        val current = reseat.snapshotFor(target.name)
        if (target.isEnabled) return current
        // disablePlugin already removed the old provider from the live service registry.
        val pending = pendingServiceRepairs[target.name.lowercase(Locale.ROOT)] ?: return current
        val combined = current.registrations + pending.registrations.filterNot { old ->
            current.registrations.any { it.provider === old.provider && it.service == old.service }
        }
        return ServiceReseat.Snapshot(combined.groupBy({ it.service }, { it.provider }), target.name, combined)
    }

    private fun repairAfterEnable(target: Plugin) {
        val key = target.name.lowercase(Locale.ROOT)
        val snapshot = pendingServiceRepairs[key] ?: reseat.snapshotFor(target.name)
        val result = reseatSafely(snapshot)
        if (result?.complete == true) pendingServiceRepairs.remove(key)
        scheduleServiceRepair(snapshot)
    }

    private fun graph() = DependencyGraph(Bukkit.getPluginManager().plugins.toList())

    private fun debug(msg: () -> String) {
        if (plugin.debugLifecycle) plugin.logger.info("[lifecycle] ${msg()}")
    }

    /** Records a post-teardown failure without letting it crash the command. */
    private fun fail(what: String, t: Throwable) {
        plugin.logger.severe("$what failed: ${t.javaClass.simpleName}: ${t.message}")
        if (plugin.debugLifecycle) {
            plugin.logger.log(java.util.logging.Level.WARNING, "[lifecycle] $what stack:", t)
        }
    }

    /** Re-seats cached service references, tolerant of a throwing producer. */
    private fun reseatSafely(
        snapshot: ServiceReseat.Snapshot,
        exclude: Set<Plugin> = emptySet()
    ): ServiceReseat.ReseatReport? = try {
        reseat.reseat(snapshot, exclude)
    } catch (t: Throwable) {
        fail("service re-seat", t)
        null
    }

    /** Late initialization must not leave the first pass as our last chance. */
    private fun scheduleServiceRepair(snapshot: ServiceReseat.Snapshot) {
        for (delay in listOf(1L, 20L, 100L)) {
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                val result = reseatSafely(snapshot)
                if (result?.complete == true) {
                    val key = snapshot.takenFor.lowercase(Locale.ROOT)
                    // Do not discard a newer unload's pending repair.
                    if (pendingServiceRepairs[key] === snapshot) pendingServiceRepairs.remove(key)
                }
                if (delay == 100L && result?.complete != true) {
                    plugin.logger.severe("Service repair still incomplete after reloading ${snapshot.takenFor}; " +
                        "inspect the unresolved references above before using affected integrations")
                }
            }, delay)
        }
    }

    private fun reapplyGate() {
        try {
            worldGate.reapply()
        } catch (t: Throwable) {
            fail("world-gate re-apply", t)
        }
    }

    /**
     * Pushes the command map to every online player.
     *
     * Command registration is server-side state, but each client keeps a
     * *per-player* command tree for tab completion. Bukkit never rebuilds it when a
     * plugin is loaded at runtime, so a freshly loaded plugin's commands stay
     * invisible in tab completion until something else happens to invalidate the
     * client map (a gamemode switch, a rejoin, a `/reload`).
     */
    private fun syncPlayerCommands() {
        try {
            Bukkit.getOnlinePlayers().forEach { it.updateCommands() }
        } catch (t: Throwable) {
            fail("player command sync", t)
        }
    }

    fun availableJars(): List<String> {
        val loaded = Bukkit.getPluginManager().plugins.mapNotNull { pluginFile(it)?.name }.toSet()
        return removableJars().filterNot { it in loaded }
    }

    fun removableJars(): List<String> = jars.installed().map { it.name }

    fun remove(fileName: String, force: Boolean = false): Outcome = sync("remove", fileName) {
        val file = jars.installed(fileName) ?: return@sync invalidJar(fileName)
        val name = jars.name(file) ?: return@sync invalidJar(fileName)
        val loaded = Bukkit.getPluginManager().plugins.firstOrNull {
            pluginFile(it)?.canonicalFile == file || it.name.equals(name, true)
        }
        if (loaded != null) {
            if (protected(loaded)) return@sync blocked(name)
            if (sourceJar(loaded) != file)
                return@sync Outcome(name, false, "Could not confirm the active jar. Remove unused versions offline.")
            if (!force) return@sync Outcome(name, false, "Loaded plugin. Use --force to unload it before removal.")
            val unloaded = unloadNow(loaded.name, force = true)
            if (!unloaded.ok) return@sync Outcome(name, false, "Unload incomplete. Jar kept.")
        }
        if (jars.name(file) != name || !deleteJar(file))
            return@sync Outcome(name, false, "Could not remove jar. Check the file and permissions.")
        Outcome(name, true, "removed plugins/$fileName")
    }

    private fun deleteJar(file: File): Boolean = try {
        file.delete()
    } catch (_: SecurityException) {
        false
    }

    /** Full teardown. By default refuses when an enabled plugin depends on [target]. */
    fun unload(name: String, force: Boolean = false): Outcome = sync("unload", name) {
        unloadNow(name, force)
    }

    private fun unloadNow(name: String, force: Boolean): Outcome {
        val graph = graph()
        val target = graph.resolve(name) ?: return Outcome(name, false, "No such plugin")
        if (protected(target) || graph.dependentsOf(target, false).any { it.isEnabled && protected(it) })
            return blocked(name)
        debug { "unload($name) starting" }

        val blocking = graph.dependentsOf(target).filter { it.isEnabled }
        if (blocking.isNotEmpty() && !force) {
            return Outcome(
                name, false,
                "Blocked by ${blocking.size} enabled dependent(s): " +
                    blocking.joinToString(", ") { it.name },
                blockedDependents = blocking.map { it.name }
            )
        }

        val snapshot = reseat.snapshotFor(target.name)
        rememberServices(target, snapshot)
        val report = pipeline.unload(target, snapshot)
        val reseatReport = reseatSafely(snapshot, exclude = setOf(target))
        reapplyGate()
        syncPlayerCommands()

        return Outcome(
            name, report.ok,
            buildSummary("unloaded", report, reseatReport), report,
            reseatReport = reseatReport
        )
    }

    /** Only enable a fresh plugin once its required dependencies are already running. */
    fun load(fileName: String): Outcome = sync("load", fileName) {
        loadNow(fileName)
    }

    private fun loadNow(fileName: String): Outcome {
        val file = jars.installed(fileName) ?: return invalidJar(fileName)
        val descriptor = jars.descriptor(file) ?: return invalidJar(fileName)
        val expected = descriptor.name
        val graph = graph()
        if (graph.resolveDependency(expected) != null)
            return Outcome(expected, false, "Already registered. Use reload or restart the server.")
        checkDependencies(graph, expected, descriptor.depend)?.let { return it }

        val loaded = try {
            loadJar(file, expected)
        } catch (t: Throwable) {
            plugin.logger.severe("Load failed for $fileName: ${t.message}")
            return Outcome(fileName, false, "Load failed. Check the server log.")
        } ?: return Outcome(fileName, false, "Server rejected $fileName (see console)")

        try {
            if (!loaded.isEnabled) Bukkit.getPluginManager().enablePlugin(loaded)
        } catch (t: Throwable) {
            plugin.logger.severe("Enable failed for ${loaded.name}: ${t.message}")
            return Outcome(loaded.name, false, "Enable failed. Check the server log.")
        }

        if (!loaded.isEnabled) {
            return Outcome(loaded.name, false, "Enable failed; plugin remains disabled (see console)")
        }
        repairAfterEnable(loaded)
        reapplyGate()
        syncPlayerCommands()
        return Outcome(loaded.name, loaded.isEnabled, "loaded ${loaded.description.version}")
    }

    fun enable(name: String): Outcome = sync("enable", name) {
        val graph = graph()
        val target = graph.resolve(name)
        if (target == null) {
            // An unload removes the plugin from the registry, so a subsequent
            // enable cannot resolve it by name. Fall back to loading its jar,
            // which makes unload -> enable behave like reload.
            val file = jars.resolve(name)
            if (file == null) return@sync Outcome(name, false, "No such plugin: $name")
            debug { "enable($name): not in registry; falling back to jar ${file.name}" }
            return@sync loadNow(file.name)
        }
        if (protected(target)) return@sync blocked(name)
        if (target.isEnabled) return@sync Outcome(name, true, "already enabled")

        // A registered disabled instance may already have a closed classloader, even if
        // Bukkit still accepts enablePlugin. Only explicit reloadjar can replace that instance.
        Outcome(name, false, "Cannot safely re-enable a disabled instance. Restart or use /sm pm reloadjar $name.")
    }

    fun disable(name: String): Outcome = sync("disable", name) {
        val graph = graph()
        val target = graph.resolve(name) ?: return@sync Outcome(name, false, "No such plugin")
        val affected = graph.dependentsOf(target).filter { it.isEnabled }
        if (protected(target) || affected.any(::protected)) return@sync blocked(name)
        if (!target.isEnabled) return@sync Outcome(name, true, "already disabled")

        val snapshot = reseat.snapshotFor(target.name)
        var failed = 0
        affected.forEach { dependent ->
            try {
                rememberServices(dependent, snapshot)
                Bukkit.getPluginManager().disablePlugin(dependent)
            } catch (t: Throwable) {
                failed++
                plugin.logger.warning("Disable failed for ${dependent.name}: ${t.message}")
            }
        }
        try {
            rememberServices(target, snapshot)
            Bukkit.getPluginManager().disablePlugin(target)
        } catch (t: Throwable) {
            failed++
            plugin.logger.warning("Disable failed for ${target.name}: ${t.message}")
        }

        reapplyGate()
        syncPlayerCommands()
        Outcome(name, failed == 0, "disabled target${if (failed > 0) ", $failed failure(s)" else ""}")
    }

    /**
     * Unload the target and its enabled dependents, then reload every jar in
     * dependency order. The dependent re-load is not optional: a plugin that
     * hard-depends on PAPI or Vault has classes loaded with the *old* dependency
     * classloader as its parent, and after that loader closes the dependent can no
     * longer resolve the library at all. Re-enabling it in place would not work;
     * its jar must be loaded fresh into a new classloader.
     *
     * With [jar] the target is reloaded from that file instead of its current
     * source jar, which is what makes a live upgrade to a *different* jar (new
     * version filename) possible: without it reload re-loads the jar path the
     * still-loaded plugin points at, i.e. the old version.
     */
    fun reload(name: String, dependentsToo: Boolean = true, jar: String? = null): Outcome = sync("reloadjar", name) {
        val graph = graph()
        val target = graph.resolve(name) ?: return@sync Outcome(name, false, "No such plugin")
        if (protected(target)) return@sync blocked(name)
        debug { "reload($name) starting (dependentsToo=$dependentsToo${jar?.let { ", jar=$it" } ?: ""})" }

        // Hard dependents break outright when the target's classloader closes, so
        // they must be torn down with it. --keep-dependents means "do not touch
        // them", which is only safe when none exist.
        val hardDependents = graph.dependentsOf(target, includeSoftDepend = false)
            .filter { it.isEnabled }
        if (hardDependents.any(::protected)) return@sync blocked(name)
        if (!dependentsToo && hardDependents.isNotEmpty()) {
            return@sync Outcome(
                name, false,
                "Refusing: enabled plugin(s) still hard-depend on it: " +
                    hardDependents.joinToString(", ") { it.name } +
                    ". Omit --keep-dependents, or unload them first."
            )
        }

        val teardown = hardDependents + target
        val files = LinkedHashMap<String, File>()
        for (candidate in teardown) {
            val file = if (candidate === target && jar != null) jars.installed(jar) else sourceJar(candidate)
            if (file == null) return@sync invalidJar(candidate.name)
            val descriptor = jars.descriptor(file) ?: return@sync invalidJar(candidate.name)
            if (descriptor.name != candidate.name) return@sync invalidJar(candidate.name)
            checkDependencies(graph, candidate.name, descriptor.depend)?.let { return@sync it }
            files[candidate.name] = file
        }
        val plan = graph.loadOrder(teardown, includeSoftDepend = false)
        if (plan.cycles.isNotEmpty()) return@sync Outcome(name, false, "Cannot reload cyclic dependencies")
        val reloadPlan = plan.ordered.filter { it in teardown }

        val snapshot = reloadSnapshot(target)
        val reports = LinkedHashMap<String, UnloadPipeline.Report>()
        for (candidate in teardown) {
            rememberServices(candidate, snapshot)
            val report = pipeline.unload(candidate, snapshot)
            reports[candidate.name] = report
            if (!report.loaderClosed) {
                reapplyGate()
                syncPlayerCommands()
                return@sync Outcome(name, false,
                    "Teardown stopped at ${candidate.name}. Restart before retrying.", pipelineReport = report)
            }
        }
        val failures = reports.values.flatMap { it.failures }
        val threads = reports.values.sumOf { it.threads.interrupted }
        val papi = reports.values.sumOf { it.papi.removed.size }

        var loadFailed = false
        val loaded = ArrayList<Plugin>()
        for (candidate in reloadPlan) {
            val jar = files.getValue(candidate.name)
            // Some plugins register children as part of enable. Never duplicate an existing registration.
            val restored = Bukkit.getPluginManager().getPlugin(candidate.name)
            if (restored != null) {
                if (restored !== candidate && restored.isEnabled) {
                    debug { "reload($name): ${candidate.name} was restored by its parent" }
                    loaded.add(restored)
                } else {
                    loadFailed = true
                    plugin.logger.severe("A stale registration blocked reload of ${candidate.name}. Restart required.")
                }
                continue
            }
            try {
                val descriptor = jars.descriptor(jar)
                check(descriptor != null && descriptor.name == candidate.name) { "Jar changed during reload" }
                // A provider may have failed to come back earlier in this same reload.
                val missing = this.graph().unavailableDependencies(descriptor.depend)
                check(missing.isEmpty()) { "Missing or disabled dependencies: ${missing.joinToString()}" }
                val p = loadJar(jar, candidate.name)
                    ?: throw IllegalStateException("Server rejected ${jar.name} (see console)")
                Bukkit.getPluginManager().enablePlugin(p)
                check(p.isEnabled) { "${p.name} remains disabled after enable (see console)" }
                loaded.add(p)
            } catch (t: Throwable) {
                loadFailed = true
                plugin.logger.severe("Reload failed for ${candidate.name}: ${t.message}")
            }
        }

        // Newly enabled plugins can also cache a retired service during startup.
        val reseatReport = reseatSafely(snapshot)
        if (reseatReport?.complete == true) {
            loaded.forEach { pendingServiceRepairs.remove(it.name.lowercase(Locale.ROOT)) }
        }
        scheduleServiceRepair(snapshot)
        reapplyGate()
        syncPlayerCommands()

        val summary = buildString {
            append(if (loadFailed) "reload failed; " else "reloaded ")
            append(loaded.joinToString(", ") { it.name })
            if (failures.isNotEmpty()) append(" with ${failures.size} teardown failure(s)")
            else if (!loadFailed && reseatReport?.complete == true) append(" cleanly")
            if (reseatReport?.complete != true) append("; service repair incomplete (follow-up passes scheduled)")
            if (threads > 0) append("; interrupted $threads thread(s)")
            if (papi > 0) append("; dropped $papi orphaned expansion(s)")
            if (reseatReport != null && reseatReport.changed) {
                append("; re-seated ${reseatReport.rewritten.size} service reference(s)")
            }
        }
        Outcome(name, !loadFailed && failures.isEmpty() && reseatReport?.complete == true, summary,
            reseatReport = reseatReport, reloaded = loaded.map { it.name })
    }

    private fun sourceJar(target: Plugin): File? {
        val file = pluginFile(target)?.absoluteFile
        if (file != null && file.parentFile == plugin.fileManager.pluginsDirectory.canonicalFile) return file
        // Paper may expose the remapped copy rather than the original.
        return jars.resolve(target.name)
    }

    private fun pluginFile(target: Plugin): File? = try {
        // Looked up on JavaPlugin itself: caching a method of the plugin's own class
        // would keep its classloader alive after the unload.
        val getFile = org.bukkit.plugin.java.JavaPlugin::class.java.getDeclaredMethod("getFile")
        getFile.isAccessible = true
        ((target as? org.bukkit.plugin.java.JavaPlugin)?.let { getFile.invoke(it) } as? File)?.takeIf { it.isFile }
    } catch (_: Throwable) {
        null
    }

    private fun buildSummary(
        verb: String,
        report: UnloadPipeline.Report,
        reseatReport: ServiceReseat.ReseatReport?
    ): String = buildString {
        append(verb)
        if (report.failures.isNotEmpty()) {
            append(" with ${report.failures.size} failure(s)")
            report.failures.take(5).forEach { append("; ${it.step}: ${it.detail}") }
        }
        if (report.threads.interrupted > 0) {
            append("; interrupted ${report.threads.interrupted} thread(s)")
        }
        if (report.papi.removed.isNotEmpty()) {
            append("; dropped ${report.papi.removed.size} expansion(s)")
        }
    }

    private fun sync(operation: String, target: String, action: () -> Outcome): Outcome {
        refusal(plugin, operation)?.let { return Outcome(target, false, it) }
        return try {
            lock.runExclusive(action)
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is ThreadDeath) throw t
            fail("Plugin $operation", t)
            Outcome(target, false, "Operation failed. Check the server log before retrying.")
        }
    }
}
