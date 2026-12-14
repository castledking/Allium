package codes.castled.allium.portable;

import codes.castled.allium.afk.AfkTiers;
import codes.castled.allium.message.LanguagePalette;
import codes.castled.allium.message.LanguagePaletteFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Loads {@code plugins/Allium/config.yml} and {@code plugins/Allium/lang/<locale>.yml} on native
 * Fabric (1.14–26.3) and NeoForge (1.20.2–26.3) servers, extracting bundled default files on first
 * start without overwriting user edits. The text pages go into {@code customtext/}
 * ({@link CustomTextFolder}).
 */
public final class NativeConfig {
    private static final String RESOURCE_PREFIX = "allium-defaults/";
    private static final String DEFAULT_LOCALE = "en_US";
    private static final Pattern RGB = Pattern.compile("&#([0-9a-fA-F]{6})");
    private static final Pattern ENCODED_RGB = Pattern.compile("(?i)§x(?:§[0-9a-f]){6}");
    private static final List<String> DEFAULT_FILES = Arrays.asList(
            "config.yml",
            "lang/en_US.yml",
            "lang/es_ES.yml",
            "lang/zh_CN.yml"
    );

    private final Path dataDirectory;
    /** Set on a per-player view ({@link #forClient}): the config it reads, and the locale it speaks. */
    private final NativeConfig parent;
    private final String pinned;
    private final java.util.concurrent.ConcurrentMap<String, NativeConfig> views = new java.util.concurrent.ConcurrentHashMap<String, NativeConfig>();
    /** The other language files, loaded when {@code settings.per-player-locale} is on; empty otherwise. */
    private volatile java.util.Map<String, LocaleState> clientLocales = Collections.emptyMap();
    private volatile NativeYaml config = NativeYaml.empty();
    private volatile AfkTiers afkTiers;
    private volatile LocaleState locale = new LocaleState(DEFAULT_LOCALE, NativeYaml.empty(), NativeYaml.empty(), LanguagePalette.DEFAULT);

    private static final class LocaleState {
        final String name;
        final NativeYaml lang;
        final NativeYaml stock;
        final LanguagePalette palette;

        LocaleState(String name, NativeYaml lang, NativeYaml stock, LanguagePalette palette) {
            this.name = name;
            this.lang = lang;
            this.stock = stock;
            this.palette = palette;
        }

        String prefix() {
            return palette.apply("prefix", lang.getString("prefix", "&8[&dAllium&8]&r"), stock.getString("prefix", null));
        }
    }

    public NativeConfig(Path dataDirectory) {
        this.dataDirectory = dataDirectory;
        this.parent = null;
        this.pinned = null;
        reload();
    }

    private NativeConfig(NativeConfig parent, String pinned) {
        this.dataDirectory = parent.dataDirectory;
        this.parent = parent;
        this.pinned = pinned;
    }

    private NativeConfig root() {
        return parent == null ? this : parent;
    }

    private LocaleState state() {
        if (parent == null) return locale;
        LocaleState own = parent.clientLocales.get(pinned);
        return own != null ? own : parent.locale;
    }

    /**
     * This config speaking the language file closest to a client's language ({@code zh_cn}) when
     * {@code settings.per-player-locale} is on; otherwise, or with no closer file, this config.
     */
    public NativeConfig forClient(String language) {
        final NativeConfig root = root();
        java.util.Map<String, LocaleState> others = root.clientLocales;
        if (language == null || others.isEmpty()) return root;
        List<String> names = new ArrayList<String>(others.keySet());
        names.add(root.locale.name);
        String match = codes.castled.allium.message.ClientLocales.match(language, names, root.locale.name);
        if (match.equals(root.locale.name) || !others.containsKey(match)) return root;
        return root.views.computeIfAbsent(match, name -> new NativeConfig(root, name));
    }

    /** Whether {@code settings.per-player-locale} is on and there is more than one language file. */
    public boolean perPlayerLocale() {
        return !root().clientLocales.isEmpty();
    }

    public Path dataDirectory() {
        return dataDirectory;
    }

    public synchronized void reload() {
        if (parent != null) {
            parent.reload();
            return;
        }
        extractDefaults();
        // Chat, moderation and the creative manager live in modules/ since 1.1: move them out of an
        // older config.yml once, write any module file that is missing, and read them with config.yml.
        Set<String> unmoved = moveModuleSettings();
        for (String module : ConfigLayout.files()) {
            if (!unmoved.contains(module)) extract(ConfigLayout.path(module), dataDirectory.resolve(ConfigLayout.path(module)));
        }
        try {
            List<String> lines = new ArrayList<String>(Files.readAllLines(dataDirectory.resolve("config.yml"), StandardCharsets.UTF_8));
            for (String module : ConfigLayout.files()) {
                Path file = dataDirectory.resolve(ConfigLayout.path(module));
                if (unmoved.contains(module) || !Files.isRegularFile(file)) continue;
                lines.add("");
                lines.addAll(Files.readAllLines(file, StandardCharsets.UTF_8));
            }
            config = NativeYaml.parse(lines);
        } catch (IOException ignored) {
            config = NativeYaml.empty();
        }
        NativeYaml.Section info = config.root().section("info");
        NativeYaml.Section afk = info == null ? null : info.section("afk");
        NativeYaml.Section tiers = afk == null ? null : afk.section("tiers");
        long kick = config.getLong("info.afk.kick-after-seconds", 600);
        afkTiers = AfkTiers.read(Math.max(0L, config.getLong("info.afk.auto-afk-seconds", 300)),
                kick == -1 ? -1 : Math.max(1L, kick), tiers == null ? Collections.emptyMap() : tiers.toMap(),
                message -> System.err.println("[Allium] " + message));
        String requested = config.getString("settings.locale", DEFAULT_LOCALE).trim();
        if (!requested.matches("[A-Za-z0-9_-]{2,16}")) {
            requested = DEFAULT_LOCALE;
        }
        Path langFolder = dataDirectory.resolve("lang");
        Path defaultLang = langFolder.resolve(DEFAULT_LOCALE + ".yml");
        Path langFile = langFolder.resolve(requested + ".yml");
        if (!Files.isRegularFile(langFile)) {
            requested = DEFAULT_LOCALE;
            langFile = defaultLang;
        }
        NativeYaml lang = readLang(langFile);
        NativeYaml defaults = DEFAULT_LOCALE.equals(requested) ? lang : readLang(defaultLang);
        locale = localeState(requested, lang, defaults);
        java.util.Map<String, LocaleState> others = new java.util.TreeMap<String, LocaleState>();
        if (config.getBoolean("settings.per-player-locale", false)) {
            try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(langFolder, "*.yml")) {
                for (Path file : files) {
                    String name = file.getFileName().toString();
                    name = name.substring(0, name.length() - ".yml".length());
                    if (name.equals(requested) || !name.matches("[A-Za-z0-9_-]{2,16}") || !Files.isRegularFile(file)) continue;
                    NativeYaml other = DEFAULT_LOCALE.equals(name) ? defaults : readLang(file);
                    others.put(name, localeState(name, other, defaults));
                }
            } catch (IOException unreadable) {
                System.err.println("[Allium] Could not list the language files: " + unreadable.getMessage());
            }
        }
        clientLocales = Collections.unmodifiableMap(others);
    }

    private static LocaleState localeState(String name, NativeYaml lang, NativeYaml defaults) {
        LanguagePalette palette = LanguagePalette.DEFAULT.withOverrides(key -> defaults.getString("colors." + key, null));
        if (lang != defaults) palette = palette.withOverrides(key -> lang.getString("colors." + key, null));
        return new LocaleState(name, lang, palette == LanguagePalette.DEFAULT ? NativeYaml.empty() : bundledLang(name), palette);
    }

    private static NativeYaml readLang(Path file) {
        NativeYaml lang;
        try {
            lang = NativeYaml.load(file);
        } catch (IOException unavailable) {
            return NativeYaml.empty();
        }
        try {
            String name = file.getFileName().toString();
            if ((name.equals("en_US.yml") || name.equals("es_ES.yml")) && Files.isRegularFile(file)
                    && !lang.root().contains("colors") && LanguagePaletteFile.addDefaults(file)) {
                return NativeYaml.load(file);
            }
        } catch (IOException unavailable) {
            System.err.println("[Allium] Could not add colors to " + file.getFileName() + ": " + unavailable.getMessage());
        }
        return lang;
    }

    private static NativeYaml bundledLang(String locale) {
        try (InputStream input = bundled("lang/" + locale + ".yml")) {
            if (input != null) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
                return NativeYaml.parse(reader.lines().collect(Collectors.toList()));
            }
        } catch (IOException | java.io.UncheckedIOException ignored) {
            // Installed templates can still use the named colors if the bundled locale is unavailable.
        }
        return NativeYaml.empty();
    }

    public NativeYaml raw() {
        return root().config;
    }

    public AfkTiers afkTiers() {
        return root().afkTiers;
    }

    public NativeYaml langRaw() {
        return state().lang;
    }

    public String activeLocale() {
        return state().name;
    }

    public String prefix() {
        return formatColors(state().prefix());
    }

    /** Formats a localized message from {@code plugins/Allium/lang/<locale>.yml}, expanding {@code {prefix}}. */
    public String format(String key, String fallback, String... placeholders) {
        return message(key, fallback, placeholders).text;
    }

    /** Formats the first action-bar line in a localized message. */
    public String actionBar(String key, String fallback, String... placeholders) {
        LocaleState locale = state();
        String template = actionBarText(locale.lang, key);
        return formatText(locale, key, template == null ? fallback : template,
                actionBarText(locale.stock, key), UnaryOperator.identity(), placeholders);
    }

    /**
     * A localized message and its sound. A lang entry is a string, a {@code text:} section, or a list of
     * lines where a {@code [sound] <id> [pitch] [volume]} line names the sound and other lines are the
     * text; {@code [actionbar]} lines are left out. A sound's missing volume and pitch fall back to
     * {@code sounds.defaults} in config.yml, and its volume is scaled by
     * {@code sounds.messages.fallback-volume}.
     */
    public Message message(String key, String fallback, String... placeholders) {
        return messageExpanded(key, fallback, UnaryOperator.identity(), placeholders);
    }

    public Message messageExpanded(String key, String fallback, UnaryOperator<String> expand, String... placeholders) {
        LocaleState locale = state();
        NativeYaml lang = locale.lang;
        String template = scalarText(lang, key);
        String sound = null;
        float volume = -1F;
        float pitch = -1F;
        if (template == null) {
            List<String> lines = lang.getStringList(key);
            if (!lines.isEmpty()) {
                StringBuilder text = new StringBuilder();
                for (String line : lines) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("[sound]")) {
                        if (sound != null) continue;
                        String[] parts = trimmed.substring("[sound]".length()).trim().split("\\s+");
                        if (parts.length == 0 || parts[0].isEmpty() || "none".equalsIgnoreCase(parts[0])) {
                            sound = "";
                            continue;
                        }
                        sound = parts[0];
                        if (parts.length >= 2) pitch = number(parts[1], -1F);
                        if (parts.length >= 3) volume = number(parts[2], -1F);
                    } else if (!trimmed.startsWith("[actionbar]")) {
                        if (text.length() > 0) text.append('\n');
                        text.append(line);
                    }
                }
                template = text.toString();
            }
        }
        if (template == null) template = fallback == null ? "" : fallback;
        String stock = locale.palette != LanguagePalette.DEFAULT && template.indexOf('&') >= 0 ? stockText(locale.stock, key) : null;
        String text = formatText(locale, key, template, stock, expand, placeholders);
        if (sound == null || sound.isEmpty() || !Message.SOUND_ID.matcher(sound).matches()) {
            return new Message(text, null, 0F, 0F);
        }
        NativeYaml config = root().config;
        if (volume < 0F) volume = number(config.getString("sounds.defaults.volume", "1.0"), 1F);
        if (pitch < 0F) pitch = number(config.getString("sounds.defaults.pitch", "1.0"), 1F);
        float authored = Math.max(0F, volume);
        if (authored <= 0F) return new Message(text, null, 0F, 0F);
        float played = (float) (authored * messageSoundFallback());
        // Kept with its authored volume even when the fallback mutes it, so a player's /mfx volume can play it.
        return new Message(text, sound.contains(":") ? sound : "minecraft:" + sound, played,
                Math.max(0.5F, Math.min(2F, pitch)), authored);
    }

    private static String scalarText(NativeYaml lang, String key) {
        return lang.getString(key + ".text", lang.getString(key, null));
    }

    private static String actionBarText(NativeYaml lang, String key) {
        for (String line : lang.getStringList(key)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[actionbar]")) return trimmed.substring("[actionbar]".length()).trim();
        }
        return null;
    }

    private static String formatText(LocaleState locale, String key, String template, String stock,
                                     UnaryOperator<String> expand, String[] placeholders) {
        String authored = locale.palette.apply(key, template == null ? "" : template, stock);
        // Expand values after translating the template's colour codes.
        String text = formatColors(expand.apply(authored.replace("{prefix}", locale.prefix())));
        for (int i = 0; i + 1 < placeholders.length; i += 2) {
            String token = placeholders[i];
            String value = placeholders[i + 1] == null ? "" : placeholders[i + 1];
            if (token != null) text = text.replace(token, value);
        }
        return text;
    }

    public static String formatColors(String template) {
        String colors = NativePlayerInfo.translateColorCodes(template);
        if (colors.indexOf("&#") < 0) return colors;
        Matcher matches = RGB.matcher(colors);
        StringBuffer text = new StringBuffer();
        while (matches.find()) {
            StringBuilder rgb = new StringBuilder("§x");
            for (char digit : matches.group(1).toCharArray()) rgb.append('§').append(Character.toLowerCase(digit));
            matches.appendReplacement(text, rgb.toString());
        }
        return matches.appendTail(text).toString();
    }

    /** Removes RGB codes for the Fabric adapter on Minecraft 1.14. */
    public static String withoutRgb(String message) {
        return message.indexOf("§x") < 0 ? message : ENCODED_RGB.matcher(message).replaceAll("");
    }

    private static String stockText(NativeYaml lang, String key) {
        String text = scalarText(lang, key);
        if (text != null) return text;
        return lang.getStringList(key).stream().filter(line -> {
            String trimmed = line.trim();
            return !trimmed.startsWith("[sound]") && !trimmed.startsWith("[actionbar]");
        }).collect(Collectors.joining("\n"));
    }

    /** {@code sounds.messages.fallback-volume} from 0 to 1: the message sound volume of players without their own. */
    public double messageSoundFallback() {
        float scale = number(root().config.getString("sounds.messages.fallback-volume", "1.0"), 1F);
        return Math.max(0F, Math.min(1F, scale));
    }

    private static float number(String raw, float fallback) {
        try {
            float value = Float.parseFloat(raw.trim());
            return Float.isNaN(value) || Float.isInfinite(value) ? fallback : value;
        } catch (RuntimeException invalid) {
            return fallback;
        }
    }

    /** A message's text (colour codes applied) and its optional sound. */
    public static final class Message {
        static final java.util.regex.Pattern SOUND_ID = java.util.regex.Pattern.compile("[a-z0-9_.-]+(:[a-z0-9_./-]+)?");

        public final String text;
        /** A namespaced sound id, or null for none. */
        public final String sound;
        /** The volume for a player at {@code sounds.messages.fallback-volume}. */
        public final float volume;
        public final float pitch;
        /** The lang entry's own volume (or {@code sounds.defaults.volume}), before any player's volume. */
        public final float authoredVolume;

        public Message(String text, String sound, float volume, float pitch) {
            this(text, sound, volume, pitch, volume);
        }

        public Message(String text, String sound, float volume, float pitch, float authoredVolume) {
            this.text = text;
            this.sound = sound;
            this.volume = volume;
            this.pitch = pitch;
            this.authoredVolume = authoredVolume;
        }

        public static Message plain(String text) {
            return new Message(text, null, 0F, 0F);
        }
    }

    public boolean isModuleEnabled(String module) {
        return root().config.getBoolean("modules." + module.toLowerCase(Locale.ROOT), true);
    }

    private void extractDefaults() {
        try {
            Files.createDirectories(dataDirectory);
        } catch (IOException ignored) {
            return;
        }
        // Text pages live in customtext/ since 1.1; the bundled copies stay at the resource root.
        CustomTextFolder.migrate(dataDirectory,
                line -> System.out.println("[Allium] " + line), line -> System.err.println("[Allium] " + line));
        List<String> files = new ArrayList<String>(DEFAULT_FILES);
        boolean oldCustom = Files.isRegularFile(CustomTextFolder.file(dataDirectory, "customtext.txt"));
        for (String page : CustomTextFolder.DEFAULTS) {
            if (!(oldCustom && "custom.txt".equals(page))) files.add(page);
        }
        for (String rel : files) {
            Path target = CustomTextFolder.isPage(rel) ? CustomTextFolder.file(dataDirectory, rel) : dataDirectory.resolve(rel);
            extract(rel, target);
        }
        ConfigLayout.moveFeatureFiles(dataDirectory, ConfigLayout.SHARED_FEATURE_FILES,
                line -> System.out.println("[Allium] " + line), line -> System.err.println("[Allium] " + line));
        for (String name : ConfigLayout.SHARED_FEATURE_FILES) {
            Path target = ConfigLayout.featureFile(dataDirectory, name);
            if (!Files.isRegularFile(target)) extract(ConfigLayout.path(name), target);
        }
        // Fallback minimal config.yml if running in an environment without bundled resources (e.g. unit tests)
        Path cfgFile = dataDirectory.resolve("config.yml");
        if (!Files.exists(cfgFile)) {
            writeFallback(cfgFile, CONFIG_PLACEHOLDER);
        }
        Path enLang = dataDirectory.resolve("lang").resolve("en_US.yml");
        if (!Files.exists(enLang)) {
            writeFallback(enLang, LANG_PLACEHOLDER);
        }
    }

    /** Writes the bundled {@code rel} to {@code target} unless the admin already has that file. */
    private void extract(String rel, Path target) {
        // A placeholder this class wrote when its JAR had no defaults is replaced; anything else is the admin's.
        if (Files.exists(target) && !isPlaceholder(target)) return;
        InputStream in = bundled(rel);
        if (in == null) return;
        try {
            try {
                Files.createDirectories(target.getParent());
                Path tmp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
                try {
                    Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            } finally {
                in.close();
            }
        } catch (IOException ignored) {
        }
    }

    private static InputStream bundled(String rel) {
        ClassLoader cl = NativeConfig.class.getClassLoader();
        if (cl == null) return null;
        InputStream in = cl.getResourceAsStream(RESOURCE_PREFIX + rel);
        return in != null ? in : cl.getResourceAsStream(rel);
    }

    private Set<String> moveModuleSettings() {
        try {
            ConfigLayout.Migration migration = ConfigLayout.migrate(dataDirectory, rel -> {
                List<String> lines = new ArrayList<String>();
                InputStream in = bundled(rel);
                if (in == null) return lines;
                try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) lines.add(line);
                } catch (IOException ignored) {
                }
                return lines;
            }, lines -> NativeYaml.parse(lines).root().toMap(),
                    line -> System.out.println("[Allium] " + line), line -> System.err.println("[Allium] " + line));
            return migration.skipped;
        } catch (IOException error) {
            System.err.println("[Allium] Could not move settings into modules/ (" + error.getMessage() + "); they stay in config.yml.");
            return new java.util.LinkedHashSet<String>(ConfigLayout.files());
        }
    }

    private static final String CONFIG_PLACEHOLDER = "# Allium Configuration\nsettings:\n  locale: en_US\n";
    private static final String LANG_PLACEHOLDER =
            "prefix: '&8[&dAllium&8]&r'\ncore:\n  reload-success: '{prefix} &aConfiguration reloaded.'\n";

    /** Whether {@code file} is exactly the stand-in written when no bundled defaults were found. */
    private static boolean isPlaceholder(Path file) {
        try {
            if (Files.size(file) > 256) return false;
            String content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            return content.equals(CONFIG_PLACEHOLDER) || content.equals(LANG_PLACEHOLDER);
        } catch (IOException unreadable) {
            return false;
        }
    }

    private static void writeFallback(Path target, String content) {
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }
}
