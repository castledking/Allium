package codes.castled.ServerManager.plugins

import org.bukkit.plugin.PluginDescriptionFile
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.jar.JarFile

internal fun isProtectedPlugin(name: String): Boolean =
    name.equals("Allium", true) || name.equals("ServerManager", true) || name.equals("AlliumServerManager", true)

/** Only standalone Bukkit plugin jars installed directly under plugins/ are lifecycle targets. */
internal class PluginJars(directory: File) {
    private val root = directory.canonicalFile

    fun installed(name: String): File? {
        if (!name.endsWith(".jar", true) || name.any { it == '/' || it == '\\' || it.isISOControl() }) return null
        return File(root, name).takeIf {
            it.parentFile == root && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
        }
    }

    fun installed(): List<File> = root.list().orEmpty().mapNotNull(::installed).sortedBy { it.name }

    fun name(file: File): String? = descriptor(file)?.name

    /** Read the actual descriptor even when an administrator replaces a file with the same size and timestamp. */
    fun descriptor(file: File): PluginDescriptionFile? {
        if (installed(file.name) != file.absoluteFile) return null
        return try {
            JarFile(file).use { jar ->
                // Server-specific bootstrap instructions cannot safely be replayed through Bukkit.loadPlugin.
                if (jar.getJarEntry("paper-plugin.yml") != null) return null
                val entry = jar.getJarEntry("plugin.yml") ?: return null
                if (entry.size !in 1L..524288L) return null
                jar.getInputStream(entry).use { input ->
                    val bytes = input.readNBytes(524289)
                    if (bytes.size > 524288) return null
                    PluginDescriptionFile(bytes.inputStream()).takeUnless { isProtectedPlugin(it.name) }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** If multiple versions are present, the operator must specify the intended jar explicitly. */
    fun resolve(pluginName: String): File? {
        if (isProtectedPlugin(pluginName)) return null
        return installed().singleOrNull { name(it).equals(pluginName, true) }
    }
}
