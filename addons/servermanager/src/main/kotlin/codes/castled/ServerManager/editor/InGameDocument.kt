package codes.castled.ServerManager.editor

import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.configuration.serialization.ConfigurationSerializable
import org.bukkit.inventory.ItemStack
import java.io.File

/** Document operations adapted from InGameFileEditor's section and list editors.
 * Lists retain their original YAML types, rather than coercing everything to strings.
 */
class InGameDocument private constructor(val path: String, val yaml: YamlConfiguration?, private val lines: MutableList<String>?, content: String) {
    var baseline: String = content
        private set
    var dirty = false
        private set
    private data class ListCheckpoint(val key: String, val values: List<*>, val dirty: Boolean)
    private var checkpoint: ListCheckpoint? = null
    val listPath get() = checkpoint?.key
    val listChanged get() = checkpoint?.let { list(it.key) != it.values } == true

    companion object {
        /** File IO and ordinary YAML parsing stay on the worker. Bukkit deserializers for items
         * and other tagged objects must run when the player owner resumes the open operation. */
        internal fun prepare(root: File, path: String): () -> InGameDocument {
            val file = EditorPaths.resolve(root, path)?.takeIf { it.isFile } ?: error("File not found")
            val content = EditorLimits.read(file.toPath(), EditorLimits.TEXT).decodeToString(throwOnInvalidSequence = true)
            if ("==" in content) return { parse(path, content) }
            val parsed = parse(path, content)
            return { parsed }
        }

        internal fun parse(path: String, content: String): InGameDocument {
            val yaml = if (path.substringAfterLast('.').lowercase() in setOf("yml", "yaml")) YamlConfiguration().apply {
                options().parseComments(true)
                loadFromString(content)
            } else null
            return InGameDocument(path, yaml, if (yaml == null) content.split('\n').toMutableList() else null, content)
        }

        fun newScalar(input: String): Any {
            val parsed = runCatching { YamlConfiguration().apply { loadFromString("value: $input") }.get("value") }.getOrNull()
            // Commands/messages often contain colons or YAML-like brackets. They
            // are still a single chat value, not an instruction to create a map.
            return if (parsed is String || parsed is Number || parsed is Boolean) parsed else input
        }

        private fun replacement(input: String, previous: Any?): Any = when (previous) {
            is Boolean -> input.lowercase().let { require(it == "true" || it == "false") { "Enter true or false." }; it.toBoolean() }
            is Int -> input.toInt()
            is Long -> input.toLong()
            is Double -> input.toDouble().also { require(it.isFinite()) { "Enter a finite number." } }
            is Float -> input.toFloat().also { require(it.isFinite()) { "Enter a finite number." } }
            is ConfigurationSerializable -> error("Cannot replace a serialized object with text.")
            is Map<*, *>, is Collection<*> -> error("Use the web editor to edit nested list objects.")
            else -> input
        }
    }

    fun keys(section: String): List<String> = (if (section.isEmpty()) yaml else yaml?.getConfigurationSection(section))
        ?.getKeys(false)?.toList().orEmpty()
    fun value(key: String): Any? = yaml?.get(key)
    fun list(key: String): List<*> = yaml?.getList(key)?.toList() ?: error("This key is not a list")
    fun lineValues(): List<String> = lines?.toList().orEmpty()
    fun serialize(): String = yaml?.saveToString() ?: lines!!.joinToString("\n")
    fun saved(snapshot: String) {
        baseline = snapshot
        dirty = serialize() != snapshot
        if (!dirty) listPath?.let { openList(it) }
    }

    fun openList(key: String) {
        checkpoint = ListCheckpoint(key, list(key), dirty)
    }

    fun closeList(discard: Boolean = false) {
        val original = checkpoint ?: return
        if (discard) {
            yaml!!.set(original.key, original.values)
            dirty = original.dirty
        }
        checkpoint = null
    }

    fun setItem(key: String, item: ItemStack, replace: Boolean = false) {
        require(yaml != null && key.isNotBlank()) { "Choose a YAML key." }
        if (replace) require(yaml.isItemStack(key)) { "Choose an existing item." }
        else require(!yaml.contains(key)) { "Choose a new key." }
        require(!item.type.isAir && item.amount > 0) { "Hold the item you want to store." }
        yaml.set(key, item.clone())
        dirty = true
    }

    fun setScalar(key: String, input: String) {
        require(yaml != null && !yaml.isConfigurationSection(key) && !yaml.isList(key)) { "Choose a scalar value." }
        yaml.set(key, replacement(input, yaml.get(key)))
        dirty = true
    }

    fun create(key: String, kind: String, input: String = "") {
        require(yaml != null && key.isNotBlank() && !yaml.contains(key)) { "Choose a new, non-empty key." }
        when (kind) {
            "section" -> yaml.createSection(key)
            "list" -> yaml.set(key, emptyList<Any>())
            else -> yaml.set(key, newScalar(input))
        }
        dirty = true
    }

    fun delete(key: String) { require(yaml != null); yaml.set(key, null); dirty = true }
    fun addList(key: String, input: String) { setList(key, list(key) + newScalar(input)) }
    fun editList(key: String, index: Int, input: String) {
        val updated = list(key).toMutableList()
        updated[index] = replacement(input, updated[index])
        setList(key, updated)
    }
    fun removeList(key: String, index: Int) { val updated = list(key).toMutableList(); updated.removeAt(index); setList(key, updated) }
    fun clearList(key: String) { setList(key, emptyList<Any>()) }
    private fun setList(key: String, values: List<*>) { yaml!!.set(key, values); dirty = true }
    fun setLine(index: Int, input: String) { lines!![index] = input; dirty = true }
    fun addLine(input: String) { lines!!.add(if (lines.lastOrNull() == "") lines.lastIndex else lines.size, input); dirty = true }
    fun removeLine(index: Int) { lines!!.removeAt(index); dirty = true }
}
