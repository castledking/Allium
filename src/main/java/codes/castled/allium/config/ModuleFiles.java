package codes.castled.allium.config;

import codes.castled.allium.portable.ConfigLayout;
import org.bukkit.configuration.Configuration;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The settings Allium keeps in {@code modules/<file>} ({@link ConfigLayout}) on Paper, Spigot and Folia:
 * moving them out of an older {@code config.yml} once, and merging them back into the configuration
 * the rest of Allium reads, so {@code getConfig().getString("chat.…")} works as before.
 */
public final class ModuleFiles {

    /** A copy of config.yml from before the move, kept once. */
    public static final String BACKUP = ConfigLayout.BACKUP;

    private ModuleFiles() {
    }

    /** What {@link #migrate} did: the keys moved per file, and files whose settings stay in config.yml. */
    public record Moved(Map<String, List<String>> keys, Set<String> skipped) {
    }

    /**
     * Moves the module files' sections out of {@code folder/config.yml} into {@code modules/<file>}
     * ({@link ConfigLayout#migrate}), checking the result with Bukkit's YAML reader.
     */
    public static Moved migrate(Path folder, Function<String, InputStream> resources,
                                Consumer<String> info, Consumer<String> warn) throws IOException {
        var migration = ConfigLayout.migrate(folder, name -> {
            try {
                return bundledLines(resources, name);
            } catch (IOException unreadable) {
                return List.of();
            }
        }, lines -> {
            YamlConfiguration yaml = parse(lines);
            Map<String, Object> top = new LinkedHashMap<>();
            for (String key : yaml.getKeys(false)) top.put(key, plain(yaml, key));
            return top;
        }, info, warn);
        return new Moved(migration.moved, migration.skipped);
    }

    /**
     * Copies each module file's sections into {@code root}, and the bundled module files' sections into
     * its defaults, so Allium reads them as part of the configuration. Files in {@code skipped} are not
     * read (their sections are still in config.yml). Returns the keys copied from module files.
     *
     * @throws InvalidConfigurationException naming the module file that could not be read
     */
    public static List<String> merge(Configuration root, Path folder, Function<String, InputStream> resources,
                                     Set<String> skipped) throws IOException, InvalidConfigurationException {
        List<String> merged = new ArrayList<>();
        for (String file : ConfigLayout.files()) {
            YamlConfiguration bundled = bundled(resources, ConfigLayout.path(file));
            Configuration defaults = root.getDefaults();
            if (bundled != null && defaults != null) {
                for (String key : ConfigLayout.sections(file)) {
                    if (bundled.isSet(key)) copy(bundled, key, defaults);
                }
            }
            if (skipped.contains(file)) continue;
            Path path = folder.resolve(ConfigLayout.FOLDER).resolve(file);
            if (!Files.isRegularFile(path)) continue;
            YamlConfiguration module = new YamlConfiguration();
            try {
                module.load(path.toFile());
            } catch (InvalidConfigurationException unreadable) {
                throw new InvalidConfigurationException(ConfigLayout.path(file) + ": " + firstLine(unreadable), unreadable);
            }
            for (String key : ConfigLayout.sections(file)) {
                if (!module.isSet(key)) continue;
                copy(module, key, root);
                merged.add(key);
            }
        }
        return merged;
    }

    /** The bundled config.yml with the bundled module files' sections in it: every default Allium has. */
    public static YamlConfiguration bundledAll(Function<String, InputStream> resources) throws IOException, InvalidConfigurationException {
        YamlConfiguration all = bundled(resources, "config.yml");
        if (all == null) all = new YamlConfiguration();
        for (String file : ConfigLayout.files()) {
            YamlConfiguration module = bundled(resources, ConfigLayout.path(file));
            if (module == null) continue;
            for (String key : ConfigLayout.sections(file)) {
                if (module.isSet(key)) copy(module, key, all);
            }
        }
        return all;
    }

    /**
     * Moves module sections that a legacy import wrote into {@code target} (a config.yml about to be
     * saved) into their module files, setting each value there and removing the section from
     * {@code target}. Returns the keys moved.
     */
    public static List<String> route(YamlConfiguration target, Path folder, Function<String, InputStream> resources)
            throws IOException, InvalidConfigurationException {
        List<String> routed = new ArrayList<>();
        for (String file : ConfigLayout.files()) {
            List<String> present = ConfigLayout.sections(file).stream().filter(target::isSet).toList();
            if (present.isEmpty()) continue;
            Path path = folder.resolve(ConfigLayout.FOLDER).resolve(file);
            YamlConfiguration module = new YamlConfiguration();
            if (Files.isRegularFile(path)) {
                module.load(path.toFile());
            } else {
                List<String> lines = bundledLines(resources, ConfigLayout.path(file));
                if (!lines.isEmpty()) module.loadFromString(String.join("\n", lines));
            }
            for (String key : present) {
                Object value = target.get(key);
                if (value instanceof ConfigurationSection section) {
                    for (String sub : section.getKeys(true)) {
                        Object leaf = section.get(sub);
                        if (leaf instanceof ConfigurationSection inner && !inner.getKeys(false).isEmpty()) continue;
                        if (leaf instanceof ConfigurationSection) module.createSection(key + "." + sub);
                        else module.set(key + "." + sub, leaf);
                    }
                } else {
                    module.set(key, value);
                }
                target.set(key, null);
                routed.add(key);
            }
            Files.createDirectories(path.getParent());
            YamlFiles.replace(path, module);
        }
        return routed;
    }

    /**
     * Takes the module sections out of {@code config} before it is saved to config.yml (they were
     * merged in from their files); {@link #restore} puts them back. Only sections whose module file
     * exists are taken, so settings still kept in config.yml are saved there.
     */
    public static Map<String, Object> lift(ConfigurationSection config, Path folder) {
        Map<String, Object> lifted = new LinkedHashMap<>();
        for (String file : ConfigLayout.files()) {
            if (!Files.isRegularFile(folder.resolve(ConfigLayout.FOLDER).resolve(file))) continue;
            for (String key : ConfigLayout.sections(file)) {
                if (!config.isSet(key)) continue;
                lifted.put(key, plain(config, key));
                config.set(key, null);
            }
        }
        return lifted;
    }

    /**
     * {@code config} as it belongs in config.yml: a copy without the sections {@link #lift} would
     * take out, for code that rebuilds a missing config.yml from the loaded configuration.
     */
    public static YamlConfiguration configYml(org.bukkit.configuration.file.FileConfiguration config, Path folder)
            throws InvalidConfigurationException {
        YamlConfiguration copy = new YamlConfiguration();
        copy.loadFromString(config.saveToString());
        lift(copy, folder);
        return copy;
    }

    @SuppressWarnings("unchecked")
    public static void restore(ConfigurationSection config, Map<String, Object> lifted) {
        lifted.forEach((key, value) -> {
            if (value instanceof Map<?, ?> map) config.createSection(key, (Map<String, Object>) map);
            else config.set(key, value);
        });
    }

    private static void copy(ConfigurationSection from, String key, ConfigurationSection to) {
        Object value = plain(from, key);
        restore(to, Map.of(key, value));
    }

    /** {@code key}'s value with sections as nested maps, for comparing and copying. */
    static Object plain(ConfigurationSection config, String key) {
        Object value = config.get(key, null);
        return value instanceof ConfigurationSection section ? map(section) : value;
    }

    private static Map<String, Object> map(ConfigurationSection section) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            Object value = section.get(key, null);
            out.put(key, value instanceof ConfigurationSection inner ? map(inner) : value);
        }
        return out;
    }

    private static YamlConfiguration parse(List<String> lines) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(String.join("\n", lines));
        return yaml;
    }

    private static YamlConfiguration bundled(Function<String, InputStream> resources, String name)
            throws IOException, InvalidConfigurationException {
        List<String> lines = bundledLines(resources, name);
        return lines.isEmpty() ? null : parse(lines);
    }

    private static List<String> bundledLines(Function<String, InputStream> resources, String name) throws IOException {
        InputStream in = resources.apply(name);
        if (in == null) return List.of();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return reader.lines().toList();
        }
    }

    private static String firstLine(Exception failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return failure.getClass().getSimpleName();
        return message.lines().map(String::trim).filter(s -> !s.isEmpty()).findFirst().orElse(message);
    }
}
