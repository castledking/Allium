package codes.castled.ServerManager.commands

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.plugins.PluginLifecycle
import codes.castled.ServerManager.plugins.isProtectedPlugin
import org.bukkit.Bukkit
import org.bukkit.command.Command
import org.bukkit.command.CommandExecutor
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.command.TabCompleter
import org.bukkit.entity.Player

/** The outer command handles inspection and the public reload API. Only reloadjar replaces a classloader. */
class PluginManagerCommand(private val plugin: ServerManager) : CommandExecutor, TabCompleter {
    private val lifecycle get() = plugin.pluginLifecycle

    private companion object {
        const val LIFECYCLE = "allium.servermanager.lifecycle"
        const val RELOAD_JAR = "allium.servermanager.reloadjar"
        const val WORLDS = "allium.servermanager.worlds"
        val aliases = mapOf("ld" to "load", "e" to "enable", "d" to "disable",
            "u" to "unload", "rm" to "remove", "w" to "world")
        val mutations = listOf("load", "enable", "disable", "unload", "remove", "reloadjar")
    }

    private fun action(args: Array<out String>): String {
        val key = args.firstOrNull()?.lowercase().orEmpty()
        return aliases[key] ?: key
    }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>) =
        execute(sender, args)

    fun execute(sender: CommandSender, args: Array<out String>): Boolean {
        val action = action(args)
        if (sender !is Player && sender !is ConsoleCommandSender)
            return reply(sender, "§cOnly players and the server console can manage plugins.")
        if (args.isEmpty() || action == "help") {
            if (sender.hasPermission(WORLDS)) {
                sender.sendMessage("§7/sm pm world status|reload|<plugin> <worlds...|:ignore>")
            }
            if (sender.hasPermission(LIFECYCLE)) {
                sender.sendMessage("§7/sm pm debug")
                val refusal = PluginLifecycle.refusal(plugin, "load")
                if (refusal != null) return reply(sender, "§7$refusal")
                sender.sendMessage("§7/sm pm load <jar> | enable|disable <plugin>")
                sender.sendMessage("§7/sm pm unload <plugin> [--force] | remove <jar> [--force]")
                if (sender.hasPermission(RELOAD_JAR) && PluginLifecycle.refusal(plugin, "reloadjar") == null) {
                    sender.sendMessage("§e/sm pm reloadjar <plugin> [--keep-dependents] [--jar <file>] replaces live classloaders.")
                }
            }
            return true
        }
        if (action == "world") {
            if (!sender.hasPermission(WORLDS)) return denied(sender)
            val name = args.getOrNull(1)
            when {
                name.equals("status", true) && args.size == 2 -> plugin.worldGate.gateStatus().forEach(sender::sendMessage)
                (name.equals("on", true) || name.equals("reload", true)) && args.size == 2 -> plugin.worldGate.update(sender)
                name != null && args.size > 2 -> plugin.worldGate.update(sender, name, args.drop(2).joinToString(" "))
                else -> return usage(sender, "world status|reload|<plugin> <:ignore|world|g:group|prefix*|*suffix>...")
            }
            return true
        }
        if (!sender.hasPermission(LIFECYCLE) || (action == "reloadjar" && !sender.hasPermission(RELOAD_JAR)))
            return denied(sender)
        if (action == "debug") {
            plugin.debugLifecycle = !plugin.debugLifecycle
            return reply(sender, "§7Plugin manager debug logging ${if (plugin.debugLifecycle) "ON" else "OFF"}")
        }
        if (action !in mutations) return usage(sender, "<load|enable|disable|unload|remove|reloadjar|world|debug>")
        val refusal = PluginLifecycle.refusal(plugin, action)
        if (refusal != null) return reply(sender, "§c$refusal")
        val target = args.getOrNull(1)
        if (target.isNullOrBlank() || target.startsWith("--")) return usage(sender, "$action <plugin or jar>")
        val outcome = when (action) {
            "remove", "unload" -> {
                val force = args.size == 3 && args[2].equals("--force", true)
                if (args.size != 2 && !force) return usage(sender, "$action <target> [--force]")
                if (action == "remove") lifecycle.remove(target, force) else lifecycle.unload(target, force)
            }
            "reloadjar" -> {
                var keep = false
                var jar: String? = null
                var i = 2
                while (i < args.size) {
                    val flag = args[i++].lowercase()
                    when {
                        flag == "--keep-dependents" && !keep -> keep = true
                        flag == "--jar" && jar == null && i < args.size && !args[i].startsWith("--") -> jar = args[i++]
                        else -> return usage(sender, "reloadjar <plugin> [--keep-dependents] [--jar <file>]")
                    }
                }
                sender.sendMessage("§eReplacing plugin classloaders can leave stale services or require a restart.")
                lifecycle.reload(target, !keep, jar)
            }
            else -> {
                if (args.size != 2) return usage(sender, "$action <target>")
                when (action) {
                    "load" -> lifecycle.load(target)
                    "enable" -> lifecycle.enable(target)
                    else -> lifecycle.disable(target)
                }
            }
        }
        val label = outcome.plugin.takeIf { it.matches(Regex("[A-Za-z0-9_.+-]{1,128}")) } ?: "plugin"
        plugin.connection.alert("${sender.name} requested $action for $label (${if (outcome.ok) "completed" else "failed"}).")
        sender.sendMessage("${if (outcome.ok) "§a" else "§c"}$label: ${outcome.summary}")
        outcome.reseatReport?.rewritten?.take(8)?.forEach { sender.sendMessage("§8  ↳ §7$it") }
        outcome.reseatReport?.unresolved?.take(8)?.forEach { sender.sendMessage("§c  ↳ $it") }
        return true
    }

    private fun denied(sender: CommandSender) = reply(sender, "§cNo permission.")
    private fun usage(sender: CommandSender, detail: String) = reply(sender, "§cUsage: /sm pm $detail")
    private fun reply(sender: CommandSender, message: String): Boolean {
        sender.sendMessage(message)
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>) =
        complete(sender, args)

    fun complete(sender: CommandSender, args: Array<out String>, snapshot: List<String> = emptyList()): MutableList<String> {
        if (sender !is Player && sender !is ConsoleCommandSender) return mutableListOf()
        val options = mutableListOf<String>()
        if (sender.hasPermission(WORLDS)) options.add("world")
        if (sender.hasPermission(LIFECYCLE)) {
            options.add("debug")
            if (PluginLifecycle.refusal(plugin, "load") == null) {
                options.addAll(mutations.dropLast(1))
                if (sender.hasPermission(RELOAD_JAR) && PluginLifecycle.refusal(plugin, "reloadjar") == null)
                    options.add("reloadjar")
            }
        }
        val action = action(args)
        val candidates = when {
            args.size <= 1 -> options
            action !in options || action == "debug" -> emptyList()
            action == "world" && args.size == 2 -> listOf("status", "reload") +
                if (plugin.regionMode) snapshot.filterNot(::isProtectedPlugin) else pluginNames()
            action == "world" -> listOf(":ignore", "g:lobby")
            args.size == 2 && action == "load" -> lifecycle.availableJars()
            args.size == 2 && action == "remove" -> lifecycle.removableJars()
            args.size == 2 -> pluginNames()
            action == "reloadjar" && args[args.lastIndex - 1].equals("--jar", true) -> lifecycle.removableJars()
            action == "reloadjar" -> listOf("--jar", "--keep-dependents").filter { it !in args.dropLast(1) }
            (action == "remove" || action == "unload") && args.size == 3 -> listOf("--force")
            else -> emptyList()
        }
        return candidates.filter { it.startsWith(args.lastOrNull().orEmpty(), true) }.toMutableList()
    }

    private fun pluginNames(): List<String> {
        if (plugin.regionMode || !Bukkit.isPrimaryThread()) return emptyList()
        return Bukkit.getPluginManager().plugins.map { it.name }.filterNot(::isProtectedPlugin)
    }
}
