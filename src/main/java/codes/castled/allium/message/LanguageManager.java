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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public final class LanguageManager {

    public static final String DEFAULT_LOCALE = "en_US";
    private static final String LANG_DIR = "lang";
    /** The language files in the JAR, loaded for {@code settings.per-player-locale} with the operator's own. */
    static final List<String> BUNDLED_LOCALES = List.of("en_US", "es_ES", "zh_CN");

    private final PluginStart plugin;
    private final ResourceSyncManager syncManager;
    private volatile LocaleSnapshot locales = new LocaleSnapshot(DEFAULT_LOCALE, Map.of(), Map.of(), Map.of(), false,
            new ConcurrentHashMap<>());

    /** Each configuration is prepared before publication and read only afterward. */
    private record LocaleSnapshot(String active, Map<String, FileConfiguration> loaded,
                                  Map<String, FileConfiguration> bundled, Map<String, LanguagePalette> palettes,
                                  boolean perPlayer, Map<String, String> clientMatches) {
        String known(String locale) { return locale != null && loaded.containsKey(locale) ? locale : active; }
        LanguageEntry entry(String locale, String key) { return readEntry(loaded.get(known(locale)), key); }
        LanguageEntry activeEntry(String key) { return entry(active, key); }
        LanguageEntry defaultEntry(String key) { return readEntry(loaded.get(DEFAULT_LOCALE), key); }

        String resolve(String locale, String key, String fallback, Function<LanguageEntry, String> surface) {
            locale = known(locale);
            LanguageEntry entry = entry(locale, key);
            String source = entry != null ? locale : DEFAULT_LOCALE;
            if (entry == null) entry = defaultEntry(key);
            if (entry == null && fallback != null) entry = LanguageEntry.read(fallback);
            String text = entry == null ? null : surface.apply(entry);
            LanguageEntry stock = text != null && text.indexOf('&') >= 0 ? readEntry(bundled.get(source), key) : null;
            return palettes.getOrDefault(locale, LanguagePalette.DEFAULT).apply(key, text, stock == null ? null : surface.apply(stock));
        }
    }

    public LanguageManager(PluginStart plugin, ResourceSyncManager syncManager) {
        this.plugin = plugin;
        this.syncManager = syncManager;
    }

    public synchronized void load() {
        String active = plugin.getConfig().getString("settings.locale", DEFAULT_LOCALE);
        boolean perPlayer = plugin.getConfig().getBoolean("settings.per-player-locale", false);
        Map<String, FileConfiguration> loaded = new HashMap<>();
        loaded.put(DEFAULT_LOCALE, loadLocale(DEFAULT_LOCALE));
        if (!DEFAULT_LOCALE.equals(active)) {
            loaded.put(active, loadLocale(active));
        }
        if (perPlayer) {
            for (String locale : availableLocales()) {
                if (!loaded.containsKey(locale)) loaded.put(locale, loadLocale(locale));
            }
        }
        syncAllMissingKeys(loaded);
        locales = snapshot(active, Map.copyOf(loaded), perPlayer);
    }

    /** The bundled locales and every {@code lang/<locale>.yml} the operator added. */
    private Set<String> availableLocales() {
        Set<String> names = new TreeSet<>(BUNDLED_LOCALES);
        File[] files = new File(plugin.getDataFolder(), LANG_DIR).listFiles();
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                if (!file.isFile() || !name.endsWith(".yml")) continue;
                name = name.substring(0, name.length() - ".yml".length());
                if (name.matches("[A-Za-z0-9_-]{2,16}")) names.add(name);
            }
        }
        return names;
    }

    private LocaleSnapshot snapshot(String active, Map<String, FileConfiguration> loaded, boolean perPlayer) {
        LanguagePalette base = palette(LanguagePalette.DEFAULT, loaded.get(DEFAULT_LOCALE));
        Map<String, LanguagePalette> palettes = new HashMap<>();
        Map<String, FileConfiguration> bundled = new HashMap<>();
        for (String locale : loaded.keySet()) {
            LanguagePalette palette = DEFAULT_LOCALE.equals(locale) ? base : palette(base, loaded.get(locale));
            palettes.put(locale, palette);
            if (palette != LanguagePalette.DEFAULT) {
                bundled.computeIfAbsent(DEFAULT_LOCALE, this::loadBundled);
                bundled.computeIfAbsent(locale, this::loadBundled);
            }
        }
        bundled.values().removeIf(java.util.Objects::isNull);
        return new LocaleSnapshot(active, loaded, Map.copyOf(bundled), Map.copyOf(palettes), perPlayer, new ConcurrentHashMap<>());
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
        return get(key, defaultText, null);
    }

    /** {@link #get(String, String)} in {@code locale}, a loaded locale ({@link #localeFor}); null is the active one. */
    public String get(String key, String defaultText, @Nullable String locale) {
        return locales.resolve(locale, key, defaultText, LanguageEntry::text);
    }

    /** Whether {@code settings.per-player-locale} is on: players read the file for their client's language. */
    public boolean isPerPlayer() {
        return locales.perPlayer();
    }

    /**
     * The loaded locale for a client language such as {@code zh_cn} ({@link ClientLocales}), or the
     * active locale when {@code settings.per-player-locale} is off.
     */
    public String localeFor(@Nullable String clientLocale) {
        LocaleSnapshot current = locales;
        if (!current.perPlayer() || clientLocale == null || clientLocale.isBlank()) return current.active();
        return current.clientMatches().computeIfAbsent(clientLocale,
                client -> ClientLocales.match(client, current.loaded().keySet(), current.active()));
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
        return getActionBar(key, defaultText, null);
    }

    @Nullable
    public String getActionBar(String key, @Nullable String defaultText, @Nullable String locale) {
        return locales.resolve(locale, key, defaultText, LanguageEntry::actionBar);
    }

    @Nullable
    public MessageSoundSpec getSound(Messages message) {
        return getSound(message.getKey());
    }

    @Nullable
    public MessageSoundSpec getSound(String key) {
        return getSound(key, null);
    }

    @Nullable
    public MessageSoundSpec getSound(String key, @Nullable String locale) {
        LocaleSnapshot current = locales;
        String reading = current.known(locale);
        LanguageEntry active = current.entry(reading, key);
        // A translation without a sound line keeps the default locale's sound; [sound] none silences it.
        if (active != null && (active.soundDeclared() || DEFAULT_LOCALE.equals(reading))) return active.sound();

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
        locales = snapshot(locale, loaded, locales.perPlayer());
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
