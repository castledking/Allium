package codes.castled.ServerManager.commands

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.EditorPaths
import codes.castled.ServerManager.managers.EditorSessionManager.EditorSession
import codes.castled.ServerManager.sendMessage
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.command.*
import org.bukkit.entity.Player
import java.io.File
import java.nio.file.Files
import java.util.UUID

class ServerManagerCommand(private val plugin: ServerManager) : CommandExecutor, TabCompleter {
    private val sessions = SessionCommand(plugin)
    private val manager get() = plugin.editorSessionManager
    private val admin = "servermanager.admin"
    private val web = "servermanager.editor"
    private val console = "servermanager.console"
    private val skript = "servermanager.skript.editor"
    private val approvals = listOf("trusteditor", "untrusteditor", "applyedits", "discardedits")

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<String>): Boolean {
        if (sender is Player && !plugin.connection.ownsEntity(sender)) {
            plugin.logger.warning("Declined ServerManager command outside the player region")
            return true
        }
        val verb = args.firstOrNull()?.lowercase().orEmpty()
        val path = args.drop(1).joinToString(" ")
        when (verb) {
            "edit" -> {
                if (sender !is Player) sender.sendMessage("§cRun /sm edit in game or use /sm editor for a browser link.")
                else if (path.isEmpty()) plugin.guiManager.openFileSeeker(sender)
                else openInGame(sender, plugin.locationManager.getLocation(path) ?: path)
            }
            "editor", "files" -> open(sender, web, plugin.locationManager.getLocation(path) ?: path)
            "console" -> open(sender, console, "")
            "skript" -> if (path.equals("editor", true)) {
                val prefix = if (plugin.panel.settings.root == "server") "plugins/" else ""
                open(sender, skript, prefix + "Skript/scripts")
            } else sender.sendMessage("§e/sm skript editor")
            "session" -> if (args.getOrNull(1).equals("open", true)) {
                accessibleSession(sender, args, "session open", 2)?.let { announce(sender, it) }
            } else sessions.execute(sender, args.drop(1))
            "active" -> sessions.execute(sender, listOf("list") + args.drop(1))
            in approvals -> {
                val session = accessibleSession(sender, args, verb, 1) ?: return true
                when (verb) {
                    "trusteditor" -> {
                        val trusted = if (sender is Player) manager.trustSession(session.token, sender.uniqueId)
                            else manager.trustSessionAsConsole(session.token)
                        if (trusted) {
                            sender.sendMessage("§aSession trusted. Subsequent changes apply immediately.")
                            if (sender is Player) sender.sendMessage(sessions.reviewActions(session.token, count = 0, trusted = true))
                            if (plugin.editorAuditManager.stagedCount(path) > 0) plugin.editorAuditManager.applyStaged(path, sender)
                        } else sender.sendMessage("§eThat session is already closed or expired.")
                    }
                    "untrusteditor" -> {
                        if (manager.untrustSession(path)) sender.sendMessage("§aSaves will wait for /sm applyedits again.")
                        else sender.sendMessage("§eThat session already requires approval.")
                    }
                    "applyedits" -> plugin.editorAuditManager.applyStaged(path, sender)
                    "discardedits" -> {
                        val count = plugin.editorAuditManager.discardStaged(path, sender)
                        if (count == 0) sender.sendMessage("§eNo pending changes or approval already in progress.")
                        else sender.sendMessage("§aDiscarded $count change(s).")
                    }
                }
            }
            "loc", "location" -> location(sender, args)
            "favorite", "favorites" -> favorite(sender, args)
            else -> {
                sender.sendMessage("§bServerManager §8· §7/sm edit [folder|file]  §8· §7/sm favorites")
                if (sender.hasPermission(web)) sender.sendMessage("§e/sm editor [path|location] §7· Web file manager and texture studio")
                if (sender.hasPermission(console)) sender.sendMessage("§e/sm console §7· Live Minecraft console and files")
                if (sender.hasPermission(skript)) sender.sendMessage("§e/sm skript editor §7· Open scripts")
                if (sender.hasPermission(admin)) sender.sendMessage("§e/sm loc <list|editor|add|remove> §8· §e/editorperm <player> <*|**|-*>")
                sender.sendMessage("§e/sm session <list|open|close> §7· /sm active [page]")
                sender.sendMessage("§e/sm <applyedits|discardedits|trusteditor|untrusteditor> <id>")
            }
        }
        return true
    }

    private fun accessibleSession(sender: CommandSender, args: Array<String>, action: String, index: Int): EditorSession? {
        if (args.size != index + 1 || args[index].isBlank()) {
            sender.sendMessage("§cUsage: /sm $action <id>")
            return null
        }
        val session = manager.getSession(args[index])
        if (session == null) sender.sendMessage("§eThat session is already closed or expired.")
        else if (sessions.mayAccess(sender, session)) return session
        else sender.sendMessage("§cOnly the owner with the required permission or server console may do that.")
        return null
    }

    private fun deny(sender: CommandSender) = sender.sendMessage("§cYou don't have permission for that action.")

    private fun openInGame(player: Player, input: String) {
        val path = runCatching { EditorPaths.relative(input) }.getOrNull()
            ?: return player.sendMessage("§cInvalid file or folder.")
        fun allowed() = player.hasPermission(admin) || plugin.permissionManager.hasAccess(player.uniqueId, path)
        if (!allowed()) return deny(player)
        val files = plugin.fileManager
        plugin.tasks.file {
            val target = EditorPaths.resolve(files.baseDirectory, path)
            val folder = target?.isDirectory == true
            val file = target?.isFile == true
            plugin.tasks.owner(player, Runnable {
                when {
                    !allowed() -> deny(player)
                    folder -> plugin.guiManager.openFileSeeker(player, path)
                    file && files.isSupportedExtension(path) -> plugin.guiManager.openFileEditor(player, path)
                    file -> player.sendMessage("§cThis file type cannot be edited in game.")
                    else -> player.sendMessage("§cFile or folder not found.")
                }
            })
        }
    }

    private fun open(sender: CommandSender, permission: String, input: String) {
        if (!sender.hasPermission(permission)) return deny(sender)
        val root = plugin.fileManager.baseDirectory
        plugin.tasks.file {
            val result = runCatching {
                check(plugin.panel.settings.enabled) { "The panel is disabled. Review config.yml and restart." }
                val target = if (permission == skript) scriptsDirectory(root, input)
                    else EditorPaths.resolve(root, input)?.takeIf { it.exists() } ?: error("Path not found.")
                val folder = if (target.isDirectory) target else target.parentFile
                plugin.panel.start()
                folder.relativeTo(root).invariantSeparatorsPath to
                    target.takeIf { it.isFile }?.relativeTo(root)?.invariantSeparatorsPath
            }
            plugin.connection.onOwner(sender) {
                if (!plugin.isEnabled || sender is Player && !sender.isOnline) return@onOwner
                if (!sender.hasPermission(permission)) return@onOwner deny(sender)
                result.mapCatching { (path, file) ->
                    val session = manager.create((sender as? Player)?.uniqueId ?: UUID(0, 0), sender.name,
                        path, file, permission == console, permission)
                    announce(sender, session)
                    plugin.connection.alert("${sender.name} opened a ${if (session.console) "console" else "file"} session")
                }.onFailure { sender.sendMessage("§cCould not open the panel. ${it.message}") }
            }
        }
    }

    // A file named "scripts" must never widen the dedicated Skript session to its parent.
    internal fun scriptsDirectory(root: File, input: String): File {
        val path = EditorPaths.checked(root, input)
        if (Files.notExists(path)) Files.createDirectories(path)
        return EditorPaths.resolve(root, input)?.takeIf { it.isDirectory }
            ?: error("Skript scripts path must be a directory.")
    }

    private fun announce(sender: CommandSender, session: EditorSession) {
        val link = try {
            manager.getEditorPublicUrl(session.token)
        } catch (_: IllegalArgumentException) {
            return sender.sendMessage("§eThat session is already closed or expired.")
        }
        val title = if (session.console) "Open server console" else "Open file manager"
        if (sender is Player) {
            sender.sendMessage(Component.text("[$title]", NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(link))
                .hoverEvent(HoverEvent.showText(Component.text("Private, single-use link. Expires in 90 seconds."))))
            val mode = if (manager.isTrusted(session.token)) "Saves apply immediately." else "Review saves in chat."
            sender.sendMessage(Component.text("$mode Session ${session.token} ", NamedTextColor.GRAY)
                .append(sessions.reviewActions(session.token)))
        } else {
            sender.sendMessage("$title (private link valid for 90 seconds) $link")
            sender.sendMessage("§7Review with §f/sm applyedits ${session.token} §7or use §f/sm trusteditor ${session.token}")
        }
    }

    private fun location(sender: CommandSender, args: Array<String>) {
        if (!sender.hasPermission(admin)) return deny(sender)
        val name = args.getOrNull(2).orEmpty()
        val locations = plugin.locationManager
        when (args.getOrNull(1)?.lowercase()) {
            "editor" -> {
                if (args.size != 3) return sender.sendMessage("§e/sm loc editor <name>")
                val target = locations.getLocation(name) ?: return sender.sendMessage("§cLocation not found.")
                open(sender, web, target)
            }
            "list" -> {
                val saved = locations.getAllLocations()
                if (saved.isEmpty()) return sender.sendMessage("§eNo locations saved. Use /sm loc add <name> <folder>.")
                sender.sendMessage("§bSaved locations")
                saved.forEach { (key, path) -> sender.sendMessage("§e  $key §7→ §f$path") }
            }
            "add", "set", "create" -> {
                val path = args.drop(3).joinToString(" ")
                val file = EditorPaths.resolve(plugin.fileManager.baseDirectory, path)
                if (!name.matches(Regex("[a-zA-Z0-9_-]{1,40}")) || path.isBlank() || file?.isDirectory != true)
                    return sender.sendMessage("§c/sm loc add <name> <existing folder>")
                locations.addLocation(name, EditorPaths.relative(path))
                sender.sendMessage("§aSaved location $name.")
            }
            "remove", "delete" -> {
                if (!locations.locationExists(name)) return sender.sendMessage("§cLocation not found.")
                locations.removeLocation(name)
                sender.sendMessage("§aRemoved location $name.")
            }
            else -> sender.sendMessage("§e/sm loc <add|set|list|editor|remove> [name] [path]")
        }
    }

    private fun favorite(sender: CommandSender, args: Array<String>) {
        if (sender !is Player) return sender.sendMessage("§cFavorites are personal. Use /sm loc for shared locations.")
        val id = sender.uniqueId
        val favorites = plugin.favoriteManager
        val path = args.drop(2).joinToString(" ")
        val paths = favorites.getFavorites(id)
        when (args.getOrNull(1)?.lowercase() ?: "list") {
            "list" -> return sender.sendMessage("§bFavorites §7" + paths.joinToString().ifEmpty { "Use /sm favorite add <path>" })
            "clear" -> favorites.clearFavorites(id)
            "remove" -> favorites.removeFavorite(id, path)
            "add" -> {
                val target = runCatching { EditorPaths.relative(path) }.getOrNull()
                if (target.isNullOrBlank() || !sender.hasPermission(web) && !sender.hasPermission(admin) &&
                    !plugin.permissionManager.hasAccess(id, target)) return deny(sender)
                if (EditorPaths.resolve(plugin.fileManager.baseDirectory, target)?.exists() != true)
                    return sender.sendMessage("§cChoose an existing file or directory.")
                favorites.addFavorite(id, target)
            }
            "open" -> {
                if (path !in paths) return sender.sendMessage("§cUnknown favorite.")
                if (sender.hasPermission(web)) return open(sender, web, path)
                return openInGame(sender, path)
            }
            else -> return sender.sendMessage("§e/sm favorite <add|open|remove|clear|list> [path]")
        }
        sender.sendMessage("§aFavorites updated.")
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<String>): List<String> {
        val verb = args.firstOrNull()?.lowercase()
        val prefix = args.lastOrNull().orEmpty()
        val choices = when (args.size) {
            0, 1 -> buildList {
                addAll(listOf("edit", "session", "active", "favorite") + approvals)
                if (sender.hasPermission(admin)) add("loc")
                if (sender.hasPermission(web)) addAll(listOf("editor", "files"))
                if (sender.hasPermission(console)) add("console")
                if (sender.hasPermission(skript)) add("skript")
            }
            2 -> when (verb) {
                in approvals -> manager.activeSessions().filter { sessions.mayAccess(sender, it) }.map { it.token }
                "edit", "editor", "files" -> if (sender.hasPermission(web) || sender.hasPermission(admin))
                    EditorPaths.completeDirectories(plugin.fileManager.baseDirectory, prefix) + plugin.locationManager.getAllLocations().keys else emptyList()
                "session" -> listOf("list", "open", "close")
                "skript" -> listOf("editor")
                "loc", "location" -> if (sender.hasPermission(admin))
                    listOf("add", "create", "set", "list", "editor", "remove", "delete") else emptyList()
                "favorite", "favorites" -> listOf("add", "remove", "list", "clear", "open")
                else -> emptyList()
            }
            3 -> when (verb) {
                "session" -> when (args[1].lowercase()) {
                    "open" -> manager.activeSessions().filter { sessions.mayAccess(sender, it) }.map { it.token }
                    "close" -> sessions.visibleSessions(sender).map { it.token }
                    else -> emptyList()
                }
                "loc", "location" -> if (sender.hasPermission(admin) && args[1].lowercase() in listOf("remove", "delete", "set", "editor"))
                    plugin.locationManager.getAllLocations().keys.toList() else emptyList()
                "favorite", "favorites" -> if (sender is Player) plugin.favoriteManager.getFavorites(sender.uniqueId) else emptyList()
                else -> emptyList()
            }
            else -> emptyList()
        }
        return choices.distinct().filter { it.startsWith(prefix, ignoreCase = true) }
    }
}
