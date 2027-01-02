package codes.castled.allium.console;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.logging.Filter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Colours Allium's own INFO lines in the server console: debug lines dimmed with a {@code [DEBUG]}
 * tag, "X enabled"-style headlines in green with their details in grey, routine module lines and
 * optional-integration notices dimmed, and Allium's start and ready lines in its own colour.
 * Warnings and errors are left to the server, which already highlights them.
 *
 * <p>Colour is added only where the console shows it and the log file drops it: a console whose
 * pattern runs messages through {@code %minecraftFormatting} (Paper 1.12.2 and other older Paper)
 * gets section codes, and one that prints {@code %msg} as is while the file applies
 * {@code %stripAnsi} or {@code %pearlStripAnsi} gets ANSI escapes only on a terminal that supports them.
 * Anything else, such as Spigot, stays plain.</p>
 */
public final class ConsoleColors {

    /** How colour reaches the console, if at all. */
    public enum Mode { NONE, SECTION_CODES, ANSI }

    enum Role { DIM, MUTED, GOOD, ACCENT, BRAND }

    private static final char SECTION = '§';
    private static final char ESC = '\u001b';
    private static final Pattern FILE_APPENDER = Pattern.compile("<((?:Rolling)?(?:RandomAccess)?File)\\b[^>]*>(.*?)</\\1>", Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("^\\[([A-Za-z][A-Za-z0-9 _-]{0,23})] (.+)$", Pattern.DOTALL);
    private static final Pattern MODULE = Pattern.compile("^Module \\[([A-Za-z0-9_-]+)] (enabled|disabled)\\.$");
    private static final Pattern BRAND = Pattern.compile("^(Starting Allium\\.*|Allium API \\S+ ready|Allium \\S+ (?:enabled|disabled))(.*)$", Pattern.DOTALL);
    private static final Pattern HEADLINE = Pattern.compile(
            "^(.{0,80}?\\b(?:enabled|connected|ready|loaded|reloaded|registered|started|created|installed|restored|imported))\\b(.*)$",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern NEGATED = Pattern.compile("\\b(?:not|no|never|without|failed|cannot|could not|unable)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern OPTIONAL = Pattern.compile("(?:is not installed|\\(optional\\)\\.?$)");

    private ConsoleColors() {
    }

    /**
     * Colours every INFO line {@code logger} writes from now on, while {@code enabled} says so, with
     * {@code [name]} in front as {@code &7[&d<name>&7]}. Where the server prints that tag itself from
     * the logger's name (modern Paper), the line is written through {@code plain}, a logger the server
     * prints without a tag, so the tag can be coloured. Does nothing when this server's console
     * cannot show colour.
     */
    public static void install(Logger logger, ClassLoader serverLoader, BooleanSupplier enabled, String name, Logger plain) {
        String config = log4jConfiguration(serverLoader);
        install(logger, detect(config, ansiSupported(serverLoader, config)), enabled, name, plain);
    }

    static void install(Logger logger, Mode mode, BooleanSupplier enabled, String name, Logger plain) {
        if (mode == Mode.NONE || logger == null) return;
        final Filter previous = logger.getFilter();
        final ThreadLocal<Boolean> busy = new ThreadLocal<Boolean>();
        final String tag = "[" + name + "] ";
        logger.setFilter(record -> {
            if (previous != null && !previous.isLoggable(record)) return false;
            if (busy.get() != null) return true;
            busy.set(Boolean.TRUE);
            try {
                String message = record.getMessage();
                if (!enabled.getAsBoolean() || !colourable(record.getLevel(), message)) return true;
                if (message.startsWith(tag) || plain == null || plain == logger
                        || (record.getParameters() != null && record.getParameters().length > 0)) {
                    String coloured = render(record.getLevel(), message, mode, name);
                    if (!coloured.equals(message)) record.setMessage(coloured);
                    return true;
                }
                LogRecord line = new LogRecord(record.getLevel(), render(record.getLevel(), tag + message, mode, name));
                line.setLoggerName(plain.getName());
                line.setMillis(record.getMillis());
                line.setThrown(record.getThrown());
                line.setSourceClassName(record.getSourceClassName());
                line.setSourceMethodName(record.getSourceMethodName());
                plain.log(line);
                return false;
            } catch (RuntimeException ignored) {
                // A line is never lost to its colour.
                return true;
            } finally {
                busy.remove();
            }
        });
    }

    /** The console mode for this log4j configuration text and terminal. */
    static Mode detect(String log4jConfiguration, boolean ansiSupported) {
        if (log4jConfiguration == null) return Mode.NONE;
        boolean pearl = usesPearl(log4jConfiguration);
        String console = appender(log4jConfiguration, pearl ? "PearlConsole" : "TerminalConsole");
        if (console.contains("minecraftFormatting{%msg}")) return Mode.SECTION_CODES;
        if (!ansiSupported || !console.contains("%msg")) return Mode.NONE;
        String strip = pearl ? "%pearlStripAnsi{%msg}" : "%stripAnsi{%msg}";
        if (console.contains(strip)) return Mode.NONE;
        // A GUI or queue can also strip ANSI. Check the file layouts themselves, including
        // the unprefixed logger used for Allium's coloured tag.
        Matcher files = FILE_APPENDER.matcher(log4jConfiguration);
        boolean stripsMessages = false;
        while (files.find()) {
            String layout = files.group(2);
            if (layout.replace(strip, "").contains("%msg")) return Mode.NONE;
            if (layout.contains(strip)) stripsMessages = true;
        }
        return stripsMessages ? Mode.ANSI : Mode.NONE;
    }

    private static boolean usesPearl(String xml) {
        return xml != null && xml.contains("<PearlConsole");
    }

    private static String appender(String xml, String name) {
        int start = xml.indexOf("<" + name);
        if (start < 0) return "";
        int end = xml.indexOf("</" + name + ">", start);
        return end < 0 ? "" : xml.substring(start, end);
    }

    /** Lines that get colour: INFO, one line, not coloured already. */
    static boolean colourable(Level level, String line) {
        return line != null && level != null && level.intValue() == Level.INFO.intValue()
                && line.indexOf(SECTION) < 0 && line.indexOf(ESC) < 0 && line.indexOf('\n') < 0;
    }

    /** {@code line} with colour for {@code mode}, or unchanged: not INFO, already coloured, or nothing to colour. */
    public static String render(Level level, String line, Mode mode) {
        return render(level, line, mode, "Allium");
    }

    /** As {@link #render(Level, String, Mode)}, with a leading {@code [name]} tag as {@code &7[&d<name>&7]}. */
    static String render(Level level, String line, Mode mode, String name) {
        if (mode == Mode.NONE || !colourable(level, line)) return line;
        String tag = "[" + name + "] ";
        List<Object> parts = new ArrayList<Object>();
        String body = line;
        if (name != null && body.startsWith(tag)) {
            span(parts, Role.MUTED, "[");
            span(parts, Role.BRAND, name);
            span(parts, Role.MUTED, "]");
            parts.add(" ");
            body = body.substring(tag.length());
        }
        int before = parts.size();
        colour(body, parts);
        if (parts.size() == 1 && parts.get(0) instanceof String) return line;
        if (before > 0 && parts.size() == before + 1 && parts.get(before) instanceof String) {
            // Only the tag has colour; the rest stays as the console shows it.
            parts.set(before - 1, " " + parts.get(before));
            parts.remove(before);
        }
        return encode(parts, mode);
    }

    private static void colour(String body, List<Object> out) {
        Matcher tag = TAG.matcher(body);
        if (tag.matches() && !tag.group(1).equals("Allium")) {
            boolean debug = tag.group(1).equals("DEBUG") || tag.group(1).startsWith("DEBUG ");
            span(out, Role.DIM, "[");
            span(out, Role.ACCENT, tag.group(1));
            span(out, Role.DIM, "] ");
            if (debug) span(out, Role.MUTED, tag.group(2));
            else colour(tag.group(2), out);
            return;
        }
        Matcher module = MODULE.matcher(body);
        if (module.matches()) {
            span(out, Role.DIM, "Module [");
            span(out, module.group(2).equals("enabled") ? Role.GOOD : Role.MUTED, module.group(1));
            span(out, Role.DIM, "] " + module.group(2) + ".");
            return;
        }
        if (OPTIONAL.matcher(body).find()) {
            span(out, Role.DIM, body);
            return;
        }
        Matcher brand = BRAND.matcher(body);
        if (brand.matches()) {
            span(out, Role.BRAND, brand.group(1));
            if (!brand.group(2).isEmpty()) span(out, Role.MUTED, brand.group(2));
            return;
        }
        Matcher headline = HEADLINE.matcher(body);
        if (headline.matches() && !NEGATED.matcher(headline.group(1)).find()) {
            span(out, Role.GOOD, headline.group(1));
            if (!headline.group(2).isEmpty()) span(out, Role.MUTED, headline.group(2));
            return;
        }
        out.add(body);
    }

    private static void span(List<Object> out, Role role, String text) {
        if (!text.isEmpty()) out.add(new Object[]{role, text});
    }

    private static String encode(List<Object> parts, Mode mode) {
        StringBuilder line = new StringBuilder();
        for (Object part : parts) {
            if (part instanceof String) {
                line.append(reset(mode)).append((String) part);
                continue;
            }
            Object[] span = (Object[]) part;
            line.append(code((Role) span[0], mode)).append((String) span[1]);
        }
        return line.append(reset(mode)).toString();
    }

    private static String code(Role role, Mode mode) {
        if (mode == Mode.SECTION_CODES) {
            switch (role) {
                case DIM: return SECTION + "8";
                case MUTED: return SECTION + "7";
                case GOOD: return SECTION + "a";
                case ACCENT: return SECTION + "b";
                default: return SECTION + "d";
            }
        }
        switch (role) {
            case DIM: return ESC + "[90m";
            case MUTED: return ESC + "[37m";
            case GOOD: return ESC + "[92m";
            case ACCENT: return ESC + "[96m";
            default: return ESC + "[95m";
        }
    }

    private static String reset(Mode mode) {
        return mode == Mode.SECTION_CODES ? SECTION + "r" : ESC + "[0m";
    }

    /** Ask the active console so its own colour level and terminal overrides are respected. */
    private static boolean ansiSupported(ClassLoader serverLoader, String config) {
        try {
            if (usesPearl(config)) {
                // Paper 26.4+ uses Pearl instead of TerminalConsoleAppender.
                Class<?> colors = Class.forName("io.papermc.pearl.console.ConsoleColorLevel", false, serverLoader);
                Object level = colors.getMethod("get").invoke(null);
                return level instanceof Enum<?> && !"NONE".equals(((Enum<?>) level).name());
            }
            Class<?> appender = Class.forName("net.minecrell.terminalconsole.TerminalConsoleAppender", false, serverLoader);
            return Boolean.TRUE.equals(appender.getMethod("isAnsiSupported").invoke(null));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return false;
        }
    }

    /** The log4j configuration in use: {@code -Dlog4j.configurationFile}, else the server's bundled log4j2.xml. */
    static String log4jConfiguration(ClassLoader serverLoader) {
        String configured = System.getProperty("log4j.configurationFile", System.getProperty("log4j2.configurationFile"));
        if (configured != null && !configured.trim().isEmpty()) {
            for (String one : configured.split(",")) {
                String text = read(one.trim(), serverLoader);
                if (text != null) return text;
            }
            return null;
        }
        return read("log4j2.xml", serverLoader);
    }

    private static String read(String location, ClassLoader loader) {
        try {
            File file = new File(location);
            if (file.isFile()) return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            URL url = loader == null ? null : loader.getResource(location);
            if (url == null && location.toLowerCase(Locale.ROOT).contains(":")) url = new URL(location);
            if (url == null) return null;
            try (InputStream in = url.openStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) bytes.write(buffer, 0, n);
                return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }
}
