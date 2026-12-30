package codes.castled.ServerManager.editor

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

internal object EditorLimits {
    const val TEXT = 2 * 1024 * 1024
    const val BYTES = 16 * 1024 * 1024
    const val EXPANDED = 32 * 1024 * 1024
    const val ENTRIES = 4096
    const val SELECTION = 128

    fun read(path: Path, limit: Int = BYTES): ByteArray {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "File not found" }
        require(Files.size(path) <= limit) { "File exceeds the editor size limit" }
        return Files.newInputStream(path, NOFOLLOW_LINKS).use { read(it, limit) }
    }

    fun read(input: InputStream, limit: Int): ByteArray {
        val bytes = input.readNBytes(limit + 1)
        require(bytes.size <= limit) { "File exceeds the editor size limit" }
        return bytes
    }

    fun revision(bytes: ByteArray?): String = if (bytes == null) "missing" else
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun failure(message: String): JSONObject = JSONObject().put("success", false).put("error", message)

    class LimitedOutput(private val max: Int) : ByteArrayOutputStream() {
        override fun write(b: Int) {
            require(count < max) { "Archive size limit exceeded" }
            super.write(b)
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            require(length <= max - count) { "Archive size limit exceeded" }
            super.write(bytes, offset, length)
        }
    }
}
