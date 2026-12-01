package codes.castled.allium.command;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code force-register-commands}: the command labels Allium takes back from other plugins once every
 * plugin is enabled (Bukkit gives a contested label to whichever plugin registered it first). Shared by
 * the Paper and Legacy runtimes; Java 8.
 */
public final class ForcedLabels {
    public static final String OPTION = "force-register-commands";
    /** /core (CoreProtect), /god and /heal (WorldGuard), /pt (GriefPrevention's /permissiontrust), /restore (FastAsyncWorldEdit). */
    public static final List<String> DEFAULTS = Collections.unmodifiableList(Arrays.asList("core", "god", "heal", "pt", "restore"));
    /** The one-label switches the list replaced, and the label each turned on or off. */
    public static final Map<String, String> OLD_SWITCHES;

    static {
        Map<String, String> switches = new LinkedHashMap<String, String>();
        switches.put("force-register-core-command", "core");
        switches.put("force-register-god-command", "god");
        switches.put("force-register-heal-command", "heal");
        OLD_SWITCHES = Collections.unmodifiableMap(switches);
    }

    private ForcedLabels() {}

    /**
     * The labels to claim, lower case and without a leading slash: the configured list ({@link #DEFAULTS}
     * when the config has none), less any label an old switch still in the config turned off.
     */
    public static List<String> labels(List<String> configured, Map<String, Boolean> oldSwitches) {
        List<String> labels = new ArrayList<String>();
        for (String raw : configured == null ? DEFAULTS : configured) {
            if (raw == null) continue;
            String label = raw.trim().toLowerCase(Locale.ROOT);
            while (label.startsWith("/")) label = label.substring(1);
            if (!label.isEmpty() && !labels.contains(label)) labels.add(label);
        }
        if (oldSwitches != null) {
            for (Map.Entry<String, Boolean> entry : oldSwitches.entrySet()) {
                String label = OLD_SWITCHES.get(entry.getKey());
                if (label != null && Boolean.FALSE.equals(entry.getValue())) labels.remove(label);
            }
        }
        return labels;
    }

    /**
     * The plugin.yml command that answers to {@code label}, by its name or one of its aliases; null when
     * none does.
     */
    public static String owner(Map<String, Map<String, Object>> commands, String label) {
        if (commands == null) return null;
        for (Map.Entry<String, Map<String, Object>> entry : commands.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(label)) return entry.getKey();
        }
        for (Map.Entry<String, Map<String, Object>> entry : commands.entrySet()) {
            Object aliases = entry.getValue() == null ? null : entry.getValue().get("aliases");
            if (aliases instanceof Iterable) {
                for (Object alias : (Iterable<?>) aliases) {
                    if (alias != null && label.equalsIgnoreCase(alias.toString())) return entry.getKey();
                }
            } else if (aliases != null && label.equalsIgnoreCase(aliases.toString())) {
                return entry.getKey();
            }
        }
        return null;
    }
}
