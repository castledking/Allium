package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.EditorPaths
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

/** Shows a loading inventory immediately; only one directory is read, off the server thread. */
internal class FileSeekerGui(
    private val plugin: ServerManager,
    private val player: Player,
    private val path: String
) : GuiHolder {
    override val guiId = "file-seeker"
    private val root = if (plugin.fileManager.baseDirectory.name == "plugins") "plugins" else "server"
    private val contents = Bukkit.createInventory(this, 54, "Files · " + path.ifEmpty { root }.takeLast(45))
    override fun getInventory(): Inventory = contents
    private var entries = emptyList<FileManager.FileEntry>()
    private var page = 1
    private var pages = 1
    private var request = 0
    private var loading = true

    init { contents.setItem(22, item(Material.CLOCK, "Loading folder…", "Only this folder is being read.")) }

    fun loadPage(targetPage: Int) {
        val currentRequest = ++request
        loading = true
        plugin.tasks.file(Runnable {
            val result = runCatching {
                val directory = EditorPaths.resolve(plugin.fileManager.baseDirectory, path)
                    ?.takeIf { it.isDirectory } ?: error("Folder no longer exists")
                plugin.fileManager.listFiles(directory)
                    .filter { EditorPaths.resolve(plugin.fileManager.baseDirectory, it.path) != null }
                    .sortedWith(compareByDescending<FileManager.FileEntry> { it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            }
            if (!plugin.isEnabled) return@Runnable
            plugin.tasks.owner(player, Runnable {
                if (!player.isOnline || plugin.guiManager.getOpenGui(player) !== this || request != currentRequest) return@Runnable
                loading = false
                result.fold(onSuccess = { all ->
                    entries = if (player.hasPermission("servermanager.admin")) all else {
                        val paths = plugin.permissionManager.getPlayerPermissions(player.uniqueId).keys
                        all.filter { entry -> paths.any { path ->
                            path == "*" || entry.path == path || entry.path.startsWith("$path/") ||
                                entry.isDirectory && path.startsWith("${entry.path}/")
                        } }
                    }
                    pages = maxOf(1, (entries.size + 44) / 45)
                    page = targetPage.coerceIn(1, pages)
                    render()
                }, onFailure = { error ->
                    contents.clear()
                    contents.setItem(22, item(Material.BARRIER, "Could not open folder", error.message ?: "Unknown error"))
                    navigation()
                })
            })
        })
    }

    private fun render() {
        contents.clear()
        entries.drop((page - 1) * 45).take(45).forEachIndexed { slot, entry ->
            val access = canAccess(entry.path)
            val material = when {
                !access -> Material.BARRIER
                entry.isDirectory -> material("folder", Material.CHEST)
                entry.extension == "png" -> Material.PAINTING
                entry.canEdit -> material("file", Material.PAPER)
                else -> Material.GRAY_DYE
            }
            val hint = when {
                !access -> "No permission to open this file or folder."
                entry.isDirectory -> "Click to open this folder."
                entry.extension == "png" -> "Click to edit this texture in the web editor."
                entry.canEdit -> "Click to edit in-game. Shift-click for the web editor."
                else -> "Open this folder in the web editor to manage this file."
            }
            contents.setItem(slot, item(material, entry.name, entry.path, hint))
        }
        if (entries.isEmpty()) contents.setItem(22, item(Material.GLASS_PANE, "Empty folder"))
        navigation()
    }

    private fun navigation() {
        if (path.isNotEmpty()) contents.setItem(45, item(Material.ARROW, "Parent folder"))
        if (page > 1) contents.setItem(48, item(Material.ARROW, "Previous page"))
        contents.setItem(49, item(Material.BOOK, "Page $page / $pages", "${entries.size} items", "$root/$path"))
        if (page < pages) contents.setItem(50, item(Material.ARROW, "Next page"))
        contents.setItem(53, item(Material.ENDER_EYE, "Open web editor", "Start an editor session in this folder."))
    }

    override fun click(player: Player, slot: Int, click: ClickType) {
        if (loading) return
        if (slot == 48 && page > 1) { page--; render(); return }
        if (slot == 50 && page < pages) { page++; render(); return }
        val entry = entries.getOrNull((page - 1) * 45 + slot).takeIf { slot in 0..44 }
        if (entry != null && !canAccess(entry.path)) return
        val nextPath = when {
            slot == 45 && path.isNotEmpty() -> path.substringBeforeLast('/', "")
            entry?.isDirectory == true -> entry.path
            else -> null
        }
        val editPath = when {
            slot == 53 -> path
            entry != null && (entry.canEdit || entry.extension == "png") -> entry.path
            else -> null
        }
        if (nextPath == null && editPath == null) return
        // InventoryClickEvent forbids opening another inventory during its update.
        plugin.tasks.owner(player, Runnable {
            if (plugin.guiManager.getOpenGui(player) !== this || !player.isOnline) return@Runnable
            if (nextPath != null) plugin.guiManager.openFileSeeker(player, nextPath)
            else if (entry != null && entry.canEdit && !click.isShiftClick) {
                plugin.guiManager.openFileEditor(player, entry.path)
            } else {
                player.closeInventory()
                player.performCommand("sm editor" + if (editPath!!.isEmpty()) "" else " $editPath")
            }
        })
    }

    private fun canAccess(relative: String): Boolean = player.hasPermission("servermanager.admin") ||
        plugin.permissionManager.hasAccess(player.uniqueId, relative) ||
        plugin.permissionManager.getPlayerPermissions(player.uniqueId).keys.any { it.startsWith(relative.trimEnd('/') + "/") }

    private fun material(key: String, fallback: Material): Material =
        plugin.config.getString("gui.materials.$key")?.let(Material::matchMaterial) ?: fallback

    private fun item(material: Material, name: String, vararg lore: String): ItemStack = ItemStack(material).also { stack ->
        stack.itemMeta?.let { meta ->
            meta.setDisplayName("§b$name")
            meta.lore = lore.map { "§7$it" }
            stack.itemMeta = meta
        }
    }
}
