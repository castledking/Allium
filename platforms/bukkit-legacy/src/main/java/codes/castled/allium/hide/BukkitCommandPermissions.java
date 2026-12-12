package codes.castled.allium.hide;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Some registered commands supply a native permission predicate without a permission string. */
public final class BukkitCommandPermissions {
    private static final ClassValue<Boolean> CUSTOM_TEST = new ClassValue<Boolean>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("testPermissionSilent", CommandSender.class).getDeclaringClass() != Command.class;
            } catch (NoSuchMethodException | SecurityException unavailable) {
                return false;
            }
        }
    };

    private BukkitCommandPermissions() {}

    public static boolean nativeTestDenies(Command command, CommandSender sender) {
        return CUSTOM_TEST.get(command.getClass()) && !command.testPermissionSilent(sender);
    }

    public static String mappedPermission(Command command, String label, Map<String, String> overrides) {
        String direct = overrides.get(label);
        if (direct != null || overrides.isEmpty() || command == null || command.getName() == null) return direct;
        return overrides.get(command.getName().toLowerCase(Locale.ROOT));
    }

    public static void setMapping(ConfigurationSection config, String label, String permission) {
        List<Map<?, ?>> rows = new ArrayList<>(config.getMapList("permission-overrides"));
        rows.removeIf(row -> row.get("command") instanceof String && label.equalsIgnoreCase((String) row.get("command")));
        if (permission != null) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put("command", label);
            row.put("permission", permission);
            rows.add(row);
        }
        config.set("permission-overrides", rows);
    }
}
