package codes.castled.ServerManager.web

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** A bounded, read-on-demand tail. No process, terminal, or global logging hooks. */
internal class ConsoleLog(private val file: Path) {
    private var fileKey: Any? = null
    private var offset = 0L
    private var sequence = 0L
    private val lines = ArrayDeque<Pair<Long, String>>()
    private val partial = ByteArrayOutputStream()
    private val sensitive = Regex("""(?i)(?:/#\w{40,}|\b(?:password|passwd|secret|api[_-]?key|authorization|bearer|token)\b[ :=]|/(?:login|register|changepassword)\s|/api/webhooks/)""")

    @Synchronized
    fun read(after: Long): JSONObject {
        if (Files.isRegularFile(file, NOFOLLOW_LINKS)) {
            val attrs = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (fileKey != attrs.fileKey() || offset > attrs.size()) {
                fileKey = attrs.fileKey()
                offset = 0
                partial.reset()
            }
            val start = maxOf(offset, attrs.size() - 256 * 1024)
            var incomplete = start != offset
            if (incomplete) partial.reset()
            RandomAccessFile(file.toFile(), "r").use {
                it.seek(start)
                val buffer = ByteArray((attrs.size() - start).toInt())
                it.readFully(buffer)
                offset = it.filePointer
                for (b in buffer) {
                    if (b.toInt() == 10) {
                        if (!incomplete) {
                            val line = partial.toString(Charsets.UTF_8).trimEnd('\r')
                            if (lines.size >= 500) lines.removeFirst()
                            lines.addLast(++sequence to if (sensitive.containsMatchIn(line)) "[sensitive line hidden]" else line)
                        }
                        incomplete = false
                        partial.reset()
                    } else if (!incomplete && partial.size() < 4096) partial.write(b.toInt())
                }
            }
        }
        val page = JSONArray()
        for ((id, text) in lines) if (id > after) page.put(JSONObject().put("id", id).put("text", text))
        return JSONObject().put("last", sequence).put("lines", page)
    }
}
