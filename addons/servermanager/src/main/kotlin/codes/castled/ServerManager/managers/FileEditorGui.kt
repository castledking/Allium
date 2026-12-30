package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import codes.castled.ServerManager.editor.InGameDocument
import codes.castled.ServerManager.editor.InGameSave
import codes.castled.ServerManager.editor.InGameSave.Backup
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

/** InGameFileEditor's section/list workflow, using ServerManager's paths and permissions. */
internal class FileEditorGui(private val plugin: ServerManager, private val player: Player, private val path: String) : GuiHolder {
    override val guiId = "file-editor"
    private val contents = Bukkit.createInventory(this, 54, "Edit · " + path.substringAfterLast('/').take(40))
    override fun getInventory(): Inventory = contents
    private var document: InGameDocument? = null
    private var section = ""
    private val listPath get() = document?.listPath
    private var page = 1
    private var pages = 1
    private var keys = emptyList<String>()
    private var saving = false

    init { contents.setItem(22, guiItem(Material.CLOCK, "Loading file…")) }

    fun load() {
        if (!canView()) return
        plugin.tasks.file(Runnable {
            val loaded = runCatching { InGameDocument.prepare(plugin.fileManager.baseDirectory, path) }
            if (!plugin.isEnabled) return@Runnable
            plugin.tasks.owner(player, Runnable {
                if (!active() || !canView()) return@Runnable
                loaded.mapCatching { it() }.fold(onSuccess = { document = it; render() }, onFailure = {
                    contents.clear()
                    contents.setItem(22, guiItem(Material.BARRIER, "Could not open file", it.message ?: "Unknown error"))
                    contents.setItem(45, guiItem(Material.ARROW, "Back to folder"))
                })
            })
        })
    }

    private fun active() = player.isOnline && plugin.guiManager.getOpenGui(player) === this
    private fun canView(): Boolean {
        if (player.hasPermission("servermanager.admin") || plugin.permissionManager.hasAccess(player.uniqueId, path)) return true
        player.sendMessage("§cYou do not have permission to view this file.")
        plugin.tasks.owner(player, Runnable { if (active()) player.closeInventory() })
        return false
    }
    private fun editable(): Boolean = player.hasPermission("servermanager.admin") || plugin.permissionManager.canEdit(player.uniqueId, path)
    private fun child(key: String) = if (section.isEmpty()) key else "$section.$key"
    private fun brief(value: Any?) = if (value is ItemStack) "${value.amount} × ${value.type.name}"
        else (value?.toString() ?: "null").replace('\n', ' ').take(150)

    private fun render() {
        val doc = document ?: return
        val mayEdit = editable()
        contents.clear()
        val list = listPath
        val rows = when {
            list != null -> doc.list(list)
            doc.yaml == null -> doc.lineValues()
            else -> null
        }
        keys = rows?.indices?.map { it.toString() } ?: doc.keys(section)
        pages = maxOf(1, (keys.size + 44) / 45)
        page = page.coerceIn(1, pages)
        keys.drop((page - 1) * 45).take(45).forEachIndexed { slot, key ->
            val value = if (rows != null) rows[key.toInt()] else doc.value(child(key))
            val isSection = list == null && doc.yaml?.isConfigurationSection(child(key)) == true
            val isList = list == null && value is List<*>
            val name = if (list != null || doc.yaml == null) "${key.toInt() + 1}: ${brief(value)}" else key
            val (material, hint) = when {
                isSection -> Material.CHEST to "Click to open section."
                isList -> Material.WRITABLE_BOOK to "Click to open list."
                value is ItemStack && list == null -> Material.SHULKER_BOX to "Click to replace using your main hand."
                value is ItemStack || value is Map<*, *> || value is Collection<*> -> Material.BOOK to "Edit nested objects in the web editor."
                else -> Material.PAPER to "Click to edit this value in chat."
            }
            val lore = if (mayEdit) arrayOf(hint, "Shift-right-click to delete (with confirmation).")
                else arrayOf(if (isSection || isList) hint else "View only")
            contents.setItem(slot, guiItem(material, name, brief(value), *lore))
        }
        contents.setItem(45, guiItem(Material.ARROW, "Back", when {
            list != null && doc.listChanged -> "Click to keep edits. Shift-click to discard list edits."
            list != null -> "Return to the section."
            section.isNotEmpty() -> "Parent section."
            else -> "Return to the folder."
        }))
        if (mayEdit && !saving) {
            contents.setItem(46, when {
                list != null -> guiItem(Material.LIME_DYE, "Add list entry")
                doc.yaml == null -> guiItem(Material.LIME_DYE, "Add line")
                else -> guiItem(Material.LIME_DYE, "New value", "Shift-click to store a copy of your main-hand item.")
            })
            if (list != null) contents.setItem(47, guiItem(Material.TNT, "Clear list", "Asks for confirmation first."))
            else if (doc.yaml != null) {
                contents.setItem(47, guiItem(Material.CHEST, "New section"))
                contents.setItem(51, guiItem(Material.WRITABLE_BOOK, "New list"))
            }
            contents.setItem(52, guiItem(Material.CHEST_MINECART, "Backup and save", "Click to back up the previous file before saving.",
                "Shift-click to save first and back up the new file."))
            contents.setItem(53, guiItem(Material.LIME_STAINED_GLASS_PANE, if (list == null) "Save and close" else "Save file and return to section",
                "Shift-click to save and keep editing."))
        }
        if (page > 1) contents.setItem(48, guiItem(Material.ARROW, "Previous page"))
        contents.setItem(49, guiItem(if (saving) Material.CLOCK else Material.BOOK,
            if (saving) "Saving…" else "Page $page / $pages", list ?: section.ifEmpty { path },
            if (doc.dirty) "Unsaved changes — use Save before closing." else "No unsaved changes."))
        if (page < pages) contents.setItem(50, guiItem(Material.ARROW, "Next page"))
    }

    override fun click(player: Player, slot: Int, click: ClickType) {
        if (saving || !canView()) return
        if (slot == 45) {
            later {
                when {
                    listPath != null && click.isShiftClick && document?.listChanged == true ->
                        confirm("Discard edits to $listPath?", "Discard list edits") { leaveList(true) }
                    listPath != null -> leaveList()
                    section.isNotEmpty() -> { section = section.substringBeforeLast('.', ""); page = 1; render() }
                    document?.dirty == true -> confirm("Discard unsaved changes?", "Discard and go back") { folder() }
                    else -> folder() }
            }
            return
        }
        val doc = document ?: return
        if (slot == 48 && page > 1) { page--; render(); return }
        if (slot == 50 && page < pages) { page++; render(); return }
        val key = if (slot in 0..44) keys.getOrNull((page - 1) * 45 + slot) else null
        if (key != null && !click.isShiftClick && listPath == null && doc.yaml != null) {
            val full = child(key)
            if (doc.yaml.isConfigurationSection(full)) { section = full; page = 1; render(); return }
            if (doc.yaml.isList(full)) { doc.openList(full); page = 1; render(); return }
        }
        if (!editable()) { player.sendMessage("§cYou have view access only."); return }
        later {
            if (!editable()) return@later
            if (key != null) {
                val list = listPath
                if (click.isShiftClick && click.isRightClick) {
                    confirm("Delete ${if (list != null || doc.yaml == null) "entry ${key.toInt() + 1}" else child(key)}?", "Delete") {
                        when { list != null -> doc.removeList(list, key.toInt()); doc.yaml == null -> doc.removeLine(key.toInt()); else -> doc.delete(child(key)) }
                    }
                } else {
                    val previous = when { list != null -> doc.list(list)[key.toInt()]; doc.yaml == null -> doc.lineValues()[key.toInt()]; else -> doc.value(child(key)) }
                    if (previous is ItemStack && list == null) {
                        val item = heldItem() ?: return@later
                        val full = child(key)
                        confirm("Replace $full with ${brief(item)}?", "Replace item") {
                            doc.setItem(full, item, replace = true)
                        }
                        return@later
                    }
                    if (previous is ItemStack || previous is Map<*, *> || previous is Collection<*>) { player.sendMessage("§eUse the web editor for nested list objects."); return@later }
                    prompt("Enter the new value:", previous?.toString()) { input ->
                        when { list != null -> doc.editList(list, key.toInt(), input); doc.yaml == null -> doc.setLine(key.toInt(), input); else -> doc.setScalar(child(key), input) }
                    }
                }
                return@later
            }
            when (slot) {
                46 -> when {
                    listPath != null -> prompt("Enter a value to add to the list:") { doc.addList(listPath!!, it) }
                    doc.yaml == null -> prompt("Enter a new line:") { doc.addLine(it) }
                    click.isShiftClick -> create("item", heldItem() ?: return@later)
                    else -> create("value")
                }
                47 -> if (listPath != null) confirm("Clear all ${doc.list(listPath!!).size} list entries?", "Clear list") { doc.clearList(listPath!!) } else if (doc.yaml != null) create("section")
                51 -> if (doc.yaml != null && listPath == null) create("list")
                52 -> save(if (click.isShiftClick) Backup.AFTER else Backup.BEFORE, close = false)
                53 -> save(Backup.NONE, close = !click.isShiftClick)
            }
        }
    }

    private fun heldItem(): ItemStack? {
        val item = player.inventory.itemInMainHand
        if (!item.type.isAir && item.amount > 0) return item.clone()
        player.sendMessage("§eHold the item you want to store in your main hand.")
        return null
    }

    private fun create(kind: String, item: ItemStack? = null) {
        prompt("Enter the name for the new $kind:") { name ->
            require(name.isNotBlank() && '.' !in name) { "Enter a key name without dots." }
            val full = child(name.trim())
            when {
                item != null -> document!!.setItem(full, item)
                kind == "value" -> prompt("Enter a value (text, true/false, or a number):") { document!!.create(full, kind, it) }
                else -> document!!.create(full, kind)
            }
        }
    }

    private fun prompt(message: String, previous: String? = null, action: (String) -> Unit) {
        plugin.guiManager.awaitInput(player, message, previous) { input ->
            if (!player.isOnline || !canView()) return@awaitInput
            plugin.guiManager.openGui(player, this)
            if (input != null) runCatching { require(editable()) { "You no longer have edit permission." }; action(input) }
                .onFailure { player.sendMessage("§c${it.message ?: "Invalid value"}") }
            render()
        }
    }

    private fun confirm(question: String, label: String, action: () -> Unit) {
        plugin.guiManager.openGui(player, ConfirmationGui(plugin, question, label) { yes ->
            if (!player.isOnline || !canView()) return@ConfirmationGui
            plugin.guiManager.openGui(player, this)
            if (yes) runCatching { require(editable()) { "You no longer have edit permission." }; action() }
                .onFailure { player.sendMessage("§c${it.message}") }
            if (active()) render()
        })
    }

    private fun folder() { plugin.guiManager.openFileSeeker(player, path.substringBeforeLast('/', "")) }
    private fun leaveList(discard: Boolean = false) {
        document!!.closeList(discard)
        page = 1
        render()
    }

    private fun closeAfterSave() {
        if (listPath != null) leaveList() else folder()
    }

    private fun later(action: () -> Unit) {
        val view = keys
        val selectedPage = page
        plugin.tasks.owner(player, Runnable {
            if (active() && !saving && keys === view && page == selectedPage && canView()) action()
        })
    }

    private fun save(backup: Backup, close: Boolean) {
        val doc = document ?: return
        if (!editable()) return
        if (!doc.dirty && backup == Backup.NONE) { if (close) closeAfterSave(); return }
        val snapshot = runCatching { if (doc.dirty) doc.serialize() else doc.baseline }.getOrElse {
            player.sendMessage("§cCould not serialize file: ${it.message}")
            return
        }
        val pending = InGameSave(path, doc.baseline, snapshot, backup)
        saving = true
        render()
        plugin.tasks.file(Runnable {
            val result = runCatching { pending.commit(plugin.editorAuditManager.fileOps()) }
            if (!plugin.isEnabled) return@Runnable
            plugin.tasks.owner(player, Runnable {
                saving = false
                result.fold(onSuccess = { warning ->
                    if (doc.dirty) doc.saved(snapshot)
                    player.sendMessage(when {
                        warning != null -> "§eSaved $path, but backup failed: $warning"
                        backup == Backup.BEFORE -> "§aSaved $path and backed up the previous version."
                        backup == Backup.AFTER -> "§aSaved $path and backed up the new version."
                        else -> "§aSaved $path."
                    })
                    if (active() && canView()) {
                        if (close) closeAfterSave() else render()
                    }
                }, onFailure = {
                    player.sendMessage("§cCould not save: ${it.message}")
                    if (active() && canView()) render()
                })
            })
        })
    }
}

private class ConfirmationGui(private val plugin: ServerManager, question: String, label: String, private val answer: (Boolean) -> Unit) : GuiHolder {
    override val guiId = "confirmation"
    private val contents = Bukkit.createInventory(this, 27, "Confirm action")
    override fun getInventory(): Inventory = contents
    init {
        contents.setItem(11, guiItem(Material.RED_WOOL, label, question))
        contents.setItem(13, guiItem(Material.PAPER, question))
        contents.setItem(15, guiItem(Material.GRAY_WOOL, "Cancel", "Keep everything as it is."))
    }
    override fun click(player: Player, slot: Int, click: ClickType) {
        if (slot != 11 && slot != 15) return
        plugin.tasks.owner(player, Runnable {
            if (player.isOnline && plugin.guiManager.getOpenGui(player) === this) answer(slot == 11)
        })
    }
}

private fun guiItem(material: Material, name: String, vararg lore: String): ItemStack = ItemStack(material).also { stack ->
    stack.itemMeta?.let { meta ->
        meta.setDisplayName("§b$name")
        meta.lore = lore.map { "§7$it" }
        stack.itemMeta = meta
    }
}
