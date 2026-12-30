package codes.castled.ServerManager

import codes.castled.ServerManager.commands.*
import codes.castled.ServerManager.editor.EditorAuditManager
import codes.castled.ServerManager.managers.*
import codes.castled.ServerManager.plugins.*
import codes.castled.ServerManager.plugins.world.WorldGate
import codes.castled.ServerManager.web.*
import codes.castled.allium.api.AddonConnection
import codes.castled.allium.scheduler.TaskHandle
import codes.castled.servermanager.ServerManagerAddon
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

class ServerManager : ServerManagerAddon() {
    val connection: AddonConnection get() = allium()
    val regionMode get() = connection.isFolia
    internal val tasks = ManagerTasks(this)
    val configManager by lazy { ConfigManager(this) }
    val fileManager by lazy { FileManager(this) }
    val guiManager by lazy { GuiManager(this) }
    val permissionManager by lazy { PermissionManager(this) }
    val favoriteManager by lazy { FavoriteManager(this) }
    val guiLayoutManager by lazy { GuiLayoutManager(this) }
    val locationManager by lazy { LocationManager(this) }
    val editorBackendClient by lazy { EditorBackendClient(this) }
    val editorSessionManager by lazy { EditorSessionManager(this) }
    val editorAuditManager by lazy { EditorAuditManager(this) }
    val worldGate by lazy { WorldGate(this) }
    val pluginLifecycle by lazy {
        val pipeline = UnloadPipeline(this, PapiReseat(this), ThreadDrain(this))
        PluginLifecycle(this, LifecycleLock(this), pipeline, ServiceReseat(this), worldGate)
    }
    val pluginManagerCommand by lazy { PluginManagerCommand(this) }
    private val editorCommand by lazy { ServerManagerCommand(this) }
    @Volatile var debugLifecycle = false
    private var timer = TaskHandle.NONE
    internal lateinit var panel: PanelServer
    private var initialized = false

    override fun onLoad() {
        val folder = dataFolder.absoluteFile
        folder.mkdirs()
        importSettings(folder) {
            requireNotNull(getResource("config.yml")).bufferedReader().use { it.readText() }
        }
        File(folder, "icon").mkdirs()
        listOf("config.yml", "locations.yml", "messages.yml", "gui.yml", "plugins.yml").forEach {
            if (!File(folder, it).exists()) saveResource(it, false)
        }
    }

    override fun onAddonEnable(connection: AddonConnection) {
        val settings = readPanelSettings()
        panel = PanelServer(this, settings)
        editorSessionManager.ttlMs = settings.ttlMinutes * 60_000L
        configManager.load()
        fileManager.load()
        guiManager.load()
        permissionManager.load()
        favoriteManager.load()
        locationManager.loadLocations()
        worldGate.load()
        server.pluginManager.registerEvents(worldGate, this)
        super.onAddonEnable(connection)
        val permissionCommand = PermissionCommand(this)
        getCommand("editorperm")?.apply {
            setExecutor(permissionCommand)
            tabCompleter = permissionCommand
        }
        getCommand("editorreload")?.setExecutor { sender, _, _, _ ->
            request(sender, name)
            true
        }
        timer = connection.scheduler().repeatOnServer({
            if (regionMode) refreshPluginChoices()
            editorSessionManager.pruneExpired()
            editorAuditManager.remindOwners()
            true
        }, 1000, 5000)
        initialized = true
    }

    // JavaPlugin.getConfig() silently falls back to defaults for malformed YAML.
    private fun readPanelSettings() = PanelSettings.parse(YamlConfiguration().apply { load(File(dataFolder, "config.yml")) })

    override fun reloadExtension(): Boolean {
        if (!initialized) return false
        val folder = dataFolder
        val settings = readPanelSettings()
        for (name in listOf("locations", "permissions", "favorites", "plugins", "gui", "gui_layouts")) {
            val file = File(folder, "$name.yml")
            if (file.exists()) YamlConfiguration().load(file)
        }
        check(worldGate.reload()) { "Could not apply world routing" }
        configManager.reload()
        fileManager.reloadExtensions()
        guiManager.reload()
        permissionManager.reload()
        favoriteManager.reload()
        locationManager.reload()
        val restart = panel.settings != settings
        if (restart) {
            logger.info("Panel settings changed. Restart to use the new panel configuration.")
            if (!settings.enabled || !settings.commands && panel.settings.commands) panel.close()
        }
        return restart
    }

    override fun onAddonDisable() {
        try {
            timer.cancel()
            if (::panel.isInitialized) panel.close()
            editorSessionManager.shutdown()
            tasks.close()
            guiManager.shutdown()
            worldGate.shutdown()
        } finally {
            super.onAddonDisable()
        }
    }

    override fun handleExtension(sender: CommandSender, args: Array<String>): Boolean {
        if (sender !is Player && sender !is ConsoleCommandSender) {
            sender.sendMessage("§cRun ServerManager from a player or the server console.")
            return true
        }
        when (args.firstOrNull()?.lowercase()) {
            "pm" -> {
                if (args.getOrNull(1)?.lowercase() in listOf("list", "deps", "info", "reload")) return false
                pluginManagerCommand.execute(sender, args.drop(1).toTypedArray())
                return args.size > 1
            }
            "watch", "reload" -> return false
            "editorreload" -> {
                if (args.size == 1) request(sender, name) else sender.sendMessage("§e/sm editorreload")
                return true
            }
            "help" -> return handleExtension(sender, emptyArray())
        }
        editorCommand.onCommand(sender, requireNotNull(getCommand("sm")), "sm", args)
        return args.isNotEmpty()
    }

    override fun completeExtension(sender: CommandSender, args: Array<String>): List<String> {
        if (args.firstOrNull().equals("pm", true) && args.size > 1) {
            if (args.size > 2 && args[1].lowercase() in listOf("list", "deps", "info", "reload")) return emptyList()
            return pluginManagerCommand.complete(sender, args.drop(1).toTypedArray(), cachedPluginNames())
        }
        return editorCommand.onTabComplete(sender, requireNotNull(getCommand("sm")), "sm", args).orEmpty()
    }
}

internal fun pluginsFolder(folder: File): File {
    val parent = folder.absoluteFile.parentFile
    return if (parent.name == "addons" && parent.parentFile?.name == "Allium") parent.parentFile.parentFile else parent
}

// The two older installations can coexist on disk. Preserve both originals, never overwrite local edits.
internal fun importSettings(folder: File, defaults: () -> String = { "" }) {
    val plugins = pluginsFolder(folder)
    if (folder == File(plugins, "ServerManager")) return
    val preview = File(folder.parentFile, "AlliumServerManager")
    val standalone = File(plugins, "ServerManager")
    fun copy(from: File, name: String) {
        val source = File(from, name).toPath()
        val target = File(folder, name).toPath()
        if (!Files.isDirectory(from.toPath(), NOFOLLOW_LINKS) || !Files.isRegularFile(source, NOFOLLOW_LINKS)
            || Files.exists(target, NOFOLLOW_LINKS)) return
        Files.createDirectories(target.parent)
        if (name == "config.yml") {
            // Do not duplicate private standalone marketplace credentials in the new addon.
            val settings = YamlConfiguration().apply { load(source.toFile()) }
            val bundled = YamlConfiguration().apply { loadFromString(defaults()) }
            settings.set("license", null)
            settings.set("messages.licenseNoKey", null)
            settings.set("messages.licenseError", null)
            for (section in listOf("panel", "plugin-manager")) {
                if (!settings.contains(section)) bundled.getConfigurationSection(section)?.let {
                    settings.createSection(section, it.getValues(false))
                    settings.setComments(section, bundled.getComments(section))
                }
            }
            Files.writeString(target, settings.saveToString(), java.nio.file.StandardOpenOption.CREATE_NEW)
        } else {
            Files.copy(source, target)
        }
    }
    listOf("reloads.yml", "messages.yml", "watches.yml", "watch-state.json").forEach { copy(preview, it) }
    listOf("config.yml", "plugins.yml", "permissions.yml", "favorites.yml", "locations.yml", "gui.yml",
        "gui_layouts.yml", "messages.yml").forEach { copy(standalone, it) }
    val icons = File(standalone, "icon")
    if (Files.isDirectory(icons.toPath(), NOFOLLOW_LINKS) && !Files.isSymbolicLink(File(folder, "icon").toPath())) {
        icons.listFiles()?.filter { it.extension.equals("png", true) }?.forEach { copy(standalone, "icon/" + it.name) }
    }
}
