package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import java.io.File
import codes.castled.ServerManager.pluginsFolder
import java.nio.file.Files

class FileManager(private val plugin: ServerManager) {

    @Volatile private var supportedExtensions = emptySet<String>()
    var baseDirectory: File = File("")
        private set

    val pluginsDirectory get() = pluginsFolder(plugin.dataFolder).canonicalFile

    fun load() {
        baseDirectory = if (plugin.config.getString("panel.root") == "server") pluginsDirectory.parentFile else pluginsDirectory
        reloadExtensions()
    }

    fun reloadExtensions() {
        val config = plugin.config
        supportedExtensions = if (config.isList("supportedExtensions")) {
            config.getStringList("supportedExtensions").map { it.trim().removePrefix(".").lowercase() }
                .filter { it.isNotEmpty() }.toSet()
        } else setOf("txt", "yml", "yaml", "properties", "sk")
    }

    fun isSupportedExtension(fileName: String): Boolean {
        val extension = fileName.substringAfterLast(".", "").lowercase()
        return extension in supportedExtensions
    }

    fun listFiles(directory: File): List<FileEntry> {
        val entries = mutableListOf<FileEntry>()
        val base = baseDirectory.canonicalFile.toPath()
        val folder = directory.canonicalFile
        if (!folder.isDirectory || !folder.toPath().startsWith(base)) return entries

        folder.listFiles()?.forEach { file ->
            if (Files.isSymbolicLink(file.toPath())) return@forEach
            val relativePath = base.relativize(file.toPath()).toString().replace('\\', '/')
            val isDirectory = file.isDirectory
            val extension = if (!isDirectory) file.name.substringAfterLast(".", "").lowercase() else ""
            val canEdit = !isDirectory && supportedExtensions.contains(extension)

            entries.add(FileEntry(
                name = file.name,
                path = relativePath,
                isDirectory = isDirectory,
                extension = if (isDirectory) null else extension,
                canEdit = canEdit,
                size = if (isDirectory) null else file.length()
            ))
        }
        return entries.sortedBy { it.name.lowercase() }
    }

    data class FileEntry(
        val name: String,
        val path: String,
        val isDirectory: Boolean,
        val extension: String?,
        val canEdit: Boolean,
        val size: Long?
    )
}
