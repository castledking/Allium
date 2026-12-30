package codes.castled.ServerManager.commands

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.managers.EditorSessionManager.EditorSession
import codes.castled.ServerManager.sendMessage
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.entity.Player
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class SessionCommand(private val plugin: ServerManager) {
    private val manager get() = plugin.editorSessionManager
    private val legacy = LegacyComponentSerializer.legacySection()
    private fun text(value: String) = legacy.deserialize(value)
    private val divider get() = text("§8§m                                                ")
    private val date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z").withZone(ZoneId.systemDefault())

    fun visibleSessions(sender: CommandSender): List<EditorSession> = manager.activeSessions().filter {
        sender !is Player || sender.hasPermission("servermanager.admin") || it.playerUuid == sender.uniqueId
    }

    // Administrators can revoke other sessions, but may never take them over or approve edits.
    fun mayAccess(sender: CommandSender, session: EditorSession) = sender is ConsoleCommandSender ||
        sender is Player && session.playerUuid == sender.uniqueId && sender.hasPermission(session.permission)

    fun execute(sender: CommandSender, args: List<String>) {
        when (args.firstOrNull()?.lowercase() ?: "list") {
            "list" -> {
                val page = args.getOrNull(1)?.toIntOrNull() ?: if (args.size > 1) 0 else 1
                if (page < 1 || args.size > 2) sender.sendMessage("§cUsage: /sm session list [page]")
                else list(sender, page)
            }
            "close" -> {
                val token = args.getOrNull(1)
                if (token == null || args.size > 3) {
                    sender.sendMessage("§cUsage: /sm session close <token>")
                    return
                }
                val session = manager.activeSessions().firstOrNull { it.token == token }
                if (session == null) {
                    sender.sendMessage("§eThat session is already closed or expired.")
                    return
                }
                if (sender is Player && session.playerUuid != sender.uniqueId && !sender.hasPermission("servermanager.admin")) {
                    sender.sendMessage("§cYou may only close your own editor sessions.")
                    return
                }
                if (manager.closeSession(token)) sender.sendMessage("§aClosed ${session.playerName}'s editor session §8(${token.take(8)})§a.")
                if (args.size == 3) list(sender, args[2].toIntOrNull()?.coerceAtLeast(1) ?: 1)
            }
            else -> sender.sendMessage("§cUsage: /sm session <list [page]|open <id>|close <id>>")
        }
    }

    fun list(sender: CommandSender, requestedPage: Int) {
        val sessions = visibleSessions(sender)
        val pageSize = plugin.config.getInt("editor.sessions-per-page", 6).coerceIn(1, 20)
        val pages = maxOf(1, (sessions.size + pageSize - 1) / pageSize)
        val page = requestedPage.coerceIn(1, pages)
        sender.sendMessage(divider)
        sender.sendMessage(text("§b§lEditor sessions §8• §f${sessions.size} active"))
        if (sessions.isEmpty()) sender.sendMessage(text("§7No active sessions. Start one with §f/sm editor§7."))
        sessions.drop((page - 1) * pageSize).take(pageSize).forEach { session ->
            sender.sendMessage(row(sender, session, page))
        }
        sender.sendMessage(pagination(page, pages))
        sender.sendMessage(divider)
    }

    private fun action(label: String, command: String, hint: String): Component = text(label)
        .clickEvent(ClickEvent.runCommand("/sm $command"))
        .hoverEvent(HoverEvent.showText(text(hint)))

    internal fun reviewActions(token: String, count: Int = plugin.editorAuditManager.stagedCount(token),
                               trusted: Boolean = manager.isTrusted(token)): Component {
        val actions = Component.text()
        if (count > 0) {
            actions.append(action("§a[Apply $count]", "applyedits $token", "§7Apply every pending change in this session."))
                .append(action(" §c[Discard]", "discardedits $token", "§7Discard every pending change in this session."))
        }
        if (trusted) {
            actions.append(action(" §e[Require approval]", "untrusteditor $token", "§7Review future saves in chat."))
        } else if (count == 0) {
            actions.append(action("§a[Trust this session]", "trusteditor $token",
                "§7Apply queued and future changes immediately. Diffs still appear in chat."))
        }
        return actions.build()
    }

    internal fun row(sender: CommandSender, session: EditorSession, page: Int): Component {
        val trusted = manager.isTrusted(session.token)
        val pending = plugin.editorAuditManager.stagedCount(session.token)
        val path = session.openPath ?: session.basePath.ifEmpty { plugin.config.getString("panel.root", "plugins") + "/" }
        val hover = text("§b${session.playerName}'s editor session\n§7Player: §f${session.playerName}\n" +
            "§7UUID: §f${session.playerUuid}\n§7Created: §f${date.format(Instant.ofEpochMilli(session.createdAt))}\n" +
            "§7Last used: §f${date.format(Instant.ofEpochMilli(session.lastAccessed))}\n" +
            "§7Path: §f$path\n§7Saves: §f${if (trusted) "Apply immediately" else "Require approval"}\n" +
            "§7Pending changes: §f$pending\n§7Session: §f${session.token}")
        val item = text("§8 • ${if (trusted) "§a" else "§e"}${session.playerName} §7$path §8(${session.token.take(8)}) ")
            .hoverEvent(HoverEvent.showText(hover))
            .toBuilder()
        if (mayAccess(sender, session)) {
            item.append(action("§b[Open] ", "session open ${session.token}", "§7Request a new private login link."))
            if (pending > 0 || trusted) item.append(reviewActions(session.token, pending, trusted)).append(Component.space())
        }
        return item.append(action("§c[Close]", "session close ${session.token} $page",
            "§cClose this session\n§7Disconnects its editor and discards queued changes.")).build()
    }

    internal fun pagination(page: Int, pages: Int): Component {
        var previous = text(if (page > 1) "§b« Previous" else "§8« Previous")
        var next = text(if (page < pages) "§bNext »" else "§8Next »")
        if (page > 1) previous = previous.clickEvent(ClickEvent.runCommand("/sm session list ${page - 1}"))
            .hoverEvent(HoverEvent.showText(text("§7Go to page ${page - 1}")))
        if (page < pages) next = next.clickEvent(ClickEvent.runCommand("/sm session list ${page + 1}"))
            .hoverEvent(HoverEvent.showText(text("§7Go to page ${page + 1}")))
        return Component.empty().append(previous).append(text(" §8| §7Page §f$page§7/§f$pages §8| ")).append(next)
    }
}
