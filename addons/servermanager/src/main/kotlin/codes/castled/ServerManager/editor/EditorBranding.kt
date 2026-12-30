package codes.castled.ServerManager.editor

import java.io.File
import java.util.Base64

data class EditorBranding(val name: String = "YourServerName", val icon: String? = null) {
    companion object {
        fun load(serverRoot: File, name: String?, iconPath: String?, pluginDirectory: File? = null): EditorBranding {
            val label = name?.trim()?.takeIf { it.isNotEmpty() }?.take(100) ?: "YourServerName"
            val icon = iconPath?.trim()?.takeIf { it.isNotEmpty() }?.let { path ->
                sequenceOf(
                    pluginDirectory?.let { EditorPaths.resolve(it, path) },
                    EditorPaths.resolve(serverRoot, path)
                ).filterNotNull().mapNotNull(::readIcon).firstOrNull()
            }
            return EditorBranding(label, icon)
        }

        private fun readIcon(file: File): String? = runCatching {
            if (!file.isFile || file.length() !in 8..524288) return@runCatching null
            val bytes = file.readBytes()
            val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
            if (!bytes.copyOfRange(0, 8).contentEquals(signature)) return@runCatching null
            "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)
        }.getOrNull()
    }
}
