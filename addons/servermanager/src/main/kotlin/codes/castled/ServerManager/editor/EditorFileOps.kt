package codes.castled.ServerManager.editor

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.EditorLimits.failure
import codes.castled.ServerManager.web.TarGz
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64

/** All HTTP sessions and in-game commits share this lock. Only IO workers acquire it. */
class EditorFileOps(private val plugin: ServerManager) {
    private val root get() = plugin.fileManager.baseDirectory
    private val base get() = root.toPath().toAbsolutePath().normalize()
    private fun checked(path: String) = EditorPaths.checked(root, path)
    private fun relative(path: Path): String {
        val name = base.relativize(path.toAbsolutePath().normalize()).toString().replace(File.separatorChar, '/')
        require(checked(name) == path.toAbsolutePath().normalize()) { "Invalid path" }
        return name
    }

    fun resolveUnderBase(relativePath: String): File? = EditorPaths.resolve(root, relativePath)
    fun relativize(file: File) = relative(file.toPath())

    internal fun scoped(scope: String, name: String, allowRoot: Boolean = false): String {
        val directory = checked(scope)
        val relative = EditorPaths.relative(name)
        val path = base.resolve(relative)
        require(path.startsWith(directory) && (allowRoot || path != directory) &&
            Files.isDirectory(directory, NOFOLLOW_LINKS)) { "Path outside the editor session" }
        checked(relative)
        return relative
    }

    internal fun read(path: String, limit: Int = EditorLimits.BYTES): ByteArray? {
        val file = checked(path)
        return if (Files.notExists(file, NOFOLLOW_LINKS)) null else EditorLimits.read(file, limit)
    }

    fun readTextOrNull(relativePath: String): String? = runCatching {
        read(relativePath, EditorLimits.TEXT)?.decodeToString(throwOnInvalidSequence = true)
    }.getOrNull()

    fun readBytesOrNull(relativePath: String): ByteArray? = runCatching { read(relativePath) }.getOrNull()

    fun listFiles(relativePath: String): JSONObject {
        val directory = checked(relativePath)
        val folders = JSONArray()
        val files = JSONArray()
        Files.list(directory).use { stream ->
            val children = stream.limit(EditorLimits.ENTRIES + 1L).toList()
            require(children.size <= EditorLimits.ENTRIES) { "Too many entries to list" }
            for (child in children.sortedBy { it.fileName.toString().lowercase() }) {
                if (runCatching { relative(child) }.isFailure) continue
                if (Files.isDirectory(child, NOFOLLOW_LINKS)) folders.put(child.fileName.toString())
                else files.put(child.fileName.toString())
            }
        }
        return JSONObject().put("folders", folders).put("files", files)
    }

    /** One bounded breadth-first pass for Jump to folder, without requests for every directory. */
    internal fun listFolders(relativePath: String): JSONObject {
        val queue = ArrayDeque<String>()
        queue.add(relativePath)
        val folders = JSONArray()
        var scanned = 0
        var incomplete = false
        fun result(truncated: Boolean) = success().put("folders", folders).put("truncated", truncated)
        while (queue.isNotEmpty()) {
            val directory = checked(queue.removeFirst())
            try {
                Files.newDirectoryStream(directory).use { entries ->
                    for (child in entries) {
                        if (++scanned > 20_000 || folders.length() >= EditorLimits.ENTRIES) return result(true)
                        if (!Files.isDirectory(child, NOFOLLOW_LINKS)) continue
                        val name = runCatching { relative(child) }.getOrNull() ?: continue
                        folders.put(name)
                        queue.addLast(name)
                    }
                }
            } catch (_: java.io.IOException) {
                incomplete = true
            } catch (_: java.nio.file.DirectoryIteratorException) {
                incomplete = true
            }
        }
        return result(incomplete)
    }

    private val binarySuffixes = setOf(
        "jar", "zip", "tar", "gz", "tgz", "rar", "7z", "bz2", "xz", "png", "jpg", "jpeg", "gif",
        "webp", "bmp", "ico", "icns", "class", "so", "dll", "exe", "dylib", "bin", "mca",
        "dat", "dat_old", "nbt", "otf", "ttf", "woff", "woff2", "mp3", "ogg", "wav", "mp4", "webm"
    )

    fun findInFiles(relativeDir: String, query: String, caseSensitive: Boolean,
                    staged: (String) -> ByteArray?): JSONObject {
        if (query.length !in 1..1024) return failure("Search requires 1 to 1024 characters")
        val directory = checked(relativeDir)
        require(Files.isDirectory(directory, NOFOLLOW_LINKS)) { "Not a directory" }
        val files = JSONArray()
        var matches = 0
        var searched = 0
        var visited = 0
        var remaining = 64L * 1024 * 1024
        var truncated = false
        Files.walk(directory, 64).use { stream ->
            for (file in stream.iterator()) {
                if (++visited > 20_000 || matches >= 1000) { truncated = true; break }
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || file.toFile().extension.lowercase() in binarySuffixes) continue
                val path = runCatching { relative(file) }.getOrNull() ?: continue
                val preview = staged(path)
                val size = preview?.size?.toLong() ?: Files.size(file)
                if (size > 1024 * 1024) continue
                remaining -= size
                if (remaining < 0) { truncated = true; break }
                val text = if (preview == null) readTextOrNull(path) ?: continue else try {
                    preview.decodeToString(throwOnInvalidSequence = true)
                } catch (_: java.nio.charset.CharacterCodingException) {
                    continue
                }
                searched++
                if ('\u0000' in text) continue
                val hits = JSONArray()
                for ((index, line) in text.lineSequence().withIndex()) {
                    var from = 0
                    while (hits.length() < 200 && matches < 1000) {
                        val at = line.indexOf(query, from, ignoreCase = !caseSensitive)
                        if (at == -1) break
                        val start = if (at + query.length <= 240) 0 else maxOf(0, at - 80)
                        val end = minOf(line.length, maxOf(start + 240, at + query.length + 40))
                        hits.put(JSONObject().put("line", index).put("col", at).put("len", query.length)
                            .put("previewStart", start).put("text", line.substring(start, end)))
                        matches++
                        from = at + query.length
                    }
                    if (hits.length() >= 200 || matches >= 1000) { truncated = true; break }
                }
                if (hits.length() > 0) files.put(JSONObject().put("path", path).put("count", hits.length())
                    .put("truncated", hits.length() >= 200 || matches >= 1000).put("hits", hits))
            }
        }
        return success().put("dir", relativeDir).put("files", files).put("count", matches)
            .put("fileCount", searched).put("truncated", truncated)
    }

    /** Materialise replacements once so approval commits exactly the preview, including line endings. */
    internal fun edit(operation: EditorOperation, stagedText: String? = null): Pair<EditorOperation, Int> {
        if (operation !is EditorOperation.ReplaceAll && operation !is EditorOperation.ReplaceOne) return operation to -1
        val path = operation.paths.single()
        val text = stagedText ?: readTextOrNull(path) ?: throw IllegalArgumentException("Missing or non-text file")
        if (operation is EditorOperation.ReplaceAll) {
            val query = operation.query
            require(query.length in 1..1024) { "Invalid query" }
            var count = 0
            var from = 0
            while (true) {
                val at = text.indexOf(query, from, ignoreCase = !operation.caseSensitive)
                if (at == -1) break
                count++
                from = at + query.length
            }
            require(text.length + count.toLong() * (operation.replaceWith.length - query.length) <= EditorLimits.TEXT) {
                "Replacement exceeds the editor size limit"
            }
            return EditorOperation.Write(path, text.replace(query, operation.replaceWith, ignoreCase = !operation.caseSensitive)) to count
        }
        operation as EditorOperation.ReplaceOne
        require(operation.line in 0..text.length && operation.start >= 0 && operation.end > operation.start) { "Invalid match" }
        val line = text.splitToSequence('\n').elementAtOrNull(operation.line)?.removeSuffix("\r")
        require(line != null && operation.end <= line.length &&
            line.substring(operation.start, operation.end) == operation.expect) { "Match changed since search" }
        var start = 0
        repeat(operation.line) { start = text.indexOf('\n', start) + 1 }
        return EditorOperation.Write(path, text.replaceRange(start + operation.start, start + operation.end, operation.replaceWith)) to 1
    }

    /** Snapshot all inputs and possible overwrite destinations, including extracted paths. */
    internal class Plan(
        val paths: List<Path>,
        val versions: Map<String, String>,
        val extracted: Map<Path, ByteArray?>
    )

    internal fun prepare(op: EditorOperation, scope: String): Plan {
        require(op.paths.size in 1..(EditorLimits.SELECTION + if (op is EditorOperation.Archive) 1 else 0)) {
            "Invalid number of paths"
        }
        val paths = op.paths.map { checked(scoped(scope, it, allowRoot = op is EditorOperation.Download)) }
        require(paths.distinct().size == paths.size) { "Duplicate path" }
        val versions = linkedMapOf<String, String>()
        val extracted = linkedMapOf<Path, ByteArray?>()
        var remaining = EditorLimits.EXPANDED
        fun record(path: Path) {
            require(versions.size < EditorLimits.ENTRIES) { "Too many affected files" }
            val name = relative(path)
            require(name !in versions) { "Overlapping paths" }
            versions[name] = when {
                Files.notExists(path, NOFOLLOW_LINKS) -> "missing"
                Files.isDirectory(path, NOFOLLOW_LINKS) -> "directory"
                else -> {
                    val bytes = EditorLimits.read(path, minOf(remaining, EditorLimits.BYTES))
                    remaining -= bytes.size
                    EditorLimits.revision(bytes)
                }
            }
        }

        fun collect(path: Path) {
            require(Files.exists(path, NOFOLLOW_LINKS)) { "Source not found" }
            Files.walk(path).use { stream ->
                for (child in stream.iterator()) record(child)
            }
        }

        fun destination(path: Path) {
            require(!Files.isDirectory(path, NOFOLLOW_LINKS)) { "A directory exists at the destination" }
            record(path)
        }

        when (op) {
            is EditorOperation.Write -> {
                require(op.content.encodeToByteArray(throwOnInvalidSequence = true).size <= EditorLimits.TEXT) { "Text exceeds 2 MiB" }
                destination(paths.single())
            }
            is EditorOperation.WriteBytes -> {
                require(op.data.size <= EditorLimits.BYTES) { "File exceeds 16 MiB" }
                destination(paths.single())
            }
            is EditorOperation.CreateFolder -> {
                require(Files.notExists(paths.single(), NOFOLLOW_LINKS)) { "Path already exists" }
                record(paths.single())
            }
            is EditorOperation.Rename -> {
                val (src, dst) = paths
                require(!dst.startsWith(src) && !src.startsWith(dst)) { "Overlapping move" }
                require(Files.notExists(dst, NOFOLLOW_LINKS) || op.overwrite && Files.isRegularFile(src, NOFOLLOW_LINKS)) {
                    "Destination already exists"
                }
                collect(src)
                destination(dst)
            }
            is EditorOperation.Upload -> {
                val dir = checked(scoped(scope, op.dir, allowRoot = true))
                require(op.files.sumOf { it.data.size.toLong() } <= EditorLimits.BYTES) { "Upload exceeds 16 MiB" }
                for ((i, target) in paths.withIndex()) {
                    require(EditorPaths.relative(op.files[i].name).isNotEmpty() && target.startsWith(dir) && target != dir) {
                        "Invalid upload path"
                    }
                    destination(target)
                }
                checkParents(paths.toSet())
            }
            is EditorOperation.Archive -> {
                require(paths.size > 1 && paths.dropLast(1).none { paths.last().startsWith(it) }) { "Invalid archive destination" }
                paths.dropLast(1).forEach(::collect)
                destination(paths.last())
            }
            is EditorOperation.Unarchive -> {
                val archive = paths.single()
                val bytes = EditorLimits.read(archive)
                versions[relative(archive)] = EditorLimits.revision(bytes)
                for ((name, content) in TarGz.unpack(bytes, archive.toFile().extension)) {
                    val target = EditorPaths.checked(archive.parent.toFile(), name)
                    val targetName = relative(target)
                    scoped(scope, targetName)
                    require(target != archive && !extracted.containsKey(target)) { "Archive contains a conflicting path" }
                    if (content != null) destination(target) else {
                        require(Files.notExists(target, NOFOLLOW_LINKS) || Files.isDirectory(target, NOFOLLOW_LINKS)) {
                            "Archive directory conflicts with a file"
                        }
                        record(target)
                    }
                    extracted[target] = content
                }
                checkParents(extracted.filterValues { it != null }.keys, extracted.keys)
            }
            is EditorOperation.Delete, is EditorOperation.Duplicate, is EditorOperation.Download -> paths.forEach(::collect)
            else -> error("Replacements must be materialised before approval")
        }
        return Plan(paths, versions, extracted)
    }

    private fun checkParents(files: Set<Path>, affected: Set<Path> = files) {
        for (path in affected) {
            var parent = path.parent
            while (parent != null && parent != base) {
                require(parent !in files) { "Conflicting file and directory paths" }
                parent = parent.parent
            }
        }
    }

    @Synchronized
    fun execute(operation: EditorOperation): JSONObject = safely {
        val (op, count) = edit(operation)
        commit(op, prepare(op, "")).also { if (count >= 0) it.put("count", count) }
    }

    internal fun safely(block: () -> JSONObject): JSONObject = try {
        block()
    } catch (e: IllegalArgumentException) {
        failure(e.message ?: "Invalid editor operation")
    } catch (e: Exception) {
        plugin.logger.warning("Editor file operation failed (${e.javaClass.simpleName})")
        failure("File operation failed. Check permissions, archive format and available disk space.")
    }

    internal fun commit(op: EditorOperation, plan: Plan): JSONObject {
        val paths = plan.paths
        return when (op) {
            is EditorOperation.Write -> write(paths.single(), op.content.encodeToByteArray())
            is EditorOperation.WriteBytes -> write(paths.single(), op.data)
            is EditorOperation.CreateFolder -> {
                Files.createDirectories(paths.single().parent)
                Files.createDirectory(checked(op.path))
                success().put("path", op.path)
            }
            is EditorOperation.Rename -> {
                val (src, dst) = paths
                Files.createDirectories(dst.parent)
                val options = if (op.overwrite) arrayOf(REPLACE_EXISTING) else emptyArray()
                Files.move(checked(relative(src)), checked(relative(dst)), *options)
                success()
            }
            is EditorOperation.Delete -> {
                // Never delete a new child which was not in the approved manifest.
                plan.versions.keys.toList().asReversed().forEach { Files.delete(checked(it)) }
                success().put("deleted", paths.size).put("errors", JSONArray())
            }
            is EditorOperation.Duplicate -> duplicate(plan)
            is EditorOperation.Upload -> {
                val results = JSONArray()
                op.files.forEachIndexed { i, file ->
                    save(paths[i], file.data)
                    results.put(JSONObject().put("name", file.name).put("uploaded", true))
                }
                success().put("results", results)
            }
            is EditorOperation.Archive -> {
                val result = pack(plan, paths.dropLast(1))
                save(paths.last(), result.bytes)
                success().put("path", op.destination).put("count", plan.versions.size - 1 - result.skipped.size)
                    .put("bytes", result.bytes.size).put("skipped", JSONArray(result.skipped))
            }
            is EditorOperation.Unarchive -> {
                for ((target, data) in plan.extracted) {
                    if (data == null) Files.createDirectories(checked(relative(target))) else save(target, data)
                }
                success().put("extracted", plan.extracted.size)
            }
            is EditorOperation.Download -> {
                val single = paths.singleOrNull()?.takeIf { Files.isRegularFile(it, NOFOLLOW_LINKS) }
                val result = if (single == null) pack(plan, paths) else null
                val data = result?.bytes ?: EditorLimits.read(single!!)
                success().put("filename", single?.fileName?.toString() ?: "archive.tar.gz").put("archive", single == null)
                    .put("data", Base64.getEncoder().encodeToString(data)).put("skipped", JSONArray(result?.skipped.orEmpty()))
            }
            else -> error("Unexpected editor operation")
        }
    }

    private fun pack(plan: Plan, sources: List<Path>): TarGz.WriteResult {
        var parent = sources.first().parent
        while (sources.any { !it.startsWith(parent) }) parent = parent.parent
        val files = linkedMapOf<String, File>()
        for (name in plan.versions.keys) {
            val path = checked(name)
            if (sources.none { path.startsWith(it) }) continue
            val entry = parent.relativize(path).toString().replace(File.separatorChar, '/')
            files[entry] = path.toFile()
        }
        return TarGz.writeResilient(files)
    }

    private fun duplicate(plan: Plan): JSONObject {
        val results = JSONArray()
        for (source in plan.paths) {
            val original = source.toFile()
            val suffix = if (original.isDirectory || original.extension.isEmpty()) "" else ".${original.extension}"
            val stem = original.name.removeSuffix(suffix)
            var number = 1
            var target: Path
            do {
                val label = if (number == 1) "copy" else "copy $number"
                target = source.resolveSibling("$stem ($label)$suffix")
                number++
            } while (Files.exists(target, NOFOLLOW_LINKS))
            for ((name, version) in plan.versions) {
                val path = checked(name)
                if (!path.startsWith(source)) continue
                val copy = target.resolve(source.relativize(path))
                relative(copy)
                if (version == "directory") Files.createDirectory(copy)
                else {
                    val content = EditorLimits.read(path)
                    require(EditorLimits.revision(content) == version) { "Source changed during copy" }
                    Files.write(copy, content, java.nio.file.StandardOpenOption.CREATE_NEW, NOFOLLOW_LINKS)
                }
            }
            results.put(JSONObject().put("from", relative(source)).put("to", relative(target)))
        }
        return success().put("results", results)
    }

    @Synchronized
    fun atomicWriteText(file: File, content: String): Boolean = runCatching {
        save(file.toPath(), content.encodeToByteArray(throwOnInvalidSequence = true))
    }.isSuccess

    @Synchronized
    fun atomicWriteBytes(file: File, content: ByteArray): Boolean = runCatching { save(file.toPath(), content) }.isSuccess

    private fun write(path: Path, content: ByteArray): JSONObject {
        save(path, content)
        return success().put("bytes", content.size)
    }

    /** Always replace the directory entry, never truncate through a link. */
    private fun save(path: Path, content: ByteArray) {
        val name = relative(path)
        val target = checked(name)
        require(target != base && !Files.isDirectory(target, NOFOLLOW_LINKS)) { "Invalid destination" }
        require(content.size <= EditorLimits.BYTES) { "File exceeds 16 MiB" }
        Files.createDirectories(target.parent)
        checked(name)
        val temp = Files.createTempFile(target.parent, ".editor-", ".save")
        try {
            Files.write(temp, content, NOFOLLOW_LINKS)
            try {
                val mode = if (Files.exists(target, NOFOLLOW_LINKS)) Files.getPosixFilePermissions(target, NOFOLLOW_LINKS)
                    else PosixFilePermissions.fromString("rw-r--r--")
                Files.setPosixFilePermissions(temp, mode)
            } catch (_: UnsupportedOperationException) {
                // Non-POSIX host.
            }
            checked(name)
            try {
                Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, target, REPLACE_EXISTING)
            }
            check(EditorLimits.read(checked(name)).contentEquals(content))
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun success() = JSONObject().put("success", true)
}
