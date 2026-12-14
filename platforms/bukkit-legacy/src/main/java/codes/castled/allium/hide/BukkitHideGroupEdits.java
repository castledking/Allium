package codes.castled.allium.hide;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Group edits shared by the two Bukkit runtimes. The callers validate and save the resulting file. */
public final class BukkitHideGroupEdits {
    private static final List<String> INHERITANCE_SCOPES = Arrays.asList("commands", "tabcompletes");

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
            for (String scope : INHERITANCE_SCOPES) {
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

    public static void addParent(ConfigurationSection config, String name, String parent) {
        String key = groupName(parent);
        groupPath(config, key);
        String group = groupPath(config, name);
        for (String scope : INHERITANCE_SCOPES) {
            String path = group + ".inherits." + scope;
            List<String> parents = new ArrayList<>(config.getStringList(path));
            if (parents.stream().noneMatch(key::equalsIgnoreCase)) {
                parents.add(key);
                config.set(path, parents);
            }
        }
    }

    public static List<String> inheritanceTargets(Collection<String> groups, String child) {
        List<String> values = new ArrayList<>(INHERITANCE_SCOPES);
        for (String group : groups) {
            if (!group.equalsIgnoreCase(child) && !values.contains(group)) values.add(group);
        }
        return values;
    }

    /** Edits the selected lists and reports when an unscoped add follows the caret. */
    public static boolean changeRules(ConfigurationSection config, String name, List<String> scopes,
                                      List<String> rules, boolean add, boolean defaultScope) {
        String group = groupPath(config, name);
        boolean follows = add && defaultScope
                && HidePolicyEngine.tabFollowsCommands(config.getStringList(group + ".tabcompletes"));
        List<String> written = new ArrayList<>(rules.size());
        for (String rule : rules) written.add(rule.startsWith("/") ? "/" + rule : rule);
        for (String scope : follows ? Collections.singletonList("commands") : scopes) {
            String path = group + "." + scope;
            LinkedHashSet<String> values = new LinkedHashSet<>(config.getStringList(path));
            if (add) {
                values.addAll(written);
            } else {
                values.removeAll(written);
                values.removeAll(rules);
            }
            config.set(path, new ArrayList<>(values));
        }
        return follows;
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
