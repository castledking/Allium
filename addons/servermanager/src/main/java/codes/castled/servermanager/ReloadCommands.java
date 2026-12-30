package codes.castled.servermanager;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The administrator supplies the entire command. No argument from /sm is interpolated into it. */
record ReloadCommands(Map<String, Invocation> entries) {
    private static final Set<String> VERBS = Set.of("reload", "reloadconfig", "reload-config", "configreload");
    static final ReloadCommands EMPTY = new ReloadCommands(Map.of());

    record Invocation(String label, List<String> arguments) {
        String display() {
            return "/" + label + " " + String.join(" ", arguments);
        }
    }

    static ReloadCommands read(Path path) {
        var yaml = new YamlConfiguration();
        yaml.options().pathSeparator('/');
        try {
            yaml.load(path.toFile());
        } catch (IOException | InvalidConfigurationException e) {
            throw new IllegalArgumentException("Cannot read reloads.yml", e);
        }
        var section = yaml.getConfigurationSection("reload-commands");
        if (section == null) throw new IllegalArgumentException("Missing reload-commands section in reloads.yml");
        Map<String, Invocation> entries = new HashMap<>();
        for (String key : section.getKeys(false)) {
            String name = key.toLowerCase(Locale.ROOT);
            if (!name.matches("[a-z0-9_.-]{1,100}") || entries.containsKey(name)) {
                throw new IllegalArgumentException("Invalid or duplicate plugin name in reloads.yml");
            }
            Object raw = section.get(key);
            if (!(raw instanceof String line) || line.length() > 160
                    || !line.matches("/?(?:[a-zA-Z0-9_.-]+:)?[a-zA-Z0-9_.-]+(?: +[a-zA-Z0-9_.-]+){1,6}")) {
                throw new IllegalArgumentException("Invalid reload command for " + key);
            }
            String[] words = line.replaceFirst("^/", "").split(" +");
            String label = words[0].toLowerCase(Locale.ROOT);
            if (label.contains(":")) {
                if (!label.startsWith(name + ":")) throw new IllegalArgumentException("Wrong command namespace for " + key);
                label = label.substring(name.length() + 1);
            }
            List<String> args = List.copyOf(Arrays.asList(words).subList(1, words.length));
            if (args.stream().map(s -> s.toLowerCase(Locale.ROOT)).noneMatch(VERBS::contains)) {
                throw new IllegalArgumentException("Missing reload verb for " + key);
            }
            entries.put(name, new Invocation(label, args));
        }
        return new ReloadCommands(Map.copyOf(entries));
    }

    Invocation get(String name) {
        return entries.get(name.toLowerCase(Locale.ROOT));
    }
}
