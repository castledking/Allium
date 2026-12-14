package codes.castled.allium.legacy;

import codes.castled.allium.message.LanguagePalette;
import codes.castled.allium.message.LanguagePaletteFile;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Java 8 / 1.12.2-1.19.4 language manager reading Allium's real {@code lang/<locale>.yml} files
 * ({@code en_US.yml}, {@code es_ES.yml}, or custom locales) with full {@code [sound]} and
 * {@code [actionbar]} entry parsing and fallback to {@code en_US}.
 */
final class LegacyLanguageManager {

    static final String DEFAULT_LOCALE = "en_US";
    private static final String LANG_DIR = "lang";
    private static final String SOUND_PREFIX = "[sound]";
    private static final String ACTIONBAR_PREFIX = "[actionbar]";

    static final class SoundSpec {
        final String soundId;
        final Double volume;
        final Double pitch;

        SoundSpec(String soundId, Double volume, Double pitch) {
            this.soundId = soundId;
            this.volume = volume;
            this.pitch = pitch;
        }
    }

    static final class Entry {
        final String text;
        final String actionBar;
        final SoundSpec sound;
        final boolean soundDeclared;

        Entry(String text, String actionBar, SoundSpec sound, boolean soundDeclared) {
            this.text = text == null ? "" : text;
            this.actionBar = actionBar;
            this.sound = sound;
            this.soundDeclared = soundDeclared;
        }

        static Entry read(Object value) {
            if (value instanceof String) {
                String raw = (String) value;
                if (isActionBarLine(raw)) {
                    String bar = extractActionBar(raw);
                    return new Entry("", bar.isEmpty() ? null : bar, null, false);
                }
                return new Entry(raw, null, null, false);
            }
            if (value instanceof ConfigurationSection) {
                ConfigurationSection section = (ConfigurationSection) value;
                if (!section.contains("text") && !section.contains("actionbar") && !section.contains("sound")) {
                    return null;
                }
                String bar = section.contains("actionbar") ? section.getString("actionbar", "").trim() : null;
                Double vol = section.contains("volume") ? Double.valueOf(section.getDouble("volume")) : null;
                Double pitch = section.contains("pitch") ? Double.valueOf(section.getDouble("pitch")) : null;
                return new Entry(
                        section.getString("text", ""),
                        bar == null || bar.isEmpty() ? null : bar,
                        parseSound(section.getString("sound"), vol, pitch),
                        section.contains("sound")
                );
            }
            if (!(value instanceof List)) {
                return null;
            }
            List<?> lines = (List<?>) value;
            List<String> textLines = new ArrayList<String>();
            String actionBar = null;
            boolean actionBarSeen = false;
            SoundSpec selected = null;
            boolean soundSeen = false;
            for (Object raw : lines) {
                if (!(raw instanceof String)) continue;
                String line = (String) raw;
                if (line.startsWith(SOUND_PREFIX)) {
                    if (soundSeen) continue;
                    soundSeen = true;
                    String rest = line.substring(SOUND_PREFIX.length()).trim();
                    if (rest.isEmpty()) continue;
                    String[] parts = rest.split("\\s+");
                    if (parts.length < 1 || parts.length > 3) continue;
                    Double pitch = parts.length >= 2 ? parseDouble(parts[1]) : null;
                    Double volume = parts.length == 3 ? parseDouble(parts[2]) : null;
                    selected = parseSound(parts[0], volume, pitch);
                } else if (isActionBarLine(line)) {
                    if (actionBarSeen) continue;
                    actionBarSeen = true;
                    String bar = extractActionBar(line);
                    if (!bar.isEmpty()) actionBar = bar;
                } else {
                    textLines.add(line);
                }
            }
            StringBuilder joined = new StringBuilder();
            for (int i = 0; i < textLines.size(); i++) {
                if (i > 0) joined.append('\n');
                joined.append(textLines.get(i));
            }
            return new Entry(joined.toString(), actionBar, selected, soundSeen);
        }

        private static boolean isActionBarLine(String line) {
            return line.length() >= ACTIONBAR_PREFIX.length()
                    && line.regionMatches(true, 0, ACTIONBAR_PREFIX, 0, ACTIONBAR_PREFIX.length())
                    && (line.length() == ACTIONBAR_PREFIX.length()
                            || Character.isWhitespace(line.charAt(ACTIONBAR_PREFIX.length())));
        }

        private static String extractActionBar(String line) {
            return line.substring(ACTIONBAR_PREFIX.length()).trim();
        }

        private static Double parseDouble(String s) {
            try {
                double d = Double.parseDouble(s);
                return Double.isFinite(d) ? Double.valueOf(d) : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private static SoundSpec parseSound(String id, Double volume, Double pitch) {
            if (id == null) return null;
            String trimmed = id.trim();
            if (trimmed.isEmpty()) return null;
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if ("none".equals(lower) || "off".equals(lower)) return null;
            if (trimmed.indexOf(':') < 0 && trimmed.indexOf('.') >= 0) {
                trimmed = "minecraft:" + trimmed;
            }
            return new SoundSpec(trimmed, volume, pitch);
        }
    }

    private final JavaPlugin plugin;
    private final LegacyConfigManager configManager;
    private volatile Locales locales = new Locales(DEFAULT_LOCALE, null, null, null, null, LanguagePalette.DEFAULT);
    /** The other language files, loaded when {@code settings.per-player-locale} is on; empty otherwise. */
    private volatile Map<String, Locales> clientLocales = Collections.emptyMap();
    private static final String[] BUNDLED_LOCALES = {"en_US", "es_ES", "zh_CN"};

    private static final class Locales {
        final String locale;
        final FileConfiguration active;
        final FileConfiguration defaults;
        final FileConfiguration bundledActive;
        final FileConfiguration bundledDefault;
        final LanguagePalette palette;

        Locales(String locale, FileConfiguration active, FileConfiguration defaults, FileConfiguration bundledActive,
                FileConfiguration bundledDefault, LanguagePalette palette) {
            this.locale = locale;
            this.active = active;
            this.defaults = defaults;
            this.bundledActive = bundledActive;
            this.bundledDefault = bundledDefault;
            this.palette = palette;
        }

        String resolve(String key, String fallback, boolean actionBar) {
            Entry entry = readEntry(active, key);
            FileConfiguration bundled = entry == null ? bundledDefault : bundledActive;
            if (entry == null) entry = readEntry(defaults, key);
            if (entry == null && fallback != null) entry = Entry.read(fallback);
            String text = content(entry, actionBar);
            Entry stock = text != null && text.indexOf('&') >= 0 ? readEntry(bundled, key) : null;
            return palette.apply(key, text, content(stock, actionBar));
        }

        private static String content(Entry entry, boolean actionBar) {
            if (entry == null) return null;
            return actionBar ? entry.actionBar : entry.text;
        }
    }

    LegacyLanguageManager(JavaPlugin plugin, LegacyConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
    }

    synchronized void load() {
        String locale = configManager.locale();
        FileConfiguration defaults = loadLocale(DEFAULT_LOCALE);
        Locales main = build(locale, defaults);
        Map<String, Locales> others = new TreeMap<String, Locales>();
        if (configManager.perPlayerLocale()) {
            for (String name : availableLocales()) {
                if (!name.equals(locale)) others.put(name, build(name, defaults));
            }
        }
        locales = main;
        clientLocales = Collections.unmodifiableMap(others);
    }

    private Set<String> availableLocales() {
        Set<String> names = new TreeSet<String>(java.util.Arrays.asList(BUNDLED_LOCALES));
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

    private Locales build(String locale, FileConfiguration defaults) {
        FileConfiguration active = DEFAULT_LOCALE.equals(locale) ? defaults : loadLocale(locale);
        LanguagePalette palette = LanguagePalette.DEFAULT.withOverrides(name -> defaults.getString("colors." + name));
        if (active != defaults) palette = palette.withOverrides(name -> active.getString("colors." + name));
        FileConfiguration bundledDefault = null;
        FileConfiguration bundledActive = null;
        if (palette != LanguagePalette.DEFAULT) {
            bundledDefault = loadBundledYaml(LANG_DIR + "/" + DEFAULT_LOCALE + ".yml");
            bundledActive = active == defaults ? bundledDefault : loadBundledYaml(LANG_DIR + "/" + locale + ".yml");
        }
        return new Locales(locale, active, defaults, bundledActive, bundledDefault, palette);
    }

    /** Whether {@code settings.per-player-locale} is on and there is more than one language file. */
    boolean perPlayer() {
        return !clientLocales.isEmpty();
    }

    /** The loaded locale for a client language such as {@code zh_cn}, or the active locale. */
    String localeFor(String client) {
        Locales main = locales;
        Map<String, Locales> others = clientLocales;
        if (client == null || others.isEmpty()) return main.locale;
        List<String> names = new ArrayList<String>(others.keySet());
        names.add(main.locale);
        return codes.castled.allium.message.ClientLocales.match(client, names, main.locale);
    }

    private Locales in(String locale) {
        if (locale == null) return locales;
        Locales other = clientLocales.get(locale);
        return other != null ? other : locales;
    }

    void reload() {
        load();
    }

    String getActiveLocale() {
        return locales.locale;
    }

    int getLoadedEntryCount() {
        FileConfiguration cfg = locales.active;
        if (cfg == null) return 0;
        int count = 0;
        for (String key : cfg.getKeys(true)) {
            if (!key.startsWith("colors.") && !cfg.isConfigurationSection(key)) count++;
        }
        return count;
    }

    String getPrefix() {
        return getPrefix(null);
    }

    String getPrefix(String locale) {
        String prefix = getText("prefix", "&7[&dAllium&7]", locale);
        return prefix == null || prefix.isEmpty() ? "&7[&dAllium&7]" : prefix;
    }

    String getText(String key, String defaultText) {
        return getText(key, defaultText, null);
    }

    /** The text in {@code locale} ({@link #localeFor}); null is the active locale. */
    String getText(String key, String defaultText, String locale) {
        return in(locale).resolve(key, defaultText == null ? "" : defaultText, false);
    }

    String getActionBar(String key) {
        return getActionBar(key, null);
    }

    String getActionBar(String key, String locale) {
        return in(locale).resolve(key, null, true);
    }

    SoundSpec getSound(String key) {
        return getSound(key, null);
    }

    SoundSpec getSound(String key, String locale) {
        Locales current = in(locale);
        Entry active = readEntry(current.active, key);
        if (active != null && (active.soundDeclared || DEFAULT_LOCALE.equals(current.locale))) {
            return active.sound;
        }
        Entry fallback = readEntry(current.defaults, key);
        return fallback != null ? fallback.sound : (active != null ? active.sound : null);
    }

    private static Entry readEntry(FileConfiguration cfg, String key) {
        return cfg == null ? null : Entry.read(cfg.get(key));
    }

    private FileConfiguration loadLocale(String locale) {
        String resourcePath = LANG_DIR + "/" + locale + ".yml";
        File file = new File(plugin.getDataFolder(), resourcePath);
        if (!file.exists()) {
            if (plugin.getResource(resourcePath) != null) {
                try {
                    plugin.saveResource(resourcePath, false);
                } catch (Throwable ignored) {
                }
            } else {
                copyDefaultLocale(file);
            }
        }
        YamlConfiguration bundled = loadBundledYaml(resourcePath);
        YamlConfiguration yml = bundled;
        if (file.isFile()) {
            yml = new YamlConfiguration();
            try {
                yml.load(file);
                if (bundled.isConfigurationSection("colors") && !yml.contains("colors")
                        && LanguagePaletteFile.addDefaults(file.toPath())) {
                    // Legacy Bukkit loads into the existing map, retaining its original key order.
                    YamlConfiguration withPalette = new YamlConfiguration();
                    withPalette.load(file);
                    yml = withPalette;
                }
            } catch (IOException | InvalidConfigurationException unavailable) {
                plugin.getLogger().warning("Could not load or add colors to " + resourcePath + ": " + unavailable.getMessage());
                return yml;
            }
        }
        int added = LegacyConfigManager.syncMissingKeys(yml, bundled);
        if (added > 0 && file.isFile()) {
            try {
                yml.save(file);
            } catch (IOException ignored) {
            }
        }
        plugin.getLogger().info("Loaded locale: " + locale);
        return yml;
    }

    private void copyDefaultLocale(File target) {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        InputStream in = plugin.getResource(LANG_DIR + "/" + DEFAULT_LOCALE + ".yml");
        if (in == null) return;
        try {
            Files.copy(in, target.toPath());
        } catch (IOException ignored) {
        } finally {
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    private YamlConfiguration loadBundledYaml(String resourcePath) {
        InputStream in = plugin.getResource(resourcePath);
        if (in == null) return new YamlConfiguration();
        try {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } finally {
            try { in.close(); } catch (IOException ignored) {}
        }
    }
}
