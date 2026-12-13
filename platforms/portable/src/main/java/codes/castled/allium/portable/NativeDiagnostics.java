package codes.castled.allium.portable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What {@code /core status} and {@code /core dump} report on Fabric and NeoForge, with the same
 * secret hiding as the Bukkit dump: values under keys that name a password, token, webhook, host,
 * user, IP or link, and anywhere a Discord webhook, a JDBC link, a link with a login or an IPv4
 * address, become {@value #HIDDEN}.
 */
public final class NativeDiagnostics {
    public static final String HIDDEN = "<hidden>";
    public static final String FOLDER = "dumps";
    private static final Set<String> SECRET_WORDS = new HashSet<String>(Arrays.asList("password", "passwd", "pass", "pw",
            "secret", "token", "webhook", "webhooks", "license", "licence", "jdbc", "host", "hostname", "address",
            "username", "user", "ip", "url", "uri", "dsn", "credential", "credentials", "auth", "apikey"));
    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?i)(discord(app)?\\.com/api/webhooks/|jdbc:|://[^/\\s]*@|(?<![\\d.])\\d{1,3}(\\.\\d{1,3}){3}(?![\\d.]))");
    /** {@code key: value}, the key bare or quoted. */
    private static final Pattern ENTRY = Pattern.compile("^(\\s*)(['\"]?)([^'\"#:]+?)\\2\\s*:(\\s*)(.*)$");
    private static final Pattern ITEM = Pattern.compile("^(\\s*)-\\s*(.*)$");

    /** Facts for {@code /core status}; a null mode is off. */
    public static final class Facts {
        public final String version, server, java;
        public final long uptimeMillis;
        public final List<String> hooks;
        public final NativeServerAccess.Active lockdown, maintenance;
        public final String update, staged;
        public final int players;
        public final List<String> worlds;
        public final long now;

        public Facts(String version, String server, String java, long uptimeMillis, List<String> hooks,
                     NativeServerAccess.Active lockdown, NativeServerAccess.Active maintenance,
                     String update, String staged, int players, List<String> worlds, long now) {
            this.version = version;
            this.server = server;
            this.java = java;
            this.uptimeMillis = uptimeMillis;
            this.hooks = Collections.unmodifiableList(new ArrayList<String>(hooks));
            this.lockdown = lockdown;
            this.maintenance = maintenance;
            this.update = update;
            this.staged = staged;
            this.players = players;
            this.worlds = Collections.unmodifiableList(new ArrayList<String>(worlds));
            this.now = now;
        }
    }

    private NativeDiagnostics() {}

    /** The facts as plain English for the dump, without who turned lockdown or maintenance on. */
    public static List<String> plain(Facts facts) {
        List<String> out = new ArrayList<String>();
        out.add("Allium: " + facts.version);
        out.add("Server: " + facts.server + ", Java " + facts.java + ", up " + NativePlayerInfo.formatDuration(facts.uptimeMillis));
        out.add("Storage: files");
        out.add("Working with: " + none(facts.hooks));
        out.add("Lockdown: " + (facts.lockdown == null ? "off" : "on for " + NativePlayerInfo.formatDuration(facts.now - facts.lockdown.since)));
        out.add("Maintenance: " + (facts.maintenance == null ? "off" : "on for " + NativePlayerInfo.formatDuration(facts.now - facts.maintenance.since)));
        out.add("Update: " + (facts.staged != null ? facts.staged + " is downloaded for the next restart"
                : facts.update != null ? facts.update + " is out" : "none known"));
        out.add("Players online: " + facts.players + "; worlds: " + String.join(", ", facts.worlds));
        return out;
    }

    static String none(List<String> values) {
        return values.isEmpty() ? "none" : String.join(", ", values);
    }

    /** A key naming a secret: one holding password, secret, apikey or privatekey, or whose last word is a secret word. */
    public static boolean secretKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT).trim();
        String joined = lower.replaceAll("[-_ ]", "");
        if (joined.contains("password") || joined.contains("secret") || joined.contains("apikey") || joined.contains("privatekey")) {
            return true;
        }
        String[] words = lower.split("[-_ ]+");
        return words.length > 0 && SECRET_WORDS.contains(words[words.length - 1]);
    }

    public static boolean secretValue(String value) {
        return SECRET_VALUE.matcher(value).find();
    }

    /** Whether a YAML value is worth hiding: not empty, true/false, {@code []}, {@code {}} or {@code ""}. */
    private static boolean meaningful(String value) {
        String bare = value.trim();
        int comment = bare.indexOf(" #");
        if (comment >= 0) bare = bare.substring(0, comment).trim();
        return !(bare.isEmpty() || bare.equals("[]") || bare.equals("{}") || bare.equals("''") || bare.equals("\"\"")
                || bare.equalsIgnoreCase("true") || bare.equalsIgnoreCase("false"));
    }

    /**
     * {@code lines} of a YAML file with secrets hidden. Comments that hold a secret value are
     * replaced too; list items under a secret key are hidden one by one.
     */
    public static List<String> redact(List<String> lines) {
        List<String> out = new ArrayList<String>(lines.size());
        int secretListIndent = -1;
        for (String line : lines) {
            String trimmed = line.trim();
            int indent = line.length() - line.replaceAll("^\\s+", "").length();
            if (trimmed.startsWith("#")) {
                out.add(secretValue(line) ? line.substring(0, indent) + "# " + HIDDEN : line);
                continue;
            }
            Matcher item = ITEM.matcher(line);
            if (item.matches() && !trimmed.isEmpty()) {
                boolean underSecret = secretListIndent >= 0 && indent >= secretListIndent;
                if ((underSecret || secretValue(item.group(2))) && meaningful(item.group(2))) {
                    out.add(item.group(1) + "- " + HIDDEN);
                } else {
                    out.add(line);
                }
                continue;
            }
            Matcher entry = ENTRY.matcher(line);
            if (entry.matches()) {
                String key = entry.group(3);
                String value = entry.group(5);
                if (!trimmed.isEmpty() && indent <= secretListIndent) secretListIndent = -1;
                if (value.trim().isEmpty() || value.trim().startsWith("#")) {
                    // A section or a list follows; a secret key hides each of its items.
                    if (secretKey(key)) secretListIndent = indent;
                    out.add(line);
                } else if (meaningful(value) && (secretKey(key) || secretValue(value))) {
                    out.add(line.substring(0, line.indexOf(':', entry.start(3) + key.length()) + 1) + " " + HIDDEN);
                } else {
                    out.add(line);
                }
                continue;
            }
            out.add(secretValue(line) ? line.substring(0, indent) + HIDDEN : line);
        }
        return out;
    }

    /** One configuration file with its secrets hidden, or why it could not be read. */
    public static String redactedFile(Path file) {
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            StringBuilder out = new StringBuilder();
            for (String line : redact(lines)) out.append(line).append('\n');
            return out.toString();
        } catch (IOException | RuntimeException unreadable) {
            return "(could not be read)\n";
        }
    }

    /** The configuration files to copy, relative to the data folder, in order. */
    public static List<String> configFiles(Path dataFolder) {
        List<String> files = new ArrayList<String>();
        if (Files.isRegularFile(dataFolder.resolve("config.yml"))) files.add("config.yml");
        Path modules = dataFolder.resolve(ConfigLayout.FOLDER);
        if (Files.isDirectory(modules)) {
            List<String> names = new ArrayList<String>();
            try (DirectoryStream<Path> list = Files.newDirectoryStream(modules, "*.yml")) {
                for (Path path : list) if (Files.isRegularFile(path)) names.add(ConfigLayout.FOLDER + "/" + path.getFileName());
            } catch (IOException ignored) {
                // the folder listing shows it
            }
            Collections.sort(names);
            files.addAll(names);
        }
        for (String module : ConfigLayout.files()) {
            String installed = ConfigLayout.installed(module);
            if (!installed.startsWith(ConfigLayout.FOLDER + "/") && !files.contains(installed)
                    && Files.isRegularFile(dataFolder.resolve(installed))) {
                files.add(installed);
            }
        }
        for (String name : ConfigLayout.SHARED_FEATURE_FILES) {
            Path file = ConfigLayout.featureFile(dataFolder, name);
            String relative = dataFolder.relativize(file).toString().replace('\\', '/');
            if (Files.isRegularFile(file) && !files.contains(relative)) files.add(relative);
        }
        return files;
    }

    /** The top of the data folder: each file with its size, each folder with how many entries it holds. */
    public static List<String> folderListing(Path dataFolder) {
        List<String> out = new ArrayList<String>();
        List<Path> entries = new ArrayList<Path>();
        try (DirectoryStream<Path> list = Files.newDirectoryStream(dataFolder)) {
            for (Path path : list) entries.add(path);
        } catch (IOException unreadable) {
            out.add("(could not list the folder)");
            return out;
        }
        Collections.sort(entries, (a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));
        for (Path path : entries) {
            String name = path.getFileName().toString();
            if (name.equals(FOLDER)) continue;
            try {
                if (Files.isDirectory(path)) {
                    int count = 0;
                    try (DirectoryStream<Path> inside = Files.newDirectoryStream(path)) {
                        for (Path ignored : inside) count++;
                    }
                    out.add(name + "/ (" + count + " entries)");
                } else {
                    out.add(name + " (" + Files.size(path) + " bytes)");
                }
            } catch (IOException unreadable) {
                out.add(name + " (could not be read)");
            }
        }
        return out;
    }
}
