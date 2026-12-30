package codes.castled.ServerManager.web

import org.bukkit.configuration.ConfigurationSection
import java.net.URI

/** The HTTP listener always binds IPv4 loopback, even with a public HTTPS reverse proxy. */
internal data class PanelSettings(val enabled: Boolean, val port: Int, val origin: String, val root: String,
                                  val ttlMinutes: Int, val commands: Boolean) {
    companion object {
        fun parse(config: ConfigurationSection): PanelSettings {
            for (key in listOf("panel", "plugin-manager"))
                require(!config.contains(key) || config.isConfigurationSection(key)) { "Expected a section for $key" }
            for (key in listOf("panel.port", "panel.session-minutes"))
                require(!config.contains(key) || config.isInt(key)) { "Expected an integer for $key" }
            for (key in listOf("panel.enabled", "panel.console-commands", "plugin-manager.lifecycle-enabled", "plugin-manager.reloadjar-enabled"))
                require(!config.contains(key) || config.isBoolean(key)) { "Expected a boolean for $key" }
            val port = config.getInt("panel.port", 8787)
            val minutes = config.getInt("panel.session-minutes", 60)
            val root = config.getString("panel.root", "plugins")!!
            val url = config.getString("panel.public-url", "")!!.trim().removeSuffix("/")
            require(port in 1..65535 && minutes in 1..480 && root in setOf("plugins","server")) {
                "Check panel.port, panel.session-minutes (1–480) and panel.root (plugins or server)"
            }
            val origin = if (url.isEmpty()) "http://127.0.0.1:$port" else url.lowercase().removeSuffix(":443")
            val uri = URI(origin)
            require(url.isEmpty() || uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
                uri.rawAuthority != null && (uri.port == -1 || uri.port in 1..65535 && uri.port != 443) && origin == "https://" + uri.rawAuthority) {
                "panel.public-url must be an HTTPS origin without a path"
            }
            return PanelSettings(config.getBoolean("panel.enabled", true), port, origin, root, minutes,
                config.getBoolean("panel.console-commands", true))
        }
    }
}
