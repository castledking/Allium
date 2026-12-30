package codes.castled.ServerManager.editor

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.sendMessage
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Audits every editor operation and gates the mutating ones.
 *
 * Trusted sessions (`/sm trusteditor <token>`) apply changes straight away; untrusted
 * sessions stage them until the session owner or console runs `/sm applyedits <token>`.
 * Owners see the full diff. Other administrators receive summaries without file contents.
 */
class EditorAuditManager(private val plugin: ServerManager) {

    companion object {
        /** Diff lines shown inline in chat before spilling into the hover text. */
        private const val MAX_CHAT_LINES = 12

        /** Diff lines kept in the hover tooltip. */
        private const val MAX_HOVER_LINES = 60

        /** Longest rendered line before it is ellipsised. */
        private const val MAX_LINE_WIDTH = 90

        /** Largest uploaded file we will try to diff as text. */
        private const val MAX_UPLOAD_DIFF_BYTES = 128 * 1024

        /** Largest image (in pixels) whose changed pixels are counted for the audit message. */
        private const val MAX_AUDIT_PIXELS = 2048L * 2048L

        private const val ADMIN_PERMISSION = "servermanager.admin"
        private val RULE = "§8§m" + " ".repeat(48)
    }

    private val legacy = LegacyComponentSerializer.legacySection()

    private val ops = EditorFileOps(plugin)

    private val staged = ConcurrentHashMap<String, List<StagedOperation>>()
    private val applying = ConcurrentHashMap.newKeySet<String>()
    private val lastReminder = ConcurrentHashMap<String, Long>()

    private class StagedOperation(
        val operation: EditorOperation,
        val summary: String,
        val versions: Map<String, String>
    ) {
        val bytes = versions.keys.sumOf { it.length * 2 + 256 } + when (operation) {
            is EditorOperation.Write -> operation.content.length * 2
            is EditorOperation.WriteBytes -> operation.data.size
            is EditorOperation.Upload -> operation.files.sumOf { it.data.size }
            else -> 0
        }
    }

    private class Rendered(val headline: String, val body: List<String>, val hover: List<String>, val stats: String)

    fun fileOps(): EditorFileOps = ops

    /** The same validation and preview run for trusted writes and the approval queue. */
    fun submit(token: String, operation: EditorOperation, expectedRevision: String? = null): JSONObject = synchronized(ops) {
        ops.safely {
            val manager = plugin.editorSessionManager
            val session = manager.getSession(token) ?: return@safely EditorLimits.failure("Session expired")
            val scope = session.basePath
            val path = if (operation is EditorOperation.ReplaceAll || operation is EditorOperation.ReplaceOne)
                ops.scoped(scope, operation.paths.single()) else null
            val (op, count) = ops.edit(operation, path?.let { stagedContent(token, it) })
            val plan = ops.prepare(op, scope)
            val pending = staged[token].orEmpty()
            val write = op is EditorOperation.Write || op is EditorOperation.WriteBytes
            val previous = if (write) pending.firstOrNull {
                (it.operation is EditorOperation.Write || it.operation is EditorOperation.WriteBytes) &&
                    it.versions.keys == plan.versions.keys
            } else null
            if (expectedRevision != null && expectedRevision != plan.versions.values.singleOrNull() ||
                previous != null && previous.versions != plan.versions) {
                return@safely EditorLimits.failure("File changed on disk. Refresh and review the changes.").put("conflict", true)
            }
            if (op.mutating && pending.any { it !== previous && it.versions.keys.any(plan.versions::containsKey) }) {
                return@safely EditorLimits.failure("An overlapping change is pending. Apply or discard it first.")
            }
            val rendered = render(op, plan)
            val response = JSONObject().put("success", true)
            if (count >= 0) response.put("count", count)
            if (rendered == null) {
                if (previous != null) synchronized(staged) {
                    require(token !in applying) { "Approval in progress" }
                    staged.computeIfPresent(token) { _, current -> (current - previous).ifEmpty { null } }
                }
                return@safely response.put("unchanged", true)
            }
            if (manager.getSession(token) !== session) return@safely EditorLimits.failure("Session expired")
            if (!op.mutating || manager.isTrusted(token, session.playerUuid)) {
                require(!op.mutating || pending.isEmpty()) { "Finish reviewing the pending edits first" }
                val result = ops.safely { ops.commit(op, plan) }
                if (count >= 0) result.put("count", count)
                val status = if (result.optBoolean("success")) Status.APPLIED else Status.FAILED
                announce(token, session.playerName, rendered, status, result.optString("error"))
                return@safely result
            }
            val entry = StagedOperation(op, rendered.headline, plan.versions)
            // The session monitor and queue lock cover publication only, never filesystem work.
            synchronized(manager) {
                require(manager.getSession(token) === session) { "Session expired" }
                synchronized(staged) {
                    require(token !in applying) { "Approval in progress" }
                    val current = staged[token].orEmpty()
                    require(current == pending) { "Pending edits changed. Retry the save." }
                    val next = current.filterNot { it === previous } + entry
                    val total = staged.values.sumOf { list -> list.sumOf { it.bytes.toLong() } }
                    require(next.size <= EditorLimits.SELECTION && total + entry.bytes - (previous?.bytes ?: 0) <= 64L * 1024 * 1024) {
                        "Editor queue full. Apply or discard pending changes."
                    }
                    staged[token] = next
                }
            }
            announce(token, session.playerName, rendered, Status.STAGED, "")
            response.put("staged", true).put("message", "Queued for approval. Run /sm applyedits $token in-game.")
        }
    }

    fun stagedContent(token: String, path: String): String? =
        stagedBytes(token, path)?.decodeToString(throwOnInvalidSequence = true)

    fun stagedBytes(token: String, path: String): ByteArray? {
        for (entry in staged[token].orEmpty().asReversed()) {
            when (val op = entry.operation) {
                is EditorOperation.WriteBytes -> if (op.path == path) return op.data
                is EditorOperation.Write -> if (op.path == path) return op.content.encodeToByteArray()
                is EditorOperation.Upload -> {
                    val index = op.paths.indexOf(path)
                    if (index >= 0) return op.files[index].data
                }
                else -> {}
            }
        }
        return null
    }

    fun stagedCount(token: String): Int = staged[token]?.size ?: 0

    fun clear(token: String) {
        synchronized(staged) { staged.remove(token) }
        lastReminder.remove(token)
    }

    /** Freeze the approved list on the command thread. Never approve later submissions implicitly. */
    fun applyStaged(token: String, sender: CommandSender) {
        val pending = synchronized(staged) {
            val queue = staged[token]
            if (queue == null || !applying.add(token)) null else queue
        }
        if (pending == null) {
            sender.sendMessage("§eNo pending changes or approval already in progress.")
            return
        }
        val approvedBy = sender.name
        try {
            plugin.tasks.file(Runnable {
                try {
                    synchronized(ops) { applyApproved(token, pending, approvedBy) }
                } finally {
                    applying.remove(token)
                }
            })
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            applying.remove(token)
            sender.sendMessage("§eEditor busy. Your changes are still pending.")
        }
    }

    private fun applyApproved(token: String, pending: List<StagedOperation>, approvedBy: String) {
        val session = plugin.editorSessionManager.getSession(token) ?: return
        val lines = mutableListOf<Component>()
        val failed = mutableListOf<StagedOperation>()
        for (entry in pending) {
            if (staged[token] !== pending) return
            val result = ops.safely {
                val fresh = ops.prepare(entry.operation, session.basePath)
                require(fresh.versions == entry.versions) { "Files changed since review. Discard and review again." }
                require(plugin.editorSessionManager.getSession(token) === session && staged[token] === pending) { "Session expired" }
                ops.commit(entry.operation, fresh)
            }
            if (result.optBoolean("success")) {
                lines += legacy.deserialize("§a  ✔ §7${entry.summary}")
            } else {
                failed += entry
                lines += legacy.deserialize("§c  ✖ §7${entry.summary} §8- ${result.optString("error", "failed")}")
            }
        }
        synchronized(staged) {
            if (staged[token] !== pending) return
            if (failed.isEmpty()) staged.remove(token) else staged[token] = failed.toList()
        }
        lastReminder.remove(token)
        val header = legacy.deserialize("§6§l» §7Applied ${pending.size - failed.size}/${pending.size} change(s) " +
            "for §f${session.playerName} §7by §f$approvedBy" + if (failed.isEmpty()) "" else " §c(conflicts still pending)")
        broadcast(token, listOf(header) + lines)
    }

    fun discardStaged(token: String, sender: CommandSender): Int {
        val pending = synchronized(staged) {
            if (token in applying) return 0
            staged.remove(token)
        } ?: return 0
        lastReminder.remove(token)
        broadcast(token, listOf(legacy.deserialize(
            "§6§l» §7Discarded ${pending.size} pending change(s) from ${actorName(token)} by ${sender.name}")))
        return pending.size
    }

    /** Nudges the session owner about staged changes, at most once a minute. */
    fun remindOwners() {
        staged.forEach { (token, list) ->
            val count = list.size
            if (count == 0) return@forEach

            val now = System.currentTimeMillis()
            val last = lastReminder[token] ?: 0L
            if (now - last < 60_000L) return@forEach
            lastReminder[token] = now

            val player = plugin.editorSessionManager.getPlayerForToken(token) ?: return@forEach
            plugin.tasks.owner(player, Runnable {
                if (!plugin.editorSessionManager.isOwner(token, player.uniqueId) || stagedCount(token) == 0) return@Runnable
                player.sendMessage(
                    legacy.deserialize("§e$count pending editor change(s) waiting. ")
                        .append(applyButton(token))
                        .append(Component.text(" "))
                        .append(discardButton(token))
                )
            })
        }
    }

    // ——— Rendering ———

    private enum class Status { APPLIED, STAGED, FAILED }

    private fun announce(token: String, actor: String, rendered: Rendered, status: Status, error: String) {
        val head = when (status) {
            Status.APPLIED -> "§6§l» §f$actor §7${rendered.headline} §8($token)"
            Status.STAGED -> "§6§l» §f$actor §7${rendered.headline} §8($token) §e[pending]"
            Status.FAILED -> "§c§l» §f$actor §7${rendered.headline} §8($token) §c[failed]"
        }

        val message = ArrayList<Component>()
        message += legacy.deserialize(RULE)
        message += legacy.deserialize(head)
        rendered.body.take(MAX_CHAT_LINES).forEach { message += legacy.deserialize(it) }

        val overflow = rendered.body.size - MAX_CHAT_LINES
        if (overflow > 0) message += legacy.deserialize("§8  … $overflow more line(s)")

        var footer = legacy.deserialize(rendered.stats)
        if (rendered.hover.isNotEmpty()) {
            val tooltip = rendered.hover.take(MAX_HOVER_LINES).joinToString("\n").let {
                if (rendered.hover.size > MAX_HOVER_LINES) "$it\n§8… truncated" else it
            }
            footer = footer.hoverEvent(HoverEvent.showText(legacy.deserialize(tooltip)))
        }
        message += footer

        when (status) {
            Status.STAGED -> message += Component.text("  ")
                .append(applyButton(token))
                .append(Component.text(" "))
                .append(discardButton(token))
            Status.FAILED -> if (error.isNotEmpty()) message += legacy.deserialize("§c  $error")
            Status.APPLIED -> {}
        }
        message += legacy.deserialize(RULE)

        broadcast(token, message, legacy.deserialize(head))
    }

    private fun applyButton(token: String): Component =
        legacy.deserialize("§a§l[✔ Apply]")
            .clickEvent(ClickEvent.runCommand("/sm applyedits $token"))
            .hoverEvent(HoverEvent.showText(legacy.deserialize("§7Run §f/sm applyedits $token")))

    private fun discardButton(token: String): Component =
        legacy.deserialize("§c§l[✖ Discard]")
            .clickEvent(ClickEvent.runCommand("/sm discardedits $token"))
            .hoverEvent(HoverEvent.showText(legacy.deserialize("§7Run §f/sm discardedits $token")))

    /** Returns null when the operation would change nothing. */
    private fun render(operation: EditorOperation, plan: EditorFileOps.Plan): Rendered? = when (operation) {
        is EditorOperation.Write -> renderWrite(operation)
        is EditorOperation.WriteBytes -> renderWriteBytes(operation)
        is EditorOperation.CreateFolder -> renderCreateFolder(operation)
        is EditorOperation.Rename -> renderRename(operation)
        is EditorOperation.ReplaceAll, is EditorOperation.ReplaceOne -> error("Replacement was not materialised")
        is EditorOperation.Delete -> renderDelete(operation)
        is EditorOperation.Duplicate -> renderPathList(operation, "§a+", "duplicated")
        is EditorOperation.Archive -> renderArchive(operation)
        is EditorOperation.Unarchive -> renderUnarchive(operation, plan)
        is EditorOperation.Upload -> renderUpload(operation)
        is EditorOperation.Download -> renderDownload(operation)
    }

    private fun renderCreateFolder(op: EditorOperation.CreateFolder): Rendered {
        val body = listOf("§a+ §7created directory §f${path(op.path)}/")
        return Rendered(
            headline = "${op.verb} §f${path(op.path)}/",
            body = body,
            hover = body,
            stats = "§7 1 directory created"
        )
    }

    private fun renderWrite(op: EditorOperation.Write): Rendered? {
        val old = ops.readTextOrNull(op.path)
        if (old == op.content) return null
        if ((old?.length ?: 0) + op.content.length > MAX_UPLOAD_DIFF_BYTES) {
            val lines = listOf("§7Large text file §f${path(op.path)}")
            return Rendered("${op.verb} §f${path(op.path)}", lines, lines, "§7${op.content.length} characters")
        }
        val diff = if (old == null) EditorDiff.added(op.content) else EditorDiff.unified(old, op.content)

        val body = ArrayList<String>()
        body += "§8diff --git §7a/${path(op.path)} §7b/${path(op.path)}"
        if (old == null) body += "§8new file mode 100644"
        body += diffLines(diff)

        return Rendered(
            headline = "${op.verb} §f${path(op.path)}",
            body = body,
            hover = listOf("§ediff --git a/${path(op.path)} b/${path(op.path)}") + diffLines(diff, unlimited = true),
            stats = statLine(1, diff.added, diff.removed, diff.approximate)
        )
    }

    private fun renderRename(op: EditorOperation.Rename): Rendered {
        val label = if (op.isMove) "move" else "rename"
        val body = listOf(
            "§8diff --git §7a/${path(op.path)} §7b/${path(op.newPath)}",
            "§8similarity index 100%",
            "§c- §7$label from §f${path(op.path)}",
            "§a+ §7$label to §f${path(op.newPath)}"
        )
        return Rendered(
            headline = "${op.verb} §f${path(op.path)} §7→ §f${path(op.newPath)}",
            body = body,
            hover = body,
            stats = "§7 1 file ${op.verb}${if (op.overwrite) "§7, §cdestination overwritten" else ""}"
        )
    }

    /**
     * Show a bounded preview of deleted text. Directory contents remain on disk until approved.
     */
    private fun renderDelete(op: EditorOperation.Delete): Rendered {
        val body = ArrayList<String>()
        val hover = ArrayList<String>()
        var removed = 0

        op.targets.forEach { path ->
            val file = ops.resolveUnderBase(path)
            val safe = path(path)
            when {
                file == null || !file.exists() -> {
                    body += "§c- §7missing §f$safe"
                    hover += "§c$safe §8(not found)"
                }
                file.isDirectory -> {
                    val count = java.nio.file.Files.walk(file.toPath()).use { entries ->
                        entries.limit(EditorLimits.ENTRIES.toLong())
                            .filter { java.nio.file.Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) }.count()
                    }
                    body += "§c- §7delete directory §f$safe §8($count file(s))"
                    hover += "§c$safe/ §8— $count file(s)"
                }
                else -> {
                    body += "§8diff --git §7a/$safe §7/dev/null"
                    body += "§8deleted file mode 100644 §7${size(file.length())}"
                    val text = if (file.length() <= MAX_UPLOAD_DIFF_BYTES) ops.readTextOrNull(path) else null
                    if (text != null) {
                        val diff = EditorDiff.unified(text, "")
                        removed += diff.removed
                        body += diffLines(diff)
                        hover += "§e$safe"
                        hover += diffLines(diff, unlimited = true)
                    } else {
                        body += "§c- §7binary file §f$safe"
                        hover += "§c$safe §8(binary, ${size(file.length())})"
                    }
                }
            }
        }

        return Rendered(
            headline = "${op.verb} §f${op.targets.size} §7path(s)",
            body = body,
            hover = hover,
            stats = "§7 ${op.targets.size} path(s) deleted, §c-$removed §7line(s)"
        )
    }

    private fun renderPathList(op: EditorOperation, marker: String, mode: String): Rendered {
        val body = op.paths.map { "$marker §7$mode §f${path(it)}" }
        return Rendered(
            headline = "${op.verb} §f${op.paths.size} §7path(s)",
            body = body,
            hover = body,
            stats = "§7 ${op.paths.size} path(s) $mode"
        )
    }

    private fun renderArchive(op: EditorOperation.Archive): Rendered {
        val body = op.targets.map { "§7  archive §f${path(it)}" } + listOf("§a+ §7created §f${path(op.destination)}")
        return Rendered(
            headline = "${op.verb} §f${op.targets.size} §7path(s) → §f${path(op.destination)}",
            body = body,
            hover = body,
            stats = "§7 ${op.targets.size} path(s) archived"
        )
    }

    private fun renderUnarchive(op: EditorOperation.Unarchive, plan: EditorFileOps.Plan): Rendered {
        val files = plan.versions.filterKeys { it != op.path }.filterValues { it != "directory" }
        val overwrites = files.values.count { it != "missing" }
        val body = files.entries.sortedBy { it.value == "missing" }.take(MAX_HOVER_LINES + 1).map { (name, version) ->
            if (version == "missing") "§a+ §f${path(name)}" else "§c~ §7overwrite §f${path(name)}"
        }
        return Rendered(
            headline = "${op.verb} §f${path(op.path)} §7(${plan.extracted.size} entries, $overwrites overwrites)",
            body = body,
            hover = body,
            stats = "§7 1 archive extracted"
        )
    }

    private fun renderUpload(op: EditorOperation.Upload): Rendered {
        val body = ArrayList<String>()
        val hover = ArrayList<String>()
        var added = 0
        var removed = 0

        op.files.forEach { file ->
            val target = if (op.dir.isEmpty()) file.name else "${op.dir}/${file.name}"
            val existing = ops.readTextOrNull(target)?.takeIf { it.length <= MAX_UPLOAD_DIFF_BYTES }
            // Only diff when both sides are text; a binary upload would render as noise.
            val incoming = if (file.data.size <= MAX_UPLOAD_DIFF_BYTES) decodeText(file.data) else null
            val diffable = existing != null && incoming != null

            body += "§8diff --git §7a/${path(target)} §7b/${path(target)}"
            if (diffable) {
                val diff = EditorDiff.unified(existing, incoming)
                added += diff.added
                removed += diff.removed
                body += "§8index (overwrite) §7${size(file.data.size.toLong())}"
                body += diffLines(diff)
                hover += "§e${path(target)}"
                hover += diffLines(diff, unlimited = true)
            } else {
                if (existing == null) body += "§8new file mode 100644"
                body += "§a+ §7upload §f${path(target)} §8(${size(file.data.size.toLong())})"
                hover += "§e${path(target)} §8(${size(file.data.size.toLong())})"
            }
        }

        return Rendered(
            headline = "${op.verb} §f${op.files.size} §7file(s) to §f${path(op.dir.ifEmpty { "/" })}",
            body = body,
            hover = hover,
            stats = if (added + removed > 0) statLine(op.files.size, added, removed, false)
                    else "§7 ${op.files.size} file(s), §f${size(op.files.sumOf { it.data.size.toLong() })}"
        )
    }

    /**
     * An image save is described by what changed in the picture (size, pixels) rather than
     * as an unreadable binary diff. Returns null when the bytes are already on disk.
     */
    private fun renderWriteBytes(op: EditorOperation.WriteBytes): Rendered? {
        val existing = ops.readBytesOrNull(op.path)
        if (existing != null && existing.contentEquals(op.data)) return null

        val target = path(op.path)
        val after = readImage(op.data)
        val before = existing?.let { readImage(it) }
        val body = ArrayList<String>()
        body += "§8diff --git §7a/$target §7b/$target"
        if (existing == null) body += "§8new file mode 100644"
        val sizeLine = if (existing == null) "§8(${size(op.data.size.toLong())})"
                       else "§8(${size(existing.size.toLong())} → ${size(op.data.size.toLong())})"

        val stats: String
        if (after == null) {
            body += "§e~ §7binary file §f$target $sizeLine"
            stats = "§7 1 file changed §8(binary)"
        } else if (before == null) {
            body += "§a+ §7image §f${after.width}×${after.height} $sizeLine"
            stats = "§7 1 image ${if (existing == null) "created" else "replaced"}, §f${after.width}×${after.height}"
        } else if (before.width != after.width || before.height != after.height) {
            body += "§e~ §7image resized §f${before.width}×${before.height} §7→ §f${after.width}×${after.height} $sizeLine"
            stats = "§7 1 image edited, resized to §f${after.width}×${after.height}"
        } else {
            val changed = changedPixels(before, after)
            body += "§e~ §7image §f${after.width}×${after.height}§7, §f$changed §7pixel(s) changed $sizeLine"
            stats = "§7 1 image edited, §f$changed §7of §f${after.width * after.height} §7pixel(s) changed"
        }
        return Rendered(
            headline = "${op.verb} §f$target",
            body = body,
            hover = body,
            stats = stats
        )
    }

    /** Decodes a PNG/other image for the audit summary; null when it is not one or is too large to compare. */
    private fun readImage(bytes: ByteArray): java.awt.image.BufferedImage? = try {
        javax.imageio.stream.MemoryCacheImageInputStream(bytes.inputStream()).use { input ->
            val reader = javax.imageio.ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return@use null
            try {
                reader.setInput(input, true, true)
                val pixels = reader.getWidth(0).toLong() * reader.getHeight(0)
                if (pixels in 1..MAX_AUDIT_PIXELS) reader.read(0) else null
            } finally {
                reader.dispose()
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun changedPixels(a: java.awt.image.BufferedImage, b: java.awt.image.BufferedImage): Int {
        val rowA = IntArray(a.width)
        val rowB = IntArray(b.width)
        var changed = 0
        for (y in 0 until a.height) {
            a.getRGB(0, y, a.width, 1, rowA, 0, a.width)
            b.getRGB(0, y, b.width, 1, rowB, 0, b.width)
            for (x in rowA.indices) {
                // Fully transparent pixels look identical whatever RGB they store.
                if (rowA[x] != rowB[x] && (rowA[x] ushr 24 != 0 || rowB[x] ushr 24 != 0)) changed++
            }
        }
        return changed
    }

    private fun renderDownload(op: EditorOperation.Download): Rendered {
        val body = op.targets.map { "§7  download §f${path(it)}" }
        return Rendered(
            headline = "${op.verb} §f${op.targets.size} §7path(s)",
            body = body,
            hover = body,
            stats = "§7 ${op.targets.size} path(s) read §8(no changes)"
        )
    }

    private fun diffLines(diff: EditorDiff.Result, unlimited: Boolean = false): List<String> {
        if (diff.binary) return listOf("§8Binary files differ")

        val out = ArrayList<String>()
        diff.hunks.forEach { hunk ->
            out += "§b${hunk.header}"
            hunk.lines.forEach { line ->
                if (out.size >= MAX_HOVER_LINES + 1) return out
                val text = trim(line.text)
                out += when (line.type) {
                    EditorDiff.LineType.ADD -> "§a+ $text"
                    EditorDiff.LineType.REMOVE -> "§c- $text"
                    EditorDiff.LineType.CONTEXT -> "§8  $text"
                }
            }
            if (!unlimited && out.size > MAX_CHAT_LINES * 2) return out
        }
        if (diff.approximate) out += "§8(large change — shown as a block replacement)"
        return out
    }

    private fun statLine(files: Int, added: Int, removed: Int, approximate: Boolean): String {
        val suffix = if (approximate) " §8~" else ""
        return "§7 $files file(s) changed, §a+$added§7, §c-$removed$suffix"
    }

    private fun trim(text: String): String {
        val flat = text.replace('§', '&').replace("\t", "  ")
        return if (flat.length <= MAX_LINE_WIDTH) flat else flat.take(MAX_LINE_WIDTH) + "§8…"
    }

    /** File content and names must never inject formatting into the audit message. */
    private fun path(value: String): String = value.replace('§', '&').take(256)

    /** Strict UTF-8 decode; null when the bytes are not text. */
    private fun decodeText(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: Exception) {
        null
    }

    private fun size(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }

    // ——— Delivery ———

    private fun actorName(token: String): String {
        return plugin.editorSessionManager.getSession(token)?.playerName ?: "unknown"
    }

    private fun broadcast(token: String, lines: List<Component>, summary: Component = lines.first()) {
        val session = plugin.editorSessionManager.getSession(token) ?: return
        plugin.tasks.global(Runnable {
            Bukkit.getConsoleSender().sendMessage(summary)
            Bukkit.getOnlinePlayers().forEach { player ->
                plugin.tasks.owner(player, Runnable {
                    if (player.uniqueId == session.playerUuid && plugin.editorSessionManager.getSession(token) === session) {
                        lines.forEach { player.sendMessage(it) }
                    } else if (player.hasPermission(ADMIN_PERMISSION)) player.sendMessage(summary)
                })
            }
        })
    }
}
