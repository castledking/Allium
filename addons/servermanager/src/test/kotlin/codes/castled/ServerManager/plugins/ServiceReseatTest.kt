package codes.castled.ServerManager.plugins

import com.earth2me.essentials.economy.EconomyLayers
import codes.castled.ServerManager.ServerManager
import org.bukkit.Bukkit
import org.bukkit.plugin.*
import org.bukkit.plugin.java.JavaPlugin
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import java.util.logging.Logger

class ServiceReseatTest {
    interface Balance { fun balance(): Int }
    class Provider(private val amount: Int) : Balance {
        var closed = false
        override fun balance() = if (closed) 0 else amount
    }
    class Layer(var adapter: Balance) { fun balance() = adapter.balance() }
    class Expansion(val economyHook: Layer)
    class ExpansionManager(val expansions: Map<String, Expansion>) {
        fun getExpansions(): Collection<Expansion> = expansions.values
    }
    open class PapiPlugin : JavaPlugin() {
        @JvmField var manager: ExpansionManager? = null
        fun getLocalExpansionManager() = manager
    }
    open class ConsumerPlugin : JavaPlugin() {
        @JvmField var opaqueCollection: Collection<Any>? = null
        @JvmField var layer: Layer? = null
        @JvmField var registration: RegisteredServiceProvider<Balance>? = null
    }

    private fun <T : Plugin> named(type: Class<T>, name: String): T = mock(type).also {
        `when`(it.name).thenReturn(name)
        `when`(it.isEnabled).thenReturn(true)
        `when`(it.logger).thenReturn(Logger.getLogger(name))
    }

    private fun scenario(block: (ServiceReseat, (List<RegisteredServiceProvider<Balance>>) -> Unit,
                                 Plugin, Plugin, PapiPlugin, ConsumerPlugin) -> Unit) {
        val own = named(ServerManager::class.java, "ServerManager")
        val allium = named(JavaPlugin::class.java, "Allium")
        val essentials = named(JavaPlugin::class.java, "Essentials")
        val papi = named(PapiPlugin::class.java, "PlaceholderAPI")
        val consumer = named(ConsumerPlugin::class.java, "Consumer")
        `when`(papi.getLocalExpansionManager()).thenAnswer { papi.manager }
        val plugins = listOf(own, allium, essentials, papi, consumer)
        val manager = mock(PluginManager::class.java)
        `when`(manager.plugins).thenReturn(plugins.toTypedArray())
        `when`(manager.getPlugin("PlaceholderAPI")).thenReturn(papi)
        val services = mock(ServicesManager::class.java)
        var registrations = emptyList<RegisteredServiceProvider<Balance>>()
        `when`(services.getRegistrations(Balance::class.java)).thenAnswer { registrations }
        `when`(services.knownServices).thenAnswer { listOf(Balance::class.java) }
        for (p in plugins) {
            `when`(services.getRegistrations(p)).thenAnswer { registrations.filter { it.plugin === p } }
        }
        mockStatic(Bukkit::class.java).use { bukkit ->
            bukkit.`when`<PluginManager> { Bukkit.getPluginManager() }.thenReturn(manager)
            bukkit.`when`<ServicesManager> { Bukkit.getServicesManager() }.thenReturn(services)
            try {
                block(ServiceReseat(own), { registrations = it }, allium, essentials, papi, consumer)
            } finally { EconomyLayers.selectedLayer = null }
        }
    }

    private fun reg(provider: Balance, owner: Plugin) =
        RegisteredServiceProvider(Balance::class.java, provider, ServicePriority.Normal, owner)

    @Test fun `unreadable collection does not discard holders or stop sibling traversal`() = scenario { repair, set, allium, _, _, consumer ->
        consumer.opaqueCollection = object : AbstractCollection<Any>() {
            override val size: Int get() = throw UnsupportedOperationException()
            override fun iterator(): Iterator<Any> = throw UnsupportedOperationException()
        }
        val old = Provider(8)
        consumer.layer = Layer(old)
        set(listOf(reg(old, allium)))
        val before = repair.snapshotFor("Allium")
        val fresh = Provider(8)
        set(listOf(reg(fresh, allium)))
        val report = repair.reseat(before)
        assertSame(fresh, consumer.layer!!.adapter)
        assertTrue(report.complete)
        assertTrue(report.limitedScans.any { it.contains("Consumer") })
    }

    @Test fun `Essentials static layer reaches the new provider after the old pool closes`() = scenario { repair, set, allium, _, _, _ ->
        val old = Provider(37380292)
        set(listOf(reg(old, allium)))
        val layer = Layer(old)
        EconomyLayers.selectedLayer = layer
        val before = repair.snapshotFor("Allium")
        old.closed = true
        val fresh = Provider(37380292)
        set(listOf(reg(fresh, allium)))
        repair.reseat(before)
        assertEquals(37380292, layer.balance())
        assertSame(fresh, layer.adapter)
    }

    @Test fun `external PAPI vault expansion survives but its cached provider is repaired`() = scenario { repair, set, allium, _, papi, _ ->
        val old = Provider(158953)
        set(listOf(reg(old, allium)))
        val expansion = Expansion(Layer(old))
        papi.manager = ExpansionManager(mapOf("vault" to expansion))
        val before = repair.snapshotFor("Allium")
        old.closed = true
        val fresh = Provider(158953)
        set(listOf(reg(fresh, allium)))
        repair.reseat(before)
        assertEquals(158953, expansion.economyHook.balance())
        assertSame(expansion, papi.manager!!.expansions["vault"])
    }

    @Test fun `dependent provider retains its owner when reload changes service order`() = scenario { repair, set, allium, essentials, _, consumer ->
        val old = Provider(8)
        set(listOf(reg(old, essentials)))
        consumer.layer = Layer(old)
        val before = repair.snapshotFor("Allium")
        val unrelated = Provider(90)
        val fresh = Provider(8)
        set(listOf(reg(unrelated, allium), reg(fresh, essentials)))
        repair.reseat(before)
        assertSame(fresh, consumer.layer!!.adapter)
    }

    @Test fun `registration holders receive the current registration including its metadata`() = scenario { repair, set, allium, _, _, consumer ->
        val old = reg(Provider(8), allium)
        consumer.registration = old
        set(listOf(old))
        val before = repair.snapshotFor("Allium")
        val fresh = reg(Provider(8), allium)
        set(listOf(fresh))
        repair.reseat(before)
        assertSame(fresh, consumer.registration)
        assertNotSame(fresh.provider, old.provider, "Do not mutate the retired registration")
    }

    @Test fun `missing owner is reported and never replaced by a competing economy`() = scenario { repair, set, allium, essentials, _, consumer ->
        val old = Provider(8)
        consumer.layer = Layer(old)
        set(listOf(reg(old, allium)))
        val before = repair.snapshotFor("Allium")
        set(listOf(reg(Provider(90), essentials)))
        val report = repair.reseat(before)
        assertFalse(report.complete)
        assertTrue(report.unresolved.any { it.contains("Allium") })
        assertSame(old, consumer.layer!!.adapter)
    }

    @Test fun `delayed provider can be repaired with the same snapshot on a later tick`() = scenario { repair, set, allium, _, _, consumer ->
        val old = Provider(8)
        consumer.layer = Layer(old)
        set(listOf(reg(old, allium)))
        val before = repair.snapshotFor("Allium")
        set(emptyList())
        assertFalse(repair.reseat(before).complete)
        val fresh = Provider(8)
        set(listOf(reg(fresh, allium)))
        assertTrue(repair.reseat(before).complete)
        assertSame(fresh, consumer.layer!!.adapter)
        assertFalse(repair.reseat(before).changed, "Repeated repair must be idempotent")
    }

    @Test fun `healthy cached providers remain on their chosen backend`() = scenario { repair, set, allium, essentials, _, consumer ->
        val chosen = Provider(8)
        val competing = Provider(90)
        consumer.layer = Layer(chosen)
        set(listOf(reg(chosen, allium), reg(competing, essentials)))
        val before = repair.snapshotFor("Allium")
        set(listOf(reg(competing, essentials), reg(chosen, allium)))
        assertFalse(repair.reseat(before).changed)
        assertSame(chosen, consumer.layer!!.adapter)
    }

    @Test fun `one broken integration does not stop other consumer repairs`() = scenario { repair, set, allium, _, papi, consumer ->
        val old = Provider(8)
        consumer.layer = Layer(old)
        set(listOf(reg(old, allium)))
        val before = repair.snapshotFor("Allium")
        `when`(papi.getLocalExpansionManager()).thenThrow(IllegalStateException("unavailable"))
        val fresh = Provider(8)
        set(listOf(reg(fresh, allium)))
        val report = repair.reseat(before)
        assertSame(fresh, consumer.layer!!.adapter)
        assertFalse(report.complete)
        assertTrue(report.unresolved.any { it.contains("PlaceholderAPI") })
    }


    @Test fun `a known integration stranded by an earlier reload is recovered`() = scenario { repair, set, allium, _, papi, _ ->
        val name = "com.earth2me.essentials.economy.ReloadedBalance"
        val freshClass = Class.forName(name)
        val oldLoader = object : ClassLoader(freshClass.classLoader) {
            override fun loadClass(requested: String, resolve: Boolean): Class<*> {
                if (requested != name) return super.loadClass(requested, resolve)
                val bytes = freshClass.getResourceAsStream("ReloadedBalance.class")!!.readAllBytes()
                return defineClass(requested, bytes, 0, bytes.size)
            }
        }
        val old = oldLoader.loadClass(name).getConstructor().newInstance() as Balance
        val fresh = freshClass.getConstructor().newInstance() as Balance
        papi.manager = ExpansionManager(mapOf("vault" to Expansion(Layer(old))))
        EconomyLayers.selectedLayer = Layer(old)
        set(listOf(reg(fresh, allium)))
        // The old provider is already absent from the registry at snapshot time.
        val snapshot = repair.snapshotFor("Allium")
        val report = repair.reseat(snapshot)
        assertTrue(report.complete)
        assertSame(fresh, (EconomyLayers.selectedLayer as Layer).adapter)
        assertSame(fresh, papi.manager!!.expansions["vault"]!!.economyHook.adapter)
    }

}
