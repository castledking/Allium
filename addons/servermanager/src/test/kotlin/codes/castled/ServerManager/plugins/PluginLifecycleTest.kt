package codes.castled.ServerManager.plugins

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.FileManager
import codes.castled.ServerManager.plugins.world.WorldGate
import org.bukkit.Bukkit
import org.bukkit.permissions.Permission
import org.bukkit.plugin.*
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitScheduler
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.bukkit.configuration.file.YamlConfiguration
import java.util.logging.Logger

class PluginLifecycleTest {
    @TempDir lateinit var directory: File

    private fun jar(fileName: String, name: String, declarations: String = ""): File {
        val file = File(directory, fileName)
        JarOutputStream(file.outputStream()).use {
            it.putNextEntry(JarEntry("plugin.yml"))
            it.write("name: '$name'\nversion: 1.0\nmain: test.Sample\n$declarations".toByteArray())
            it.closeEntry()
        }
        return file
    }

    private fun scenario(loaderClosed: Boolean = true, check: (PluginLifecycle, PluginManager, Plugin, ServiceReseat, ServiceReseat.Snapshot) -> Unit) {
        val owner = mock(ServerManager::class.java)
        val files = mock(FileManager::class.java)
        val config = YamlConfiguration().apply {
            set("plugin-manager.lifecycle-enabled", true)
            set("plugin-manager.reloadjar-enabled", true)
        }
        `when`(owner.config).thenReturn(config)
        `when`(owner.fileManager).thenReturn(files)
        `when`(files.pluginsDirectory).thenReturn(directory)
        `when`(owner.logger).thenReturn(Logger.getLogger("LifecycleTest"))
        val target = mock(JavaPlugin::class.java)
        `when`(target.name).thenReturn("Sample")
        `when`(target.isEnabled).thenReturn(true)
        `when`(target.description).thenReturn(PluginDescriptionFile("Sample", "test", "test.Sample"))
        jar("Sample.jar", "Sample")
        val manager = mock(PluginManager::class.java)
        `when`(manager.plugins).thenReturn(arrayOf(target))
        val scheduler = mock(BukkitScheduler::class.java)
        val pipeline = mock(UnloadPipeline::class.java)
        val provider = Runnable {}
        val registration = RegisteredServiceProvider(Runnable::class.java, provider, ServicePriority.Normal, target)
        val snapshot = ServiceReseat.Snapshot(mapOf(Runnable::class.java to listOf(provider)), "Sample", listOf(registration))
        `when`(pipeline.unload(target, snapshot)).thenReturn(UnloadPipeline.Report("Sample", emptyList(),
            loaderClosed, ThreadDrain.Report(0, 0, emptyList()), PapiReseat.Report(false, emptyList(), 0)))
        val reseat = mock(ServiceReseat::class.java)
        `when`(reseat.snapshotFor("Sample")).thenReturn(snapshot)
        `when`(reseat.reseat(snapshot, emptySet())).thenReturn(
            ServiceReseat.ReseatReport(emptyList(), 0, 0, 0))
        `when`(reseat.reseat(snapshot, setOf(target))).thenReturn(
            ServiceReseat.ReseatReport(emptyList(), 0, 0, 0))
        mockStatic(Bukkit::class.java).use { bukkit ->
            bukkit.`when`<Boolean> { Bukkit.isPrimaryThread() }.thenReturn(true)
            bukkit.`when`<PluginManager> { Bukkit.getPluginManager() }.thenReturn(manager)
            bukkit.`when`<BukkitScheduler> { Bukkit.getScheduler() }.thenReturn(scheduler)
            bukkit.`when`<Collection<org.bukkit.entity.Player>> { Bukkit.getOnlinePlayers() }.thenReturn(emptyList())
            check(PluginLifecycle(owner, LifecycleLock(owner), pipeline, reseat, mock(WorldGate::class.java)),
                manager, target, reseat, snapshot)
        }
    }

    @Test fun `reload reports server rejection instead of claiming success`() = scenario { lifecycle, _, _, _, _ ->
        val outcome = lifecycle.reload("Sample", jar = "Sample.jar")
        assertFalse(outcome.ok)
        assertTrue(outcome.summary.contains("failed"))
    }

    @Test fun `reload reports a plugin whose onEnable left it disabled`() = scenario { lifecycle, manager, _, _, _ ->
        val replacement = mock(JavaPlugin::class.java)
        `when`(replacement.name).thenReturn("Sample")
        `when`(replacement.isEnabled).thenReturn(false)
        `when`(replacement.description).thenReturn(PluginDescriptionFile("Sample", "replacement", "test.Sample"))
        `when`(manager.loadPlugin(File(directory, "Sample.jar"))).thenReturn(replacement)
        val outcome = lifecycle.reload("Sample", jar = "Sample.jar")
        assertFalse(outcome.ok)
        assertFalse(outcome.reloaded.contains("Sample"))
    }

    @Test fun `separate unload and load repair consumers against the original provider`() = scenario { lifecycle, manager, _, reseat, snapshot ->
        assertTrue(lifecycle.unload("Sample").ok)
        val replacement = mock(JavaPlugin::class.java)
        `when`(replacement.name).thenReturn("Sample")
        `when`(replacement.isEnabled).thenReturn(true)
        `when`(replacement.description).thenReturn(PluginDescriptionFile("Sample", "replacement", "test.Sample"))
        `when`(manager.plugins).thenReturn(emptyArray(), arrayOf(replacement))
        `when`(manager.loadPlugin(File(directory, "Sample.jar"))).thenReturn(replacement)
        clearInvocations(reseat)
        assertTrue(lifecycle.load("Sample.jar").ok)
        verify(replacement).onLoad()
        verify(reseat).reseat(snapshot, emptySet())
        verify(reseat, never()).snapshotFor("Sample")
    }

    @Test fun `a registered disabled instance never reuses a closed loader`() =
        scenario { lifecycle, manager, target, reseat, _ ->
            assertTrue(lifecycle.disable("Sample").ok)
            `when`(target.isEnabled).thenReturn(false)
            clearInvocations(reseat)
            val result = lifecycle.enable("Sample")
            assertFalse(result.ok)
            assertTrue(result.summary.contains("reloadjar"))
            verify(manager, never()).enablePlugin(target)
            verify(manager, never()).loadPlugin(File(directory, "Sample.jar"))
            verifyNoInteractions(reseat)
        }

    @Test fun `explicit jar reload after disable repairs retired providers on a fresh instance`() =
        scenario { lifecycle, manager, target, reseat, original ->
            assertTrue(lifecycle.disable("Sample").ok)
            `when`(target.isEnabled).thenReturn(false)
            val replacement = mock(JavaPlugin::class.java)
            `when`(replacement.name).thenReturn("Sample")
            `when`(replacement.description).thenReturn(PluginDescriptionFile("Sample", "replacement", "test.Sample"))
            `when`(replacement.isEnabled).thenReturn(true)
            `when`(manager.loadPlugin(File(directory, "Sample.jar"))).thenReturn(replacement)
            `when`(reseat.snapshotFor("Sample")).thenReturn(ServiceReseat.Snapshot(emptyMap(), "Sample", emptyList()))
            assertTrue(lifecycle.reload("Sample").ok)
            verify(manager, never()).enablePlugin(target)
            verify(manager).enablePlugin(replacement)
            verify(reseat).reseat(original, emptySet())
        }

    @Test fun `enable by name still loads a fresh jar when no instance is registered`() =
        scenario { lifecycle, manager, _, _, _ ->
            val replacement = mock(JavaPlugin::class.java)
            `when`(replacement.name).thenReturn("Sample")
            `when`(replacement.description).thenReturn(PluginDescriptionFile("Sample", "replacement", "test.Sample"))
            `when`(replacement.isEnabled).thenReturn(false, true)
            `when`(manager.plugins).thenReturn(emptyArray())
            `when`(manager.loadPlugin(File(directory, "Sample.jar"))).thenReturn(replacement)
            assertTrue(lifecycle.enable("Sample").ok)
            verify(manager).enablePlugin(replacement)
        }

    @Test fun `disabled dependencies block fresh loads and replacement before any teardown`() =
        scenario { lifecycle, manager, target, reseat, _ ->
            val provider = mock(Plugin::class.java)
            val alias = PluginDescriptionFile("name: Vault\nversion: 1\nmain: test.Vault\nprovides: [Economy]".reader())
            `when`(provider.name).thenReturn("Vault")
            `when`(provider.description).thenReturn(alias)
            `when`(provider.isEnabled).thenReturn(false)
            val middle = mock(Plugin::class.java)
            val consumer = PluginDescriptionFile("name: Middle\nversion: 1\nmain: test.Middle\ndepend: [Economy]".reader())
            `when`(middle.name).thenReturn("Middle")
            `when`(middle.description).thenReturn(consumer)
            `when`(middle.isEnabled).thenReturn(true)
            `when`(manager.plugins).thenReturn(arrayOf(target, provider, middle))
            val fresh = jar("Fresh.jar", "Fresh", "depend: [Vault]")
            val upgrade = jar("Upgrade.jar", "Sample", "depend: [Middle]")
            assertFalse(lifecycle.load(fresh.name).ok)
            assertFalse(lifecycle.enable("Fresh").ok)
            val result = lifecycle.reload("Sample", jar = upgrade.name)
            assertFalse(result.ok)
            assertTrue(result.summary.contains("Economy"))
            verifyNoInteractions(reseat)
            verify(manager, never()).enablePlugin(provider)
            verify(manager, never()).loadPlugin(fresh)
            verify(manager, never()).loadPlugin(upgrade)
        }

    @Test fun `reload registers declared permissions before enable and preserves other owners`() =
        scenario { lifecycle, manager, _, _, _ ->
            val own = mock(Permission::class.java)
            val foreign = mock(Permission::class.java)
            val duplicate = mock(Permission::class.java)
            `when`(own.name).thenReturn("sample.command")
            `when`(foreign.name).thenReturn("shared")
            `when`(duplicate.name).thenReturn("shared")
            `when`(manager.getPermission("shared")).thenReturn(foreign)
            val descriptor = mock(PluginDescriptionFile::class.java)
            `when`(descriptor.permissions).thenReturn(listOf(own, duplicate))
            val replacement = mock(JavaPlugin::class.java)
            `when`(replacement.name).thenReturn("Sample")
            `when`(replacement.description).thenReturn(descriptor)
            `when`(replacement.isEnabled).thenReturn(true)
            `when`(manager.loadPlugin(File(directory, "Sample.jar"))).thenReturn(replacement)
            assertTrue(lifecycle.reload("Sample").ok)
            val order = inOrder(manager)
            order.verify(manager).addPermission(own)
            order.verify(manager).enablePlugin(replacement)
            verify(manager, never()).addPermission(duplicate)

            val pipeline = UnloadPipeline(mock(ServerManager::class.java), mock(PapiReseat::class.java),
                mock(ThreadDrain::class.java))
            `when`(manager.getPermission("sample.command")).thenReturn(own)
            pipeline.unregisterPermissions(replacement)
            verify(manager).removePermission(own)
            verify(manager, never()).removePermission(foreign)
            verify(manager, never()).removePermission(duplicate)
            verify(manager, never()).removePermission("shared")
        }

    @Test fun `mismatched replacement jar is rejected before teardown`() = scenario { lifecycle, manager, _, reseat, _ ->
        jar("wrong.jar", "Other")
        assertFalse(lifecycle.reload("Sample", jar = "wrong.jar").ok)
        verifyNoInteractions(reseat)
        verify(manager, never()).loadPlugin(File(directory, "wrong.jar"))
    }

    @Test fun `loaded jar needs deliberate force even on systems which permit deleting open files`() =
        scenario { lifecycle, _, _, reseat, _ ->
            assertFalse(lifecycle.remove("Sample.jar").ok)
            verifyNoInteractions(reseat)
            assertTrue(File(directory, "Sample.jar").exists())
        }

    @Test fun `never tear down Allium ServerManager or their required providers`() =
        scenario { lifecycle, manager, target, reseat, _ ->
            for (name in listOf("ALLIUM", "serverManager", "AlliumServerManager")) {
                val core = mock(JavaPlugin::class.java)
                `when`(core.name).thenReturn(name)
                `when`(core.isEnabled).thenReturn(true)
                val descriptor = PluginDescriptionFile("name: $name\nmain: test.Core\nversion: 1\ndepend: [Sample]".reader())
                `when`(core.description).thenReturn(descriptor)
                `when`(manager.plugins).thenReturn(arrayOf(target, core))
                jar("protected.jar", name)
                for (candidate in listOf(name, "Sample")) {
                    assertFalse(lifecycle.unload(candidate, true).ok)
                    assertFalse(lifecycle.disable(candidate).ok)
                    assertFalse(lifecycle.reload(candidate).ok)
                }
                assertFalse(lifecycle.remove("protected.jar", true).ok)
                assertFalse(lifecycle.load("protected.jar").ok)
                verify(manager, never()).disablePlugin(core)
                verifyNoInteractions(reseat)
            }
        }

    @Test fun `only unlinked regular jar files immediately in plugins can be operated on`() {
        val jars = PluginJars(directory)
        val real = jar("Sample.jar", "Sample")
        val link = File(directory, "Linked.jar")
        java.nio.file.Files.createSymbolicLink(link.toPath(), real.toPath())
        assertEquals("Sample", jars.name(real))
        for (path in listOf("../Sample.jar", "../${directory.name}/Sample.jar", real.path, "Linked.jar", "..\\Sample.jar"))
            assertNull(jars.installed(path))
        assertEquals(listOf(real), jars.installed())
        assertNull(jars.name(jar("Renamed.jar", "Allium")))
        assertNull(jars.name(File(directory, "bad.jar").apply { writeText("invalid") }))
    }

    @Test fun `provided names and transitive dependencies are torn down in dependency order`() {
        fun node(name: String, declaration: String): Plugin {
            val node = mock(Plugin::class.java)
            `when`(node.name).thenReturn(name)
            val description = PluginDescriptionFile("name: $name\nmain: test.Sample\nversion: 1\n$declaration".reader())
            `when`(node.description).thenReturn(description)
            return node
        }
        val root = node("Root", "provides: [Economy]")
        val child = node("Child", "depend: [Economy]")
        val leaf = node("Leaf", "depend: [Root, Child]")
        val optional = node("Optional", "softdepend: [Leaf]")
        val graph = DependencyGraph(listOf(leaf, root, optional, child))
        assertEquals(listOf(leaf, child), graph.dependentsOf(root, false))
        assertEquals(listOf(optional, leaf, child), graph.dependentsOf(root))
        assertEquals(listOf(root, child, leaf), graph.loadOrder(listOf(leaf)).ordered)
    }

    @Test fun `failed teardown never loads a second classloader`() =
        scenario(loaderClosed = false) { lifecycle, manager, _, _, _ ->
            val outcome = lifecycle.reload("Sample")
            assertFalse(outcome.ok)
            assertTrue(outcome.summary.contains("Restart"))
            verify(manager, never()).loadPlugin(File(directory, "Sample.jar"))
        }

    @Test fun `callback cannot begin another operation during a teardown`() {
        val owner = mock(ServerManager::class.java)
        val lock = LifecycleLock(owner)
        mockStatic(Bukkit::class.java).use { server ->
            server.`when`<Boolean> { Bukkit.isPrimaryThread() }.thenReturn(true)
            assertThrows(IllegalStateException::class.java) {
                lock.runExclusive { lock.runExclusive { fail<Unit>("Reentered lifecycle") } }
            }
            assertTrue(lock.runExclusive { true })
        }
    }

    @Test fun `region guard runs before lifecycle locks and file access`() {
        val owner = mock(ServerManager::class.java)
        `when`(owner.regionMode).thenReturn(true)
        val lock = mock(LifecycleLock::class.java)
        val pipeline = mock(UnloadPipeline::class.java)
        val reseat = mock(ServiceReseat::class.java)
        val gate = mock(WorldGate::class.java)
        val manager = PluginLifecycle(owner, lock, pipeline, reseat, gate)
        val jar = File(directory, "sample.jar")
        jar.writeText("untouched")
        listOf(manager.load(jar.name), manager.enable("sample"), manager.disable("sample"),
            manager.remove(jar.name, true), manager.unload("sample", true), manager.reload("sample")).forEach {
            assertFalse(it.ok)
            assertTrue(it.summary.contains("requires a restart"))
        }
        verifyNoInteractions(lock, pipeline, reseat, gate)
        verify(owner, never()).fileManager
        assertEquals("untouched", jar.readText())
    }
}
