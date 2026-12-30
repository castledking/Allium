package codes.castled.ServerManager.plugins

import org.bukkit.plugin.Plugin

/** Public integration boundaries that a walk from JavaPlugin cannot reach. */
internal object ServiceConsumerRoots {
    fun additional(target: Plugin): List<Any> = when {
        target.name.equals("Essentials", true) -> essentials(target)
        target.name.equals("PlaceholderAPI", true) -> expansions(target)
        else -> emptyList()
    }

    private fun essentials(target: Plugin): List<Any> {
        val layers = try {
            Class.forName("com.earth2me.essentials.economy.EconomyLayers", false, target.javaClass.classLoader)
        } catch (_: ClassNotFoundException) {
            // Older Essentials versions do not have the economy layer API.
            return emptyList()
        }
        // Do not call onServerLoad(): that reselects the backend and may select
        // Essentials' own Vault adapter, causing recursive balance calls.
        return listOfNotNull(layers.getMethod("getSelectedLayer").invoke(null))
    }

    fun expansions(target: Plugin): List<Any> {
        val manager = target.javaClass.getMethod("getLocalExpansionManager").invoke(target)
            ?: return emptyList()
        // PAPI owns external expansion classloaders. They are live consumers,
        // even though they are not Bukkit plugins or plugin-owned expansions.
        val expansions = manager.javaClass.getMethod("getExpansions").invoke(manager) as? Collection<*>
            ?: return emptyList()
        return expansions.filterNotNull()
    }
}
