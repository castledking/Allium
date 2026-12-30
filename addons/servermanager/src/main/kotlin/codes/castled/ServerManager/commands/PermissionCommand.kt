package codes.castled.ServerManager.commands

import codes.castled.ServerManager.ServerManager
import org.bukkit.Bukkit
import org.bukkit.command.Command
import org.bukkit.command.CommandExecutor
import org.bukkit.command.CommandSender
import org.bukkit.command.TabCompleter
import org.bukkit.entity.Player
import java.util.*

class PermissionCommand(private val plugin: ServerManager) : CommandExecutor, TabCompleter {

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<String>): Boolean {
        if (!sender.hasPermission("servermanager.admin")) {
            sender.sendMessage("§cYou don't have permission to use this command.")
            return true
        }

        if (args.size < 2) {
            sender.sendMessage("§cUsage: /editorperm <player> [* | ** | -* | <path>]")
            return true
        }

        val targetName = args[0]
        val target = Bukkit.getPlayer(targetName)
        if (target == null) {
            sender.sendMessage("§cPlayer '$targetName' not found.")
            return true
        }

        val action = args[1]
        val uuid = target.uniqueId
        val grantedBy = (sender as? Player)?.uniqueId

        when (action) {
            "*" -> {
                plugin.permissionManager.grantFullAccess(uuid, grantedBy)
                sender.sendMessage("§aGranted full access to all files for ${target.name}")
            }
            "**" -> {
                plugin.permissionManager.grantAccess(uuid, "*", "*", false, grantedBy)
                sender.sendMessage("§aGranted view access to all files for ${target.name}")
            }
            "-*" -> {
                plugin.permissionManager.revokeAllAccess(uuid)
                sender.sendMessage("§aRevoked all file access for ${target.name}")
            }
            else -> {
                if (args.size < 3) {
                    sender.sendMessage("§cUsage: /editorperm <player> <path> <permission> [edit]")
                    return true
                }
                val path = runCatching { codes.castled.ServerManager.editor.EditorPaths.relative(args[1]) }.getOrNull()
                if (path.isNullOrBlank() || path == "*") {
                    sender.sendMessage("§cEnter a path under the editor root.")
                    return true
                }
                val permission = args[2]
                val canEdit = args.size > 3 && args[3].equals("edit", ignoreCase = true)

                plugin.permissionManager.grantAccess(uuid, path, permission, canEdit, grantedBy)
                sender.sendMessage("§aGranted $permission access to $path for ${target.name}${if (canEdit) " (with edit)" else ""}")
            }
        }
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<String>): List<String>? {
        return when (args.size) {
            1 -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0]) }
            2 -> listOf("*", "**", "-*").filter { it.startsWith(args[1]) }
            else -> emptyList()
        }
    }
}