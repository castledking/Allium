package codes.castled.ServerManager.editor

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Immutable owner-thread snapshot. Commit under the same lock as web edits. */
internal class InGameSave(
    private val path: String,
    private val baseline: String,
    private val snapshot: String,
    private val backup: Backup
) {
    enum class Backup { NONE, BEFORE, AFTER }

    /** A failed BEFORE copy prevents saving. A failed AFTER copy must still acknowledge the saved revision. */
    fun commit(ops: EditorFileOps): String? = synchronized(ops) {
        val file = ops.resolveUnderBase(path)?.takeIf { it.isFile } ?: error("File no longer exists")
        val next = snapshot.encodeToByteArray(throwOnInvalidSequence = true)
        require(next.size <= EditorLimits.TEXT) { "File exceeds the editor size limit" }
        val current = EditorLimits.read(file.toPath(), EditorLimits.TEXT)
        require(current.contentEquals(baseline.toByteArray())) {
            "File changed outside this editor. Reopen it and merge your edits before saving."
        }
        if (backup == Backup.BEFORE) copy(file.toPath(), current)
        if (!current.contentEquals(next)) check(ops.atomicWriteBytes(file, next)) { "Save verification failed" }
        if (backup == Backup.AFTER) {
            try {
                copy(file.toPath(), next)
            } catch (error: Exception) {
                return error.message ?: error.javaClass.simpleName
            }
        }
        null
    }

    private fun copy(file: Path, bytes: ByteArray) {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS"))
        val target = Files.createTempFile(file.parent, "${file.fileName}.$stamp-", ".bak")
        try {
            Files.write(target, bytes, NOFOLLOW_LINKS)
        } catch (failure: Exception) {
            Files.deleteIfExists(target)
            throw failure
        }
    }
}
