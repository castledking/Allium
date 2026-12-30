package codes.castled.ServerManager.editor

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** The editor always uses slash-separated paths relative to the configured directory. */
object EditorPaths {
    internal fun relative(value: String): String {
        require(value.length <= 1024 && !value.startsWith('/') && !value.startsWith('\\') &&
            ':' !in value && value.none { it.isISOControl() || it.category == CharCategory.FORMAT }) { "Invalid path" }
        val parts = value.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        require(parts.size <= 64 && parts.none { it == ".." || it.endsWith('.') || it.endsWith(' ') }) { "Invalid path" }
        return parts.joinToString("/")
    }

    /** Check *every* existing component, including dangling links and links pointing back inside. */
    internal fun checked(root: File, input: String): Path {
        val base = root.toPath().toAbsolutePath().normalize()
        val target = base.resolve(relative(input))
        require(target.startsWith(base)) { "Invalid path" }
        var current = base
        for (index in 0..(target.nameCount - base.nameCount)) {
            if (index > 0) current = current.resolve(target.getName(base.nameCount + index - 1))
            val attrs = try {
                Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                break
            }
            require(attrs.isDirectory || current == target && attrs.isRegularFile) { "Link or unsupported file in path" }
        }
        return target
    }

    fun resolve(root: File, relative: String): File? = runCatching { checked(root, relative).toFile() }.getOrNull()

    fun completeDirectories(root: File, input: String): List<String> {
        val normalized = input.replace('\\', '/')
        val split = normalized.lastIndexOf('/')
        val parent = if (split < 0) "" else normalized.substring(0, split + 1)
        val prefix = normalized.substring(split + 1)
        val directory = resolve(root, parent)?.takeIf { it.isDirectory } ?: return emptyList()
        return directory.listFiles().orEmpty().asSequence()
            .filter { it.name.startsWith(prefix, ignoreCase = true) }
            .filter { resolve(root, parent + it.name) == it && Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) }
            .map { parent + it.name }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .toList()
    }
}
