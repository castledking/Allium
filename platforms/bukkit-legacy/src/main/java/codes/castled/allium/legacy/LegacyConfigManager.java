package codes.castled.allium.legacy;

import codes.castled.allium.portable.ConfigLayout;
import codes.castled.allium.portable.CustomTextFolder;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Java 8 / 1.12.2-1.19.4 configuration manager reading and syncing Allium's real {@code config.yml}
 * and bundled default data resources ({@code worth.yml}, {@code rtp.yml}) and text pages
 * ({@code customtext/rules.txt} and the rest, {@link CustomTextFolder}).
 */
final class LegacyConfigManager {

    private final JavaPlugin plugin;
    private FileConfiguration config = new YamlConfiguration();

    LegacyConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    void loadAll() {
        File dataFolder = plugin.getDataFolder();
        if (!dataFolder.exists()) {
            dataFolder.mkdirs();
        }
        ensureResource("config.yml");
        for (String name : new String[]{"worth.yml", "rtp.yml"}) {
            if (!ConfigLayout.featureFile(dataFolder.toPath(), name).toFile().isFile()) {
                ensureResource(ConfigLayout.path(name));
            }
        }
        // Chat, moderation and the creative manager live in modules/ since 1.1: move them out of an
        // older config.yml once, then write any module file that is missing.
        Set<String> unmoved = moveModuleSettings(dataFolder);
        for (String module : ConfigLayout.files()) {
            if (!unmoved.contains(module)) ensureResource(ConfigLayout.path(module));
        }
        // Text pages live in customtext/ since 1.1; move the old ones, then write any that are missing.
        java.nio.file.Path data = dataFolder.toPath();
        CustomTextFolder.migrate(data, plugin.getLogger()::info, plugin.getLogger()::warning);
        for (String page : CustomTextFolder.DEFAULTS) {
            if ("custom.txt".equals(page) && CustomTextFolder.file(data, "customtext.txt").toFile().isFile()) continue;
            CustomTextFolder.installDefault(data, page, plugin::getResource);
        }
        File configFile = new File(dataFolder, "config.yml");
        YamlConfiguration loaded = configFile.isFile()
                ? YamlConfiguration.loadConfiguration(configFile)
                : new YamlConfiguration();

        InputStream bundledStream = plugin.getResource("config.yml");
        if (bundledStream != null) {
            try {
                YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                        new InputStreamReader(bundledStream, StandardCharsets.UTF_8));
                loaded.setDefaults(defaults);
                int added = syncMissingKeys(loaded, defaults);
                if (added > 0 && configFile.isFile()) {
                    try {
                        loaded.save(configFile);
                        plugin.getLogger().info("Synced " + added + " missing key(s) into config.yml");
                    } catch (IOException e) {
                        plugin.getLogger().warning("Could not save synced config.yml: " + e.getMessage());
                    }
                }
            } finally {
                try { bundledStream.close(); } catch (IOException ignored) {}
            }
        }
        mergeModules(loaded, dataFolder, unmoved);
        this.config = loaded;
    }

    private Set<String> moveModuleSettings(File dataFolder) {
        try {
            ConfigLayout.Migration migration = ConfigLayout.migrate(dataFolder.toPath(), this::bundledLines, lines -> {
                YamlConfiguration yaml = new YamlConfiguration();
                StringBuilder text = new StringBuilder();
                for (String line : lines) text.append(line).append('\n');
                yaml.loadFromString(text.toString());
                java.util.Map<String, Object> top = new java.util.LinkedHashMap<String, Object>();
                for (String key : yaml.getKeys(false)) top.put(key, plain(yaml.get(key)));
                return top;
            }, plugin.getLogger()::info, plugin.getLogger()::warning);
            return migration.skipped;
        } catch (IOException error) {
            plugin.getLogger().warning("Could not move settings into modules/ (" + error.getMessage() + "); they stay in config.yml.");
            return new LinkedHashSet<String>(ConfigLayout.files());
        }
    }

    private static String firstLine(Exception failure) {
        String message = failure.getMessage();
        if (message == null || message.trim().isEmpty()) return failure.getClass().getSimpleName();
        for (String line : message.split("\n")) {
            if (!line.trim().isEmpty()) return line.trim();
        }
        return message.trim();
    }

    /** Reads modules/*.yml into {@code config}, and the bundled ones into its defaults, adding missing keys to each file. */
    private void mergeModules(YamlConfiguration config, File dataFolder, Set<String> unmoved) {
        for (String module : ConfigLayout.files()) {
            YamlConfiguration bundled = null;
            InputStream in = plugin.getResource(ConfigLayout.path(module));
            if (in != null) {
                try {
                    bundled = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
                } finally {
                    try { in.close(); } catch (IOException ignored) {}
                }
            }
            if (bundled != null && config.getDefaults() != null) {
                for (String key : ConfigLayout.sections(module)) {
                    if (bundled.isSet(key)) copy(bundled.get(key), key, config.getDefaults());
                }
            }
            if (unmoved.contains(module)) continue;
            File file = new File(dataFolder, ConfigLayout.path(module));
            if (!file.isFile()) continue;
            YamlConfiguration installed = new YamlConfiguration();
            try {
                installed.load(file);
            } catch (Exception unreadable) {
                plugin.getLogger().severe("Could not read " + ConfigLayout.path(module) + " (" + firstLine(unreadable)
                        + "); Allium uses the defaults for those settings until it is fixed.");
                continue;
            }
            if (bundled != null) {
                int added = syncMissingKeys(installed, bundled);
                if (added > 0) {
                    try {
                        installed.save(file);
                        plugin.getLogger().info("Synced " + added + " missing key(s) into " + ConfigLayout.path(module));
                    } catch (IOException e) {
                        plugin.getLogger().warning("Could not save synced " + ConfigLayout.path(module) + ": " + e.getMessage());
                    }
                }
            }
            for (String key : ConfigLayout.sections(module)) {
                if (installed.isSet(key)) copy(installed.get(key), key, config);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void copy(Object value, String key, ConfigurationSection to) {
        Object plain = plain(value);
        if (plain instanceof java.util.Map) to.createSection(key, (java.util.Map<String, Object>) plain);
        else to.set(key, plain);
    }

    private static Object plain(Object value) {
        if (!(value instanceof ConfigurationSection)) return value;
        ConfigurationSection section = (ConfigurationSection) value;
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<String, Object>();
        for (String key : section.getKeys(false)) out.put(key, plain(section.get(key)));
        return out;
    }

    private List<String> bundledLines(String name) {
        InputStream in = plugin.getResource(name);
        List<String> lines = new java.util.ArrayList<String>();
        if (in == null) return lines;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) lines.add(line);
        } catch (IOException ignored) {
        }
        return lines;
    }

    void reloadAll() {
        loadAll();
    }

    FileConfiguration raw() {
        return config;
    }

    String locale() {
        String loc = config.getString("settings.locale", LegacyLanguageManager.DEFAULT_LOCALE);
        return loc == null || loc.trim().isEmpty() ? LegacyLanguageManager.DEFAULT_LOCALE : loc.trim();
    }

    /** {@code settings.per-player-locale}: players read the language file for their client's language. */
    boolean perPlayerLocale() {
        return config.getBoolean("settings.per-player-locale", false);
    }

    boolean isModuleEnabled(String moduleKey) {
        if (moduleKey == null || moduleKey.isEmpty()) return true;
        return config.getBoolean("modules." + moduleKey.toLowerCase(Locale.ROOT), true);
    }

    Set<String> disabledCommands() {
        List<String> rawList = config.getStringList("disabled-commands");
        if (rawList == null || rawList.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new LinkedHashSet<String>();
        for (String entry : rawList) {
            if (entry == null) continue;
            String clean = entry.trim().toLowerCase(Locale.ROOT);
            if (clean.startsWith("/")) clean = clean.substring(1);
            if (clean.startsWith("allium:")) clean = clean.substring("allium:".length());
            if (!clean.isEmpty()) out.add(clean);
        }
        return out;
    }

    double soundDefaultVolume() {
        double v = config.getDouble("sounds.defaults.volume", 1.0);
        return Double.isFinite(v) && v >= 0.0 ? v : 1.0;
    }

    double soundDefaultPitch() {
        double p = config.getDouble("sounds.defaults.pitch", 1.0);
        return Double.isFinite(p) ? Math.max(0.5, Math.min(2.0, p)) : 1.0;
    }

    double messageSoundFallbackVolume() {
        double v = config.getDouble("sounds.messages.fallback-volume", 1.0);
        return Double.isFinite(v) ? Math.max(0.0, Math.min(1.0, v)) : 1.0;
    }

    /** {@code verbose-receive-messages}: tell players which staff member acted on them. */
    boolean verboseReceiveMessages() {
        return config.getBoolean(codes.castled.allium.portable.SilentActions.CONFIG_KEY, false);
    }

    boolean scaleSentSound() {
        return config.getBoolean("sounds.messages.scale-sent-sound", true);
    }

    String currencySymbol() {
        String sym = config.getString("economy.currency-symbol", "$");
        return sym == null ? "$" : sym;
    }

    boolean currencySymbolSuffix() {
        return config.getBoolean("economy.currency-symbol-suffix", false);
    }

    BigDecimal startingBalance() {
        String raw = config.getString("economy.starting-balance", "100.00");
        BigDecimal parsed = LegacyCompat.parseMoneyAmount(raw);
        return parsed != null ? parsed : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }

    String formatCurrency(BigDecimal amount) {
        BigDecimal safe = amount == null ? BigDecimal.ZERO : amount.setScale(2, RoundingMode.HALF_UP);
        String digits = String.format(Locale.US, "%,.2f", safe);
        String sym = currencySymbol();
        return currencySymbolSuffix() ? (digits + sym) : (sym + digits);
    }

    private void ensureResource(String resourcePath) {
        File target = new File(plugin.getDataFolder(), resourcePath);
        if (target.exists()) return;
        if (plugin.getResource(resourcePath) != null) {
            try {
                plugin.saveResource(resourcePath, false);
            } catch (Throwable ignored) {
            }
        }
    }

    static int syncMissingKeys(YamlConfiguration target, YamlConfiguration defaults) {
        int added = 0;
        for (String key : defaults.getKeys(true)) {
            if (defaults.isConfigurationSection(key)) continue;
            if (!target.contains(key)) {
                target.set(key, defaults.get(key));
                added++;
            }
        }
        return added;
    }
}
