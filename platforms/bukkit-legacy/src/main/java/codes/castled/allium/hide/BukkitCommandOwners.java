package codes.castled.allium.hide;

import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Resolves the owner of map-registered commands that omit PluginIdentifiableCommand. */
public final class BukkitCommandOwners {
    private static final ClassValue<Optional<String>> PROVIDERS = new ClassValue<Optional<String>>() {
        @Override
        protected Optional<String> computeValue(Class<?> type) {
            try {
                return Optional.of(JavaPlugin.getProvidingPlugin(type).getName().toLowerCase(Locale.ROOT));
            } catch (IllegalArgumentException | IllegalStateException | LinkageError unavailable) {
                return Optional.empty();
            }
        }
    };

    private BukkitCommandOwners() {}

    public static String ownerOf(Command command, String label, Map<String, Command> registered) {
        if (command instanceof PluginIdentifiableCommand) {
            Plugin plugin = ((PluginIdentifiableCommand) command).getPlugin();
            if (plugin != null) return plugin.getName().toLowerCase(Locale.ROOT);
        }
        String provider = PROVIDERS.get(command.getClass()).orElse(null);
        if (provider != null) return provider;

        int colon = label.indexOf(':');
        if (colon > 0 && registered.get(label) == command) return label.substring(0, colon);

        // The fallback registration shares the Command instance with its unqualified aliases.
        String canonical = command.getName();
        String owner = null;
        for (Map.Entry<String, Command> entry : registered.entrySet()) {
            if (entry.getValue() != command) continue;
            String key = entry.getKey();
            colon = key.indexOf(':');
            if (colon <= 0) continue;
            String namespace = key.substring(0, colon).toLowerCase(Locale.ROOT);
            if (key.substring(colon + 1).equalsIgnoreCase(canonical)) return namespace;
            if (owner == null || namespace.compareTo(owner) < 0) owner = namespace;
        }
        return owner;
    }
}
