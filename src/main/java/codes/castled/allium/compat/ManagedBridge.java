package codes.castled.allium.compat;

import java.util.Locale;
import org.bukkit.plugin.Plugin;

/**
 * Detects the permanent SugarcaneServices bridge through Bukkit's public API
 * only. Allium deliberately does not link against bridge classes: the bridge is
 * reusable infrastructure, and Allium remains usable when it is absent.
 */
public final class ManagedBridge {
    public static final String PLUGIN_NAME = "SugarcaneServices";

    private ManagedBridge() { }

    public static boolean managesVault(Plugin self) {
        return manages(self, "vault.managed-owners");
    }

    public static boolean managesPlaceholders(Plugin self) {
        return manages(self, "placeholders.managed-owners");
    }

    private static boolean manages(Plugin self, String path) {
        if (self == null || self.getServer() == null) return false;
        Plugin bridge = self.getServer().getPluginManager().getPlugin(PLUGIN_NAME);
        if (bridge == null || !bridge.isEnabled() || bridge.getConfig() == null) return false;
        String ownName = self.getName().toLowerCase(Locale.ROOT);
        return bridge.getConfig().getStringList(path).stream()
                .anyMatch(owner -> owner != null && owner.toLowerCase(Locale.ROOT).equals(ownName));
    }
}
