package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.message.Messages;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * {@code /core dump}: one text file in {@code plugins/Allium/dumps/} with what support needs to see:
 * the status, modules, commands, plugins and the configuration files. Passwords, tokens, webhook
 * links, hosts and IP addresses are hidden, and no player is named.
 */
public final class DiagnosticDump {

    static final String HIDDEN = "<hidden>";
    static final String FOLDER = "dumps";
    /** A key whose last word (split at - _ and spaces) is one of these is hidden, unless its value is true or false. */
    private static final Set<String> SECRET_WORDS = Set.of("password", "passwd", "pass", "pw", "secret", "token", "webhook",
            "webhooks", "license", "licence", "jdbc", "host", "hostname", "address", "username", "user", "ip", "url", "uri",
            "dsn", "credential", "credentials", "auth", "apikey");
    /** A value like these is hidden under any key: a Discord webhook, a JDBC link, a link with a login, an IPv4 address. */
    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?i)(discord(app)?\\.com/api/webhooks/|jdbc:|://[^/\\s]*@|(?<![\\d.])\\d{1,3}(\\.\\d{1,3}){3}(?![\\d.]))");
    private static final Pattern LINE = Pattern.compile("line (\\d+)");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT);
    private static final DateTimeFormatter HEADER_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx", Locale.ROOT);

    private DiagnosticDump() {
    }

    /** A key naming a secret: one holding password, secret, apikey or privatekey, or whose last word is a secret word ({@code webhook-name} is not). */
    static boolean secretKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        String joined = lower.replaceAll("[-_ ]", "");
        if (joined.contains("password") || joined.contains("secret") || joined.contains("apikey") || joined.contains("privatekey")) {
            return true;
        }
        String[] words = lower.split("[-_ ]+");
        return words.length > 0 && SECRET_WORDS.contains(words[words.length - 1]);
    }

    static boolean secretValue(String value) {
        return SECRET_VALUE.matcher(value).find();
    }

    /** Replaces every secret value in {@code yaml} with {@value #HIDDEN}; returns how many were hidden. Empty values and true/false stay. */
    static int redact(ConfigurationSection yaml) {
        int hidden = 0;
        for (String path : yaml.getKeys(true)) {
            if (yaml.isConfigurationSection(path)) continue;
            Object value = yaml.get(path);
            if (value == null || value instanceof Boolean || value instanceof String text && text.isEmpty()
                    || value instanceof List<?> list && list.isEmpty()) continue;
            String leaf = path.substring(path.lastIndexOf('.') + 1);
            if (secretKey(leaf) || value instanceof String text && secretValue(text)) {
                yaml.set(path, HIDDEN);
                hidden++;
            } else if (value instanceof List<?> list && list.stream().anyMatch(item -> item instanceof String text && secretValue(text))) {
                yaml.set(path, list.stream().map(item -> item instanceof String text && secretValue(text) ? HIDDEN : item).toList());
                hidden++;
            }
        }
        return hidden;
    }

    /** One configuration file as written, with its secrets hidden; a file that does not parse is named, not copied. */
    static String redactedFile(Path file) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file.toFile());
        } catch (InvalidConfigurationException invalid) {
            // The parser's message quotes the broken line, which may hold a secret.
            Matcher line = LINE.matcher(String.valueOf(invalid.getMessage()));
            return "(does not parse as YAML" + (line.find() ? " near line " + line.group(1) : "") + ")\n";
        } catch (IOException unreadable) {
            return "(could not be read)\n";
        }
        redact(yaml);
        return yaml.saveToString();
    }

    /** The configuration files to copy, as paths relative to the data folder, in order. */
    static List<String> configFiles(Path dataFolder) {
        List<String> files = new ArrayList<>();
        if (Files.isRegularFile(dataFolder.resolve("config.yml"))) files.add("config.yml");
        Path modules = dataFolder.resolve("modules");
        if (Files.isDirectory(modules)) {
            try (Stream<Path> list = Files.list(modules)) {
                list.filter(path -> Files.isRegularFile(path) && path.getFileName().toString().endsWith(".yml"))
                        .map(path -> "modules/" + path.getFileName()).sorted().forEach(files::add);
            } catch (IOException ignored) {
                // listed below as unreadable
            }
        }
        for (String module : codes.castled.allium.portable.ConfigLayout.files()) {
            String installed = codes.castled.allium.portable.ConfigLayout.installed(module);
            if (!installed.startsWith("modules/") && Files.isRegularFile(dataFolder.resolve(installed))) files.add(installed);
        }
        for (String name : codes.castled.allium.portable.ConfigLayout.BUKKIT_FEATURE_FILES) {
            if (codes.castled.allium.portable.ConfigLayout.featureFile(dataFolder, name).equals(dataFolder.resolve(name))) {
                files.add(name);
            }
        }
        return files;
    }

    /** The top of the data folder: each file with its size, each folder with how many entries it holds. */
    static List<String> folderListing(Path dataFolder) {
        List<String> out = new ArrayList<>();
        try (Stream<Path> list = Files.list(dataFolder)) {
            for (Path path : list.sorted(Comparator.comparing(each -> each.getFileName().toString())).toList()) {
                String name = path.getFileName().toString();
                if (name.equals(FOLDER)) continue;
                if (Files.isDirectory(path)) {
                    try (Stream<Path> inside = Files.list(path)) {
                        out.add(name + "/ (" + inside.count() + " entries)");
                    }
                } else {
                    out.add(name + " (" + Files.size(path) + " bytes)");
                }
            }
        } catch (IOException unreadable) {
            out.add("(could not list the folder)");
        }
        return out;
    }

    static String text(PluginStart plugin, ZonedDateTime now) {
        Path data = plugin.getDataFolder().toPath();
        var server = plugin.getServer();
        StringBuilder out = new StringBuilder();
        out.append("# Allium dump, ").append(HEADER_TIME.format(now)).append('\n');
        out.append("# Passwords, tokens, webhook links, hosts and IP addresses are shown as ").append(HIDDEN)
                .append(". Read it before you share it.\n");

        section(out, "Status");
        for (String line : ServerStatus.plain(ServerStatus.facts(plugin))) out.append(line).append('\n');
        out.append("Server version: ").append(server.getVersion()).append('\n');
        out.append("Bukkit version: ").append(server.getBukkitVersion()).append('\n');
        out.append("Java: ").append(System.getProperty("java.version")).append(" (").append(System.getProperty("java.vendor"))
                .append("), ").append(System.getProperty("os.name")).append(' ').append(System.getProperty("os.arch")).append('\n');
        Runtime runtime = Runtime.getRuntime();
        out.append("Memory: ").append((runtime.totalMemory() - runtime.freeMemory()) / 1_048_576).append(" MB used of ")
                .append(runtime.maxMemory() / 1_048_576).append(" MB\n");
        out.append("Online mode: ").append(server.getOnlineMode()).append('\n');

        section(out, "Commands");
        Map<String, List<CommandCheck.Entry>> byModule = CommandCheck.overview(plugin);
        List<String> disabled = new ArrayList<>(), taken = new ArrayList<>(), moduleOff = new ArrayList<>();
        int total = 0;
        for (var entries : byModule.values()) {
            for (CommandCheck.Entry entry : entries) {
                total++;
                String name = "/" + entry.spec().canonicalName();
                switch (entry.state()) {
                    case DISABLED -> disabled.add(name);
                    case TAKEN -> taken.add(name + " (" + entry.owner() + ")");
                    case MODULE_OFF -> moduleOff.add(name);
                    case ON -> {
                    }
                }
            }
        }
        out.append("Allium commands: ").append(total).append('\n');
        out.append("Off in disabled-commands: ").append(disabled.isEmpty() ? "none" : String.join(", ", disabled)).append('\n');
        out.append("Answered by another plugin: ").append(taken.isEmpty() ? "none" : String.join(", ", taken)).append('\n');
        out.append("In a module that is off: ").append(moduleOff.isEmpty() ? "none" : String.join(", ", moduleOff)).append('\n');

        Plugin[] plugins = server.getPluginManager().getPlugins();
        section(out, "Plugins (" + plugins.length + ")");
        for (Plugin each : Stream.of(plugins).sorted(Comparator.comparing(each -> each.getName().toLowerCase(Locale.ROOT))).toList()) {
            out.append(each.getName()).append(' ').append(each.getDescription().getVersion())
                    .append(each.isEnabled() ? "" : " (disabled)").append('\n');
        }

        for (String file : configFiles(data)) {
            section(out, file);
            out.append(redactedFile(data.resolve(file)));
        }

        section(out, "Files in plugins/" + data.getFileName());
        for (String line : folderListing(data)) out.append(line).append('\n');
        return out.toString();
    }

    private static void section(StringBuilder out, String title) {
        out.append("\n== ").append(title).append(" ==\n");
    }

    /** Writes the dump and returns its path. */
    static Path write(PluginStart plugin, ZonedDateTime now) throws IOException {
        Path folder = plugin.getDataFolder().toPath().resolve(FOLDER);
        Files.createDirectories(folder);
        Path file = folder.resolve("dump-" + FILE_TIME.format(now) + ".txt");
        Files.writeString(file, text(plugin, now), StandardCharsets.UTF_8);
        return file;
    }

    /** Answers {@code /core dump}. */
    static void run(PluginStart plugin, CommandSender sender) {
        try {
            Path file = write(plugin, ZonedDateTime.now());
            // plugins/Allium/dumps/..., from the server folder.
            Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().getParent();
            Path root = plugins == null ? null : plugins.getParent();
            String shown = root == null ? file.toString() : root.relativize(file.toAbsolutePath()).toString();
            plugin.logger().info(sender.getName() + " wrote a dump to " + shown + ".");
            Line.sendAll(plugin, sender, List.of(new Line(Messages.DUMP_WRITTEN, "{file}", shown.replace('\\', '/'))));
        } catch (IOException | RuntimeException failed) {
            plugin.logger().warning("Could not write the dump: " + failed);
            Line.sendAll(plugin, sender, List.of(new Line(Messages.DUMP_FAILED, "{error}", failed.getClass().getSimpleName())));
        }
    }
}
