package codes.castled.allium.hide;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Group edits shared by the two Bukkit runtimes. The callers validate and save the resulting file. */
public final class BukkitHideGroupEdits {
    private BukkitHideGroupEdits() {}

    public static void createGroup(ConfigurationSection config, String name, boolean whitelist) {
        String key = groupName(name);
        ConfigurationSection groups = config.getConfigurationSection("groups");
        if (groups != null && groups.getKeys(false).stream().anyMatch(key::equalsIgnoreCase)) {
            throw new IllegalArgumentException("group exists");
        }
        String path = "groups." + key;
        config.set(path + ".whitelist", whitelist);
        config.set(path + ".commands", Collections.emptyList());
        config.set(path + ".tabcompletes", Collections.singletonList("^"));
    }

    public static void removeGroup(ConfigurationSection config, String name) {
        String key = groupName(name);
        config.set(groupPath(config, key), null);
        ConfigurationSection groups = config.getConfigurationSection("groups");
        for (String group : groups.getKeys(false)) {
            for (String scope : Arrays.asList("commands", "tabcompletes")) {
                String path = group + ".inherits." + scope;
                List<?> parents = groups.getList(path);
                if (parents == null) continue;
                List<?> remaining = new ArrayList<>(parents);
                if (remaining.removeIf(parent -> parent instanceof String && key.equalsIgnoreCase((String) parent))) {
                    groups.set(path, remaining);
                }
            }
        }
    }

    public static String groupPath(ConfigurationSection config, String name) {
        ConfigurationSection groups = config.getConfigurationSection("groups");
        if (groups == null) throw new IllegalArgumentException("missing groups");
        return "groups." + groups.getKeys(false).stream().filter(name::equalsIgnoreCase).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("missing group"));
    }

    private static String groupName(String name) {
        if (!name.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("group name");
        return name.toLowerCase(Locale.ROOT);
    }
}
