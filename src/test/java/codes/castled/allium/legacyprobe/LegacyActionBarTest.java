package codes.castled.allium.legacyprobe;

import codes.castled.allium.legacy.LegacyCompat;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** In its own package, so the anonymous Spigot class is as inaccessible to LegacyCompat as CraftPlayer's. */
class LegacyActionBarTest {

    @Test
    void actionBarsReachTheActionBarThroughAPrivateSpigotClass() {
        List<String> actionBars = new ArrayList<>();
        List<String> chat = new ArrayList<>();
        // Like CraftPlayer, spigot() returns an instance of a non-public anonymous class.
        Player.Spigot spigot = new Player.Spigot() {
            @Override
            public void sendMessage(ChatMessageType position, BaseComponent... components) {
                if (position == ChatMessageType.ACTION_BAR) actionBars.add(TextComponent.toPlainText(components));
            }
        };
        Player player = (Player) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Player.class}, (proxy, method, args) -> {
            if (method.getName().equals("spigot")) return spigot;
            if (method.getName().equals("sendMessage") && args != null && args[0] instanceof String text) chat.add(text);
            return null;
        });
        LegacyCompat.sendActionBar(player, "Downloading Allium 1.1.0: 40%");
        assertEquals(List.of("Downloading Allium 1.1.0: 40%"), actionBars);
        assertTrue(chat.isEmpty(), "nothing falls back to chat: " + chat);
    }
}
