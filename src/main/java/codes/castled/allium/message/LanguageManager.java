package codes.castled.allium.message;

import codes.castled.allium.PluginStart;
import codes.castled.allium.config.ResourceSyncManager;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

public final class LanguageManager {

    public static final String DEFAULT_LOCALE = "en_US";
    private static final String LANG_DIR = "lang";

    private final PluginStart plugin;
    private final ResourceSyncManager syncManager;
    private volatile LocaleSnapshot locales = new LocaleSnapshot(DEFAULT_LOCALE, Map.of(), Map.of(), LanguagePalette.DEFAULT);

    /** Each configuration is prepared before publication and read only afterward. */
    private record LocaleSnapshot(String active, Map<String, FileConfiguration> loaded,
                                  Map<String, FileConfiguration> bundled, LanguagePalette palette) {
        LanguageEntry activeEntry(String key) { return readEntry(loaded.get(active), key); }
        LanguageEntry defaultEntry(String key) { return readEntry(loaded.get(DEFAULT_LOCALE), key); }

        String resolve(String key, String fallback, Function<LanguageEntry, String> surface) {
            LanguageEntry entry = activeEntry(key);
            String source = entry != null ? active : DEFAULT_LOCALE;
            if (entry == null) entry = defaultEntry(key);
            if (entry == null && fallback != null) entry = LanguageEntry.read(fallback);
            String text = entry == null ? null : surface.apply(entry);
            LanguageEntry stock = text != null && text.indexOf('&') >= 0 ? readEntry(bundled.get(source), key) : null;
            return palette.apply(key, text, stock == null ? null : surface.apply(stock));
        }
    }

    public LanguageManager(PluginStart plugin, ResourceSyncManager syncManager) {
        this.plugin = plugin;
        this.syncManager = syncManager;
    }

    public synchronized void load() {
        String active = plugin.getConfig().getString("settings.locale", DEFAULT_LOCALE);
        Map<String, FileConfiguration> loaded = new HashMap<>();
        loaded.put(DEFAULT_LOCALE, loadLocale(DEFAULT_LOCALE));
        if (!DEFAULT_LOCALE.equals(active)) {
            loaded.put(active, loadLocale(active));
        }
        syncAllMissingKeys(loaded);
        locales = snapshot(active, Map.copyOf(loaded));
    }

    private LocaleSnapshot snapshot(String active, Map<String, FileConfiguration> loaded) {
        LanguagePalette palette = palette(LanguagePalette.DEFAULT, loaded.get(DEFAULT_LOCALE));
        if (!DEFAULT_LOCALE.equals(active)) palette = palette(palette, loaded.get(active));
        Map<String, FileConfiguration> bundled = new HashMap<>();
        if (palette != LanguagePalette.DEFAULT) {
            bundled.put(DEFAULT_LOCALE, loadBundled(DEFAULT_LOCALE));
            if (!DEFAULT_LOCALE.equals(active)) bundled.put(active, loadBundled(active));
        }
        return new LocaleSnapshot(active, loaded, bundled, palette);
    }

    private static LanguagePalette palette(LanguagePalette base, FileConfiguration config) {
        return config == null ? base : base.withOverrides(name -> config.getString("colors." + name));
    }

    private FileConfiguration loadBundled(String locale) {
        try (var input = plugin.getResource(LANG_DIR + "/" + locale + ".yml")) {
            return input == null ? null : YamlConfiguration.loadConfiguration(new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (IOException unavailable) {
            return null;
        }
    }

    private FileConfiguration loadLocale(String locale) {
        String resourcePath = LANG_DIR + "/" + locale + ".yml";
        File file = new File(plugin.getDataFolder(), resourcePath);

        if (!file.exists()) {
            if (plugin.getResource(resourcePath) != null) {
                plugin.saveResource(resourcePath, false);
            } else {
                plugin.logger().warning("Locale file not bundled: " + resourcePath + ". Generating from defaults.");
                generateLocaleFile(file);
            }
        }

        syncManager.syncResource(resourcePath);

        FileConfiguration config = YamlConfiguration.loadConfiguration(file);
        plugin.logger().info("Loaded locale: " + locale);
        return config;
    }

    /** A locale Allium does not ship starts as a copy of the bundled default locale, sounds included. */
    private void generateLocaleFile(File file) {
        file.getParentFile().mkdirs();
        try (java.io.InputStream bundled = plugin.getResource(LANG_DIR + "/" + DEFAULT_LOCALE + ".yml")) {
            if (bundled != null) {
                java.nio.file.Files.copy(bundled, file.toPath());
                return;
            }
        } catch (IOException e) {
            plugin.logger().warning("Could not copy the default locale for " + file.getName() + "; generating it from defaults.");
        }
        YamlConfiguration config = new YamlConfiguration();
        for (Messages msg : Messages.values()) {
            config.set(msg.getKey(), msg==Messages.PREFIX?msg.getDefault():java.util.List.of(msg.getDefault()));
        }
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.logger().severe("Failed to generate locale file: " + file.getName());
        }
    }

    private void syncAllMissingKeys(Map<String, FileConfiguration> loaded) {
        for (Map.Entry<String, FileConfiguration> entry : loaded.entrySet()) {
            String locale = entry.getKey();
            FileConfiguration config = entry.getValue();
            File file = new File(plugin.getDataFolder(), LANG_DIR + "/" + locale + ".yml");
            boolean dirty = false;

            for (Messages msg : Messages.values()) {
                if (!config.contains(msg.getKey())) {
                    config.set(msg.getKey(), msg==Messages.PREFIX?msg.getDefault():java.util.List.of(msg.getDefault()));
                    dirty = true;
                    plugin.logger().debug("Inserted missing key '" + msg.getKey() + "' into " + locale);
                }
            }

            if (dirty) {
                try {
                    config.save(file);
                } catch (IOException e) {
                    plugin.logger().severe("Failed to save synced locale: " + locale);
                }
            }
        }
    }

    public String get(Messages message) {
        return get(message.getKey(), message.getDefault());
    }

    /** The text at {@code key} in the active locale, then the default locale, else {@code defaultText}. */
    public String get(String key, String defaultText) {
        return locales.resolve(key, defaultText, LanguageEntry::text);
    }

    @Nullable
    public String getActionBar(Messages message) {
        return getActionBar(message.getKey(), message.getDefault());
    }

    @Nullable
    public String getActionBar(String key) {
        return getActionBar(key, null);
    }

    @Nullable
    public String getActionBar(String key, @Nullable String defaultText) {
        return locales.resolve(key, defaultText, LanguageEntry::actionBar);
    }

    @Nullable
    public MessageSoundSpec getSound(Messages message) {
        return getSound(message.getKey());
    }

    @Nullable
    public MessageSoundSpec getSound(String key) {
        LocaleSnapshot current = locales;
        LanguageEntry active = current.activeEntry(key);
        // A translation without a sound line keeps the default locale's sound; [sound] none silences it.
        if (active != null && (active.soundDeclared() || DEFAULT_LOCALE.equals(current.active()))) return active.sound();

        LanguageEntry fallback = current.defaultEntry(key);
        return fallback != null ? fallback.sound() : active == null ? null : active.sound();
    }

    /** Whether the active or default locale has a message (text, actionbar, or sound) at {@code key}. */
    public boolean hasKey(String key) {
        LocaleSnapshot current = locales;
        return current.activeEntry(key) != null || current.defaultEntry(key) != null;
    }

    @Nullable
    private static LanguageEntry readEntry(@Nullable FileConfiguration config, String key) {
        return config == null ? null : LanguageEntry.read(config.get(key));
    }

    public String getRaw(Messages message) {
        return get(message);
    }

    public String getActiveLocale() {
        return locales.active();
    }

    public synchronized void setActiveLocale(String locale) {
        Map<String, FileConfiguration> loaded = locales.loaded();
        if (!loaded.containsKey(locale)) {
            var updated = new HashMap<>(loaded);
            updated.put(locale, loadLocale(locale));
            loaded = Map.copyOf(updated);
        }
        locales = snapshot(locale, loaded);
    }

    public void validateLocaleFiles(FileConfiguration candidateConfig) throws IOException, org.bukkit.configuration.InvalidConfigurationException {
        String active = candidateConfig != null ? candidateConfig.getString("settings.locale", DEFAULT_LOCALE) : DEFAULT_LOCALE;
        validateLocaleFile(DEFAULT_LOCALE);
        if (active != null && !active.isBlank() && !DEFAULT_LOCALE.equals(active)) {
            validateLocaleFile(active);
        }
    }

    private void validateLocaleFile(String locale) throws IOException, org.bukkit.configuration.InvalidConfigurationException {
        File file = new File(plugin.getDataFolder(), LANG_DIR + "/" + locale + ".yml");
        if (!file.isFile()) return;
        YamlConfiguration check = new YamlConfiguration();
        check.load(file);
    }

    public void reload() {
        load();
    }

    public boolean isLocaleLoaded(String locale) {
        return locales.loaded().containsKey(locale);
    }
}
