package codes.castled.ServerManager.editor

/**
 * A single action requested by the web editor.
 *
 * Every operation is audited. [mutating] operations additionally require approval
 * (`/sm applyedits <token>`) unless the session has been trusted with
 * `/sm trusteditor <token>`.
 */
sealed class EditorOperation {

    /** Short verb shown in the chat header, e.g. "edited", "renamed". */
    abstract val verb: String

    /** Paths this operation touches, relative to the configured editor root. */
    abstract val paths: List<String>

    /** Whether the operation changes files on disk. */
    open val mutating: Boolean get() = true

    class UploadedFile(val name: String, val data: ByteArray)

    data class Write(val path: String, val content: String) : EditorOperation() {
        override val verb get() = "edited"
        override val paths get() = listOf(path)
    }

    /** Replaces a file with raw bytes (the texture editor saving a PNG). */
    class WriteBytes(val path: String, val data: ByteArray) : EditorOperation() {
        override val verb get() = "edited"
        override val paths get() = listOf(path)
    }

    data class CreateFolder(val path: String) : EditorOperation() {
        override val verb get() = "created folder"
        override val paths get() = listOf(path)
    }

    data class Rename(val path: String, val newPath: String, val overwrite: Boolean) : EditorOperation() {
        override val verb get() = if (isMove) "moved" else "renamed"
        override val paths get() = listOf(path, newPath)

        /** A move changes the parent directory; a rename only changes the file name. */
        val isMove: Boolean get() = path.substringBeforeLast('/', "") != newPath.substringBeforeLast('/', "")
    }

    /**
     * Replace every literal occurrence of [query] with [replaceWith] inside one
     * file ("replace all" from the directory search panel).
     */
    data class ReplaceAll(val path: String, val query: String, val replaceWith: String, val caseSensitive: Boolean) : EditorOperation() {
        override val verb get() = "edited"
        override val paths get() = listOf(path)
    }

    /**
     * Replace exactly one occurrence located by line and column (0-based), only
     * when that spot still matches [expect] — the text the browser saw when it
     * produced the search result.
     */
    data class ReplaceOne(
        val path: String,
        val line: Int,
        val start: Int,
        val end: Int,
        val expect: String,
        val replaceWith: String
    ) : EditorOperation() {
        override val verb get() = "edited"
        override val paths get() = listOf(path)
    }

    data class Delete(val targets: List<String>) : EditorOperation() {
        override val verb get() = "deleted"
        override val paths get() = targets
    }

    data class Duplicate(val targets: List<String>) : EditorOperation() {
        override val verb get() = "duplicated"
        override val paths get() = targets
    }

    data class Archive(val targets: List<String>, val destination: String) : EditorOperation() {
        override val verb get() = "archived"
        override val paths get() = targets + destination
    }

    data class Unarchive(val path: String) : EditorOperation() {
        override val verb get() = "extracted"
        override val paths get() = listOf(path)
    }

    class Upload(val dir: String, val files: List<UploadedFile>) : EditorOperation() {
        override val verb get() = "uploaded"
        override val paths get() = files.map { if (dir.isEmpty()) it.name else "$dir/${it.name}" }
    }

    data class Download(val targets: List<String>) : EditorOperation() {
        override val verb get() = "downloaded"
        override val paths get() = targets
        // Reads only; the browser is waiting on the bytes, so it is never staged.
        override val mutating get() = false
    }
}
