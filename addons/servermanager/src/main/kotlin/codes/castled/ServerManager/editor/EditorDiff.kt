package codes.castled.ServerManager.editor

/**
 * Minimal unified-diff engine used to render editor changes in chat.
 *
 * Common leading/trailing lines are trimmed before the LCS runs, which keeps a
 * typical config edit down to a handful of lines even in a very large file. If
 * the remaining window is still too big to diff exactly the result is marked
 * [Result.approximate] and reported as a whole-block replacement.
 */
object EditorDiff {

    enum class LineType { CONTEXT, ADD, REMOVE }

    data class DiffLine(val type: LineType, val text: String)

    data class Hunk(
        val oldStart: Int,
        val oldCount: Int,
        val newStart: Int,
        val newCount: Int,
        val lines: List<DiffLine>
    ) {
        val header: String get() = "@@ -$oldStart,$oldCount +$newStart,$newCount @@"
    }

    data class Result(
        val hunks: List<Hunk>,
        val added: Int,
        val removed: Int,
        val approximate: Boolean = false,
        val binary: Boolean = false
    ) {
        val isEmpty: Boolean get() = added == 0 && removed == 0
    }

    /** Above this many LCS cells we stop diffing exactly and report a block replace. */
    private const val MAX_LCS_CELLS = 2_000_000L

    val EMPTY = Result(emptyList(), 0, 0)

    fun unified(oldText: String, newText: String, context: Int = 3): Result {
        if (oldText == newText) return EMPTY
        if (isBinary(oldText) || isBinary(newText)) {
            return Result(emptyList(), 0, 0, binary = true)
        }

        val old = splitLines(oldText)
        val new = splitLines(newText)

        var prefix = 0
        while (prefix < old.size && prefix < new.size && old[prefix] == new[prefix]) prefix++

        var suffix = 0
        while (suffix < old.size - prefix && suffix < new.size - prefix &&
            old[old.size - 1 - suffix] == new[new.size - 1 - suffix]
        ) suffix++

        val oldMid = old.subList(prefix, old.size - suffix)
        val newMid = new.subList(prefix, new.size - suffix)
        if (oldMid.isEmpty() && newMid.isEmpty()) return EMPTY

        val approximate = oldMid.size.toLong() * newMid.size.toLong() > MAX_LCS_CELLS
        val middle = if (approximate) blockReplace(oldMid, newMid) else lcsScript(oldMid, newMid)

        val script = ArrayList<DiffLine>(prefix + middle.size + suffix)
        for (i in 0 until prefix) script += DiffLine(LineType.CONTEXT, old[i])
        script += middle
        for (i in 0 until suffix) script += DiffLine(LineType.CONTEXT, old[old.size - suffix + i])

        val added = script.count { it.type == LineType.ADD }
        val removed = script.count { it.type == LineType.REMOVE }
        return Result(buildHunks(script, context), added, removed, approximate = approximate)
    }

    /** Diff against an empty document, used for newly created files. */
    fun added(newText: String, context: Int = 3): Result = unified("", newText, context)

    private fun isBinary(text: String): Boolean = text.contains('\u0000')

    private fun splitLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val parts = text.split("\n").map { it.removeSuffix("\r") }
        // A trailing newline is a line terminator, not an extra empty line.
        return if (parts.last().isEmpty()) parts.dropLast(1) else parts
    }

    private fun blockReplace(old: List<String>, new: List<String>): List<DiffLine> {
        val out = ArrayList<DiffLine>(old.size + new.size)
        old.forEach { out += DiffLine(LineType.REMOVE, it) }
        new.forEach { out += DiffLine(LineType.ADD, it) }
        return out
    }

    private fun lcsScript(old: List<String>, new: List<String>): List<DiffLine> {
        val n = old.size
        val m = new.size
        // lengths[i][j] = LCS length of old[i..] and new[j..], flattened row-major.
        val width = m + 1
        val lengths = IntArray((n + 1) * width)
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                lengths[i * width + j] = if (old[i] == new[j]) {
                    lengths[(i + 1) * width + (j + 1)] + 1
                } else {
                    maxOf(lengths[(i + 1) * width + j], lengths[i * width + (j + 1)])
                }
            }
        }

        val out = ArrayList<DiffLine>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                old[i] == new[j] -> {
                    out += DiffLine(LineType.CONTEXT, old[i]); i++; j++
                }
                lengths[(i + 1) * width + j] >= lengths[i * width + (j + 1)] -> {
                    out += DiffLine(LineType.REMOVE, old[i]); i++
                }
                else -> {
                    out += DiffLine(LineType.ADD, new[j]); j++
                }
            }
        }
        while (i < n) out += DiffLine(LineType.REMOVE, old[i++])
        while (j < m) out += DiffLine(LineType.ADD, new[j++])
        return out
    }

    private fun buildHunks(script: List<DiffLine>, context: Int): List<Hunk> {
        val changed = script.indices.filter { script[it].type != LineType.CONTEXT }
        if (changed.isEmpty()) return emptyList()

        // Line number (1-based) that each script entry occupies on either side.
        val oldNo = IntArray(script.size)
        val newNo = IntArray(script.size)
        var o = 1
        var nw = 1
        script.forEachIndexed { idx, line ->
            oldNo[idx] = o
            newNo[idx] = nw
            when (line.type) {
                LineType.CONTEXT -> { o++; nw++ }
                LineType.REMOVE -> o++
                LineType.ADD -> nw++
            }
        }

        val ranges = ArrayList<IntRange>()
        var start = maxOf(0, changed.first() - context)
        var end = minOf(script.size - 1, changed.first() + context)
        for (idx in changed.drop(1)) {
            if (idx - context <= end + 1) {
                end = minOf(script.size - 1, idx + context)
            } else {
                ranges += start..end
                start = maxOf(0, idx - context)
                end = minOf(script.size - 1, idx + context)
            }
        }
        ranges += start..end

        return ranges.map { range ->
            val lines = script.subList(range.first, range.last + 1)
            Hunk(
                oldStart = oldNo[range.first],
                oldCount = lines.count { it.type != LineType.ADD },
                newStart = newNo[range.first],
                newCount = lines.count { it.type != LineType.REMOVE },
                lines = lines.toList()
            )
        }
    }
}
