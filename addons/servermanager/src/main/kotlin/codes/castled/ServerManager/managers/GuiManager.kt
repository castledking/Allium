package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.AsyncPlayerChatEvent
import codes.castled.ServerManager.sendMessage
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import java.util.UUID
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.ConcurrentHashMap

interface GuiHolder : InventoryHolder {
    val guiId: String
    fun click(player: Player, slot: Int, click: ClickType) {}
}

class GuiManager(private val plugin: ServerManager) : Listener {

    private val openGuis = ConcurrentHashMap<Player, GuiHolder>()
    private val guiLayouts = mutableMapOf<String, GuiLayout>()
    private class Input(val player: Player, val answer: (String?) -> Unit)
    private val inputs = ConcurrentHashMap<UUID, Input>()

    fun load() {
        plugin.server.pluginManager.registerEvents(this, plugin)
        loadLayouts()
    }

    fun reload() {
        loadLayouts()
    }

    private fun loadLayouts() {
        guiLayouts.clear()
        plugin.guiLayoutManager.load()
    }

    fun openGui(player: Player, gui: GuiHolder) {
        inputs.remove(player.uniqueId)
        openGuis[player] = gui
        player.openInventory(gui.inventory)
    }

    fun openFileSeeker(player: Player, path: String = "") {
        val gui = FileSeekerGui(plugin, player, path)
        openGui(player, gui)
        gui.loadPage(1)
    }

    fun openFileEditor(player: Player, path: String) {
        val gui = FileEditorGui(plugin, player, path)
        openGui(player, gui)
        gui.load()
    }

    fun awaitInput(player: Player, prompt: String, previous: String? = null, answer: (String?) -> Unit) {
        val lease = Input(player, answer)
        inputs[player.uniqueId] = lease
        player.closeInventory()
        player.sendMessage(Component.text(prompt))
        player.sendMessage(Component.text("Type cancel to go back. Input expires after two minutes."))
        if (previous != null) player.sendMessage(Component.text("[Use current value]")
            .clickEvent(ClickEvent.suggestCommand(previous))
            .hoverEvent(HoverEvent.showText(Component.text(previous.take(1000)))))
        plugin.tasks.owner(player, Runnable {
            if (inputs.remove(player.uniqueId, lease) && player.isOnline) {
                player.sendMessage("§eEditor input timed out.")
                answer(null)
            }
        }, 2400L)
    }

    @EventHandler
    fun onChat(event: AsyncPlayerChatEvent) {
        val player = event.player
        val lease = inputs[player.uniqueId]?.takeIf { it.player === player } ?: return
        event.isCancelled = true
        val input = event.message
        plugin.tasks.owner(player, Runnable {
            if (inputs.remove(player.uniqueId, lease)) lease.answer(if (input.equals("cancel", ignoreCase = true)) null else input)
        })
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        inputs.computeIfPresent(event.player.uniqueId) { _, item -> item.takeUnless { it.player === event.player } }
        plugin.editorSessionManager.closeFor(event.player.uniqueId)
        openGuis.remove(event.player)
    }

    fun closeGui(player: Player) {
        openGuis.remove(player)?.let { holder ->
            player.closeInventory()
        }
    }

    fun getOpenGui(player: Player): GuiHolder? = openGuis[player]

    @EventHandler
    fun onInventoryClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        val holder = openGuis[player] ?: return

        if (event.inventory != holder.inventory) return

        event.setCancelled(true)

        if (event.clickedInventory != holder.inventory) return

        val slot = event.rawSlot
        if (slot < 0 || slot >= holder.inventory.size) return

        holder.click(player, slot, event.click)
    }

    @EventHandler
    fun onInventoryClose(event: InventoryCloseEvent) {
        val player = event.player as? Player ?: return
        val holder = openGuis[player] ?: return
        if (event.inventory == holder.inventory) openGuis.remove(player, holder)
    }

    @EventHandler
    fun onInventoryDrag(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        val holder = openGuis[player] ?: return
        if (event.inventory == holder.inventory && event.rawSlots.any { it < holder.inventory.size }) event.isCancelled = true
    }

    fun shutdown() {
        openGuis.keys.forEach {
            if (plugin.connection.ownsEntity(it)) it.closeInventory()
            else plugin.logger.warning("An open editor must close on player retirement during shutdown")
        }
        openGuis.clear()
        inputs.clear()
    }

    data class GuiLayout(
        val id: String,
        val title: String,
        val size: Int,
        val items: Map<Int, GuiItem>
    )

    data class GuiItem(
        val material: String,
        val name: String,
        val lore: List<String>,
        val action: String?,
        val actionData: String?
    )
}
