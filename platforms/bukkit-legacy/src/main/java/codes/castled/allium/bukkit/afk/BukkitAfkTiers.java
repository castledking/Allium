package codes.castled.allium.bukkit.afk;

import codes.castled.allium.afk.AfkTiers;
import org.bukkit.configuration.ConfigurationSection;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

public final class BukkitAfkTiers {
    private BukkitAfkTiers() {}

    public static AfkTiers read(ConfigurationSection afk, Consumer<String> warn) {
        ConfigurationSection configured = afk == null ? null : afk.getConfigurationSection("tiers");
        Map<String, Object> tiers = new LinkedHashMap<>();
        if (configured != null) {
            configured.getValues(false).forEach((id, value) -> tiers.put(id,
                    value instanceof ConfigurationSection ? ((ConfigurationSection) value).getValues(false) : value));
        }
        long auto = Math.max(0, afk == null ? 300 : afk.getLong("auto-afk-seconds", 300));
        long kick = afk == null ? 600 : afk.getLong("kick-after-seconds", 600);
        return AfkTiers.read(auto, kick == -1 ? -1 : Math.max(1, kick), tiers, warn);
    }
}
