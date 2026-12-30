package codes.castled.allium.xray;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Validated settings shared by the listeners and commands until the next successful reload. */
public record XraySettings(Map<String, Rule> rules, Map<Material, Rule> byMaterial, Set<String> worlds,
                           boolean ignorePlaced, boolean ignoreSilkTouch, boolean alerts, boolean consoleAlerts,
                           boolean discordDiscoveries, int glowRadius, int glowMaxBlocks) {
    public static final String FILE = "xray.yml";

    public record Rule(String id, String name, Set<Material> materials, boolean enabled, boolean discoveryAlerts,
                       boolean tnt, int threshold, int seconds, Integer maxY, Integer maxLight) {
        boolean allows(int y, int light) {
            return enabled && (maxY == null || y <= maxY) && (maxLight == null || light <= maxLight);
        }
    }

    public boolean tracks(String world) {
        return worlds.isEmpty() || worlds.contains(world.toLowerCase(Locale.ROOT));
    }

    public Rule rule(String input) {
        String key = input.toLowerCase(Locale.ROOT);
        Rule rule = rules.get(key);
        if (rule != null) return rule;
        Material material = Material.matchMaterial(key);
        return material == null ? null : byMaterial.get(material);
    }

    public String display(String ore) {
        Rule rule = rules.get(ore);
        return rule == null ? ore : rule.name();
    }

    public static XraySettings load(Path path) throws IOException, InvalidConfigurationException {
        if (Files.size(path) > 1_048_576L) throw new IOException(FILE + " exceeds 1 MiB");
        YamlConfiguration config = new YamlConfiguration();
        config.load(path.toFile());
        return read(config);
    }

    static XraySettings read(ConfigurationSection config) {
        ConfigurationSection blocks = config.getConfigurationSection("blocks");
        if (blocks == null) throw new IllegalArgumentException("blocks must be a section");
        if (blocks.getKeys(false).size() > 128) throw new IllegalArgumentException("too many ore rules");
        Map<String, Rule> rules = new LinkedHashMap<>();
        Map<Material, Rule> byMaterial = new EnumMap<>(Material.class);
        for (String raw : blocks.getKeys(false)) {
            String id = raw.toLowerCase(Locale.ROOT);
            ConfigurationSection section = blocks.getConfigurationSection(raw);
            if (section == null || !id.matches("[a-z0-9_-]{1,48}") || rules.containsKey(id)) {
                throw new IllegalArgumentException("invalid or duplicate ore rule " + raw);
            }
            String name = section.getString("name", raw);
            if (name.isBlank() || name.length() > 80) throw new IllegalArgumentException("invalid name for " + id);
            List<String> names = strings(section, "materials");
            if (names.isEmpty() || names.size() > 64) throw new IllegalArgumentException(id + " needs 1 to 64 materials");
            Set<Material> materials = new LinkedHashSet<>();
            for (String value : names) {
                Material material = Material.matchMaterial(value);
                if (material == null || material.isLegacy() || !material.isBlock() || material.isAir() || !materials.add(material)) {
                    throw new IllegalArgumentException("invalid or duplicate block " + value + " in " + id);
                }
            }
            Rule rule = new Rule(id, name, Collections.unmodifiableSet(materials), bool(section, "enabled", true),
                    bool(section, "discovery-alerts", true), bool(section, "tnt", false),
                    number(section, "threshold.count", 0, 0, 100_000),
                    number(section, "threshold.seconds", 600, 1, 86_400),
                    section.contains("max-y") ? number(section, "max-y", 0, -2048, 2047) : null,
                    section.contains("max-light") ? number(section, "max-light", 15, 0, 15) : null);
            rules.put(id, rule);
            for (Material material : materials) {
                if (byMaterial.putIfAbsent(material, rule) != null) {
                    throw new IllegalArgumentException(material + " is listed by more than one ore rule");
                }
            }
        }
        Set<String> worlds = strings(config, "worlds").stream().map(name -> name.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        return new XraySettings(Collections.unmodifiableMap(rules), Collections.unmodifiableMap(byMaterial), worlds,
                bool(config, "ignore-player-placed", true), bool(config, "ignore-silk-touch", false),
                bool(config, "alerts.enabled", true), bool(config, "alerts.console", false),
                bool(config, "alerts.discord-discoveries", true),
                number(config, "glow.radius", 32, 8, 64), number(config, "glow.max-blocks", 512, 1, 4096));
    }

    private static List<String> strings(ConfigurationSection section, String path) {
        if (!section.contains(path)) return List.of();
        if (section.get(path) instanceof List<?> list && list.stream().allMatch(value -> value instanceof String text && !text.isBlank())) {
            return list.stream().map(String.class::cast).map(String::trim).toList();
        }
        throw new IllegalArgumentException(path + " must be a list of names");
    }

    private static boolean bool(ConfigurationSection section, String path, boolean fallback) {
        if (section.contains(path) && !section.isBoolean(path)) throw new IllegalArgumentException(path + " must be true or false");
        return section.getBoolean(path, fallback);
    }

    private static int number(ConfigurationSection section, String path, int fallback, int min, int max) {
        int value = section.getInt(path, fallback);
        if (section.contains(path) && !section.isInt(path) || value < min || value > max) {
            throw new IllegalArgumentException(path + " must be an integer from " + min + " to " + max);
        }
        return value;
    }
}
