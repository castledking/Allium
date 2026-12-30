package codes.castled.ServerManager.web

import codes.castled.ServerManager.editor.EditorLimits
import codes.castled.ServerManager.editor.EditorPaths
import com.github.junrar.Archive
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import org.apache.commons.io.input.BoundedInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Archives contain regular files and directories only. Never use an archive-supplied path for IO. */
internal object TarGz {
    data class WriteResult(val bytes: ByteArray, val skipped: List<String>)

    fun writeResilient(files: Map<String, File>): WriteResult {
        require(files.size in 1..EditorLimits.ENTRIES) { "Invalid archive entry count" }
        val skipped = mutableListOf<String>()
        val out = EditorLimits.LimitedOutput(EditorLimits.BYTES)
        var remaining = EditorLimits.EXPANDED
        TarArchiveOutputStream(GZIPOutputStream(out), "UTF-8").use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for ((name, file) in files) {
                val path = file.toPath()
                val directory = Files.isDirectory(path, NOFOLLOW_LINKS)
                val data = if (directory) null else try {
                    EditorLimits.read(path, minOf(remaining, EditorLimits.BYTES))
                } catch (_: IOException) {
                    skipped += name
                    continue
                }
                val entry = TarArchiveEntry(if (directory) "$name/" else name)
                if (data != null) {
                    entry.size = data.size.toLong()
                    remaining -= data.size
                }
                tar.putArchiveEntry(entry)
                if (data != null) tar.write(data)
                tar.closeArchiveEntry()
            }
        }
        require(skipped.size < files.size) { "No readable files" }
        return WriteResult(out.toByteArray(), skipped)
    }

    /**
     * Decode and validate the complete manifest before the first write. The file layer
     * checks destinations and commits these bytes using the regular editor save path.
     * A null value denotes a directory. Limits apply to actual output as well as headers.
     */
    fun unpack(data: ByteArray, extension: String): Map<String, ByteArray?> {
        require(data.size <= EditorLimits.BYTES) { "Archive exceeds the editor size limit" }
        val files = linkedMapOf<String, ByteArray?>()
        var remaining = EditorLimits.EXPANDED
        var entries = 0
        fun add(rawName: String, directory: Boolean, size: Long, read: (Int) -> ByteArray) {
            require(++entries <= EditorLimits.ENTRIES) { "Too many archive entries" }
            val name = EditorPaths.relative(rawName)
            if (name.isEmpty() && directory && size == 0L) return
            require(name.isNotEmpty() && !files.containsKey(name)) { "Invalid or duplicate archive path" }
            val limit = minOf(remaining, EditorLimits.BYTES)
            require(size in 0L..limit.toLong()) { "Archive size limit exceeded" }
            if (directory) {
                require(size == 0L) { "Invalid directory entry" }
                files[name] = null
            } else {
                val content = read(size.toInt())
                require(content.size.toLong() == size) { "Archive entry size mismatch" }
                remaining -= content.size
                files[name] = content
            }
        }
        when (extension.lowercase()) {
            "zip" -> ZipFile.builder().setSeekableByteChannel(SeekableInMemoryByteChannel(data)).get().use { zip ->
                for (entry in zip.entries) {
                    require(!entry.isUnixSymlink && zip.canReadEntryData(entry)) { "Unsupported ZIP entry" }
                    add(entry.name, entry.isDirectory, entry.size) { limit ->
                        val bytes = zip.getInputStream(entry).use { EditorLimits.read(it, limit) }
                        require(CRC32().apply { update(bytes) }.value == entry.crc) { "Invalid ZIP checksum" }
                        bytes
                    }
                }
            }
            "rar" -> Archive(data.inputStream()).use { rar ->
                require(!rar.isPasswordProtected) { "Encrypted archives are unsupported" }
                for (entry in rar.fileHeaders) {
                    require(!entry.isSplitAfter && !entry.isSplitBefore) { "Split archives are unsupported" }
                    add(entry.fileName, entry.isDirectory, entry.fullUnpackSize) { limit ->
                        EditorLimits.LimitedOutput(limit).also { rar.extractFile(entry, it) }.toByteArray()
                    }
                }
            }
            else -> GZIPInputStream(data.inputStream()).use { gzip ->
                // Account for metadata too, including extended path headers and block padding.
                val bounded = BoundedInputStream.builder().setInputStream(gzip)
                    .setMaxCount(EditorLimits.EXPANDED + 8L * 1024 * 1024).get()
                TarArchiveInputStream(bounded, "UTF-8").use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        require(entry.isCheckSumOK && !entry.isSparse && entry.linkFlag in
                            setOf(TarConstants.LF_NORMAL, TarConstants.LF_OLDNORM, TarConstants.LF_DIR)) {
                            "Unsupported or corrupt TAR entry"
                        }
                        add(entry.name, entry.isDirectory, entry.size) { limit -> EditorLimits.read(tar, limit) }
                    }
                    // Finish the gzip stream for checksum verification, with a bound on trailing data.
                    val buffer = ByteArray(8192)
                    while (bounded.read(buffer) >= 0) {}
                    require(bounded.remaining > 0) { "Archive size limit exceeded" }
                }
            }
        }
        require(files.isNotEmpty()) { "Archive is empty" }
        return files
    }
}
