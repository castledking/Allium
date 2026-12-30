package codes.castled.ServerManager

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import net.kyori.adventure.text.serializer.json.JSONOptions
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import net.md_5.bungee.chat.ComponentSerializer
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

// Spigot 1.20's Bungee parser silently discards snake_case click and hover events.
internal val chatSerializer = GsonComponentSerializer.builder().options(JSONOptions.compatibility()).build()

/** Avoid linking Paper-only Audience methods on Spigot. */
fun CommandSender.sendMessage(component: Component) {
    if (this is Player) {
        spigot().sendMessage(*ComponentSerializer.parse(chatSerializer.serialize(component)))
    } else sendMessage(LegacyComponentSerializer.legacySection().serialize(component))
}
