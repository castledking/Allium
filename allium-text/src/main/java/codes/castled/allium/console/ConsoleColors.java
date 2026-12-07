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
 * {@code %stripAnsi} (modern Paper) gets ANSI escapes, but only on a terminal that supports them.
 * Anything else, such as Spigot, stays plain.</p>
 */
public final class ConsoleColors {

    /** How colour reaches the console, if at all. */
    public enum Mode { NONE, SECTION_CODES, ANSI }

    enum Role { DIM, MUTED, GOOD, ACCENT, BRAND }

    private static final char SECTION = '§';
    private static final char ESC = '\u001b';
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
     * Colours every INFO line {@code logger} writes from now on, while {@code enabled} says so.
     * Does nothing when this server's console cannot show colour.
     */
    public static void install(Logger logger, ClassLoader serverLoader, BooleanSupplier enabled) {
        install(logger, detect(log4jConfiguration(serverLoader), ansiSupported(serverLoader)), enabled);
    }

    static void install(Logger logger, Mode mode, BooleanSupplier enabled) {
        if (mode == Mode.NONE || logger == null) return;
        final Filter previous = logger.getFilter();
        final ThreadLocal<Boolean> busy = new ThreadLocal<Boolean>();
        logger.setFilter(record -> {
            if (previous != null && !previous.isLoggable(record)) return false;
            if (busy.get() != null) return true;
            busy.set(Boolean.TRUE);
            try {
                if (enabled.getAsBoolean()) {
                    String message = record.getMessage();
                    String coloured = render(record.getLevel(), message, mode);
                    if (coloured != null && !coloured.equals(message)) record.setMessage(coloured);
                }
            } catch (RuntimeException ignored) {
                // A line is never lost to its colour.
            } finally {
                busy.remove();
            }
            return true;
        });
    }

    /** The console mode for this log4j configuration text and terminal. */
    static Mode detect(String log4jConfiguration, boolean ansiSupported) {
        if (log4jConfiguration == null) return Mode.NONE;
        String console = consoleSection(log4jConfiguration);
        if (console.contains("minecraftFormatting{%msg}")) return Mode.SECTION_CODES;
        if (ansiSupported && log4jConfiguration.contains("stripAnsi{%msg}") && console.contains("%msg")) return Mode.ANSI;
        return Mode.NONE;
    }

    /** The {@code TerminalConsole} appender's part of the configuration, or all of it when there is no such part. */
    private static String consoleSection(String xml) {
        int start = xml.indexOf("<TerminalConsole");
        if (start < 0) return xml;
        int end = xml.indexOf("</TerminalConsole>", start);
        return end < 0 ? xml.substring(start) : xml.substring(start, end);
    }

    /** {@code line} with colour for {@code mode}, or unchanged: not INFO, already coloured, or nothing to colour. */
    public static String render(Level level, String line, Mode mode) {
        if (line == null || mode == Mode.NONE || level == null || level.intValue() != Level.INFO.intValue()) return line;
        if (line.indexOf(SECTION) >= 0 || line.indexOf(ESC) >= 0 || line.indexOf('\n') >= 0) return line;
        String prefix = "";
        String body = line;
        if (body.startsWith("[Allium] ")) {
            prefix = "[Allium] ";
            body = body.substring(prefix.length());
        }
        List<Object> parts = new ArrayList<Object>();
        colour(body, parts);
        if (parts.size() == 1 && parts.get(0) instanceof String) return line;
        return prefix + encode(parts, mode);
    }

    private static void colour(String body, List<Object> out) {
        Matcher tag = TAG.matcher(body);
        if (tag.matches() && !tag.group(1).equals("Allium")) {
            boolean debug = tag.group(1).equals("DEBUG");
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

    /** True when the server's TerminalConsoleAppender reports an ANSI terminal. */
    static boolean ansiSupported(ClassLoader serverLoader) {
        try {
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
