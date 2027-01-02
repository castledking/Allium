package codes.castled.allium.console;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ConsoleColorsTest {

    // The console and file patterns as the servers ship them, cut to the parts that matter.
    private static final String PAPER_MODERN = """
            <TerminalConsole name="TerminalConsole"><PatternLayout>
              <LoggerNamePatternSelector defaultPattern="%highlightError{[%d{HH:mm:ss} %level]: [%logger] %msg%n%xEx{full}}"/>
            </PatternLayout></TerminalConsole>
            <RollingRandomAccessFile name="File"><PatternLayout>
              <LoggerNamePatternSelector defaultPattern="[%d{HH:mm:ss}] [%t/%level]: [%logger] %stripAnsi{%msg}%n%xEx{full}"/>
            </PatternLayout></RollingRandomAccessFile>""";
    private static final String PAPER_PEARL = """
            <Queue name="ServerGuiConsole"><PatternLayout pattern="%msg{nolookups}%n" /></Queue>
            <PearlConsole name="TerminalConsole"><PatternLayout>
              <PearlLoggerNamePatternSelector defaultPattern="%pearlHighlight{[%d{HH:mm:ss} %level]: [%logger] %msg%n%xEx{full}}"/>
            </PatternLayout></PearlConsole>
            <RollingRandomAccessFile name="File"><PatternLayout>
              <PearlLoggerNamePatternSelector defaultPattern="[%d{HH:mm:ss}] [%t/%level]: [%logger] %pearlStripAnsi{%msg}%n%xEx{full}"/>
            </PatternLayout></RollingRandomAccessFile>""";
    private static final String PAPER_1_12 = """
            <TerminalConsole name="TerminalConsole"><PatternLayout>
              <LoggerNamePatternSelector defaultPattern="%highlightError{[%d{HH:mm:ss} %level]: [%logger] %minecraftFormatting{%msg}%n%xEx}"/>
            </PatternLayout></TerminalConsole>
            <RollingRandomAccessFile name="File"><PatternLayout>
              <LoggerNamePatternSelector defaultPattern="[%d{HH:mm:ss}] [%t/%level]: [%logger] %minecraftFormatting{%msg}{strip}%n"/>
            </PatternLayout></RollingRandomAccessFile>""";
    private static final String SPIGOT = """
            <Console name="SysOut" target="SYSTEM_OUT"><PatternLayout pattern="[%d{HH:mm:ss}] [%t/%level]: %msg%n" /></Console>
            <Queue name="TerminalConsole"><PatternLayout pattern="[%d{HH:mm:ss} %level]: %msg%n" /></Queue>
            <RollingRandomAccessFile name="File"><PatternLayout pattern="[%d{HH:mm:ss}] [%t/%level]: %msg%n" /></RollingRandomAccessFile>""";

    @Test
    void colourGoesOnlyWhereTheConsoleShowsItAndTheFileDropsIt() {
        assertEquals(ConsoleColors.Mode.ANSI, ConsoleColors.detect(PAPER_MODERN, true));
        assertEquals(ConsoleColors.Mode.NONE, ConsoleColors.detect(PAPER_MODERN, false), "piped or dumb console");
        assertEquals(ConsoleColors.Mode.SECTION_CODES, ConsoleColors.detect(PAPER_1_12, false), "converted or stripped by the server");
        assertEquals(ConsoleColors.Mode.SECTION_CODES, ConsoleColors.detect(PAPER_1_12, true));
        assertEquals(ConsoleColors.Mode.NONE, ConsoleColors.detect(SPIGOT, true), "Spigot would print the codes and log them");
        assertEquals(ConsoleColors.Mode.NONE, ConsoleColors.detect(null, true));
    }

    @Test
    void pearlRequiresAnAnsiTerminalAndAFileThatStripsColour() {
        assertEquals(ConsoleColors.Mode.ANSI, ConsoleColors.detect(PAPER_PEARL, true));
        assertEquals(ConsoleColors.Mode.NONE, ConsoleColors.detect(PAPER_PEARL, false));
        String plainFile = PAPER_PEARL.replace("%pearlStripAnsi{%msg}", "%msg");
        assertEquals(ConsoleColors.Mode.NONE, ConsoleColors.detect(plainFile, true));
        assertEquals(ConsoleColors.Mode.NONE, ConsoleColors.detect(plainFile.replace("%msg{nolookups}", "%pearlStripAnsi{%msg}"), true),
                "stripping the GUI output does not keep the log file clean");
        assertEquals(ConsoleColors.Mode.NONE, ConsoleColors.detect(PAPER_PEARL.replace("</RollingRandomAccessFile>",
                "<PatternMatch key=\"Minecraft\" pattern=\"%msg%n\"/></RollingRandomAccessFile>"), true),
                "the unprefixed logger must strip colour too");
        assertEquals(ConsoleColors.Mode.NONE, ConsoleColors.detect(PAPER_PEARL.replace(" %msg%n", " %level%n"), true),
                "the GUI and file patterns do not tell us what the terminal prints");
        assertEquals(ConsoleColors.Mode.NONE, ConsoleColors.detect(PAPER_PEARL.replace(" %msg%n", " %pearlStripAnsi{%msg}%n"), true));
    }

    @Test
    void linesAreColouredByWhatTheySay() {
        var codes = ConsoleColors.Mode.SECTION_CODES;
        assertEquals("§8[§bDEBUG§8] §7Inserted missing key: chat.inventory§r",
                ConsoleColors.render(Level.INFO, "[DEBUG] Inserted missing key: chat.inventory", codes));
        assertEquals("§8[§bDEBUG hide§8] §7Refused /fly for Steve: a hide group rule does not allow it.§r",
                ConsoleColors.render(Level.INFO, "[DEBUG hide] Refused /fly for Steve: a hide group rule does not allow it.", codes), "a typed debug line");
        assertEquals("§8Module [§achat§8] enabled.§r", ConsoleColors.render(Level.INFO, "Module [chat] enabled.", codes));
        assertEquals("§8Module [§7chat§8] disabled.§r", ConsoleColors.render(Level.INFO, "Module [chat] disabled.", codes));
        assertEquals("§8Nexo is not installed; provider 'nexo' is ABSENT (optional).§r",
                ConsoleColors.render(Level.INFO, "Nexo is not installed; provider 'nexo' is ABSENT (optional).", codes));
        assertEquals("§dStarting Allium...§r", ConsoleColors.render(Level.INFO, "Starting Allium...", codes));
        assertEquals("§dAllium API 1.11.0 ready§7; addons: none.§r", ConsoleColors.render(Level.INFO, "Allium API 1.11.0 ready; addons: none.", codes));
        assertEquals("§dAllium v1.0.5 enabled§7.§r", ConsoleColors.render(Level.INFO, "Allium v1.0.5 enabled.", codes));
        assertEquals("§dAllium v1.0.5 enabled§7 in 1.12.2-1.19.4 compatibility mode.§r",
                ConsoleColors.render(Level.INFO, "Allium v1.0.5 enabled in 1.12.2-1.19.4 compatibility mode.", codes));
        assertEquals("§aPrivate messaging enabled§7: /msg, /reply.§r", ConsoleColors.render(Level.INFO, "Private messaging enabled: /msg, /reply.", codes));
        assertEquals("§aLoaded§7 locale: en_US§r", ConsoleColors.render(Level.INFO, "Loaded locale: en_US", codes));
        assertEquals("§aConfiguration reloaded§7.§r", ConsoleColors.render(Level.INFO, "Configuration reloaded.", codes));
        assertEquals("§8[§bModGuard§8] §aWatcher started§7 with 50 rules.§r",
                ConsoleColors.render(Level.INFO, "[ModGuard] Watcher started with 50 rules.", codes));
        assertEquals("§7[§dAllium§7]§r §8Module [§akits§8] enabled.§r", ConsoleColors.render(Level.INFO, "[Allium] Module [kits] enabled.", codes),
                "the plugin tag is &7[&dAllium&7]");
        assertEquals("§7[§dAllium§7]§r Mail could not be loaded from disk§r",
                ConsoleColors.render(Level.INFO, "[Allium] Mail could not be loaded from disk", codes), "the tag is coloured even when the rest is not");
        assertEquals("\u001b[37m[\u001b[95mAllium\u001b[37m]\u001b[0m \u001b[90mModule [\u001b[92mchat\u001b[90m] enabled.\u001b[0m",
                ConsoleColors.render(Level.INFO, "[Allium] Module [chat] enabled.", ConsoleColors.Mode.ANSI));
        assertEquals("\u001b[92mDatabase connected\u001b[37m (SQLITE).\u001b[0m",
                ConsoleColors.render(Level.INFO, "Database connected (SQLITE).", ConsoleColors.Mode.ANSI));
    }

    @Test
    void someLinesAreLeftAlone() {
        var codes = ConsoleColors.Mode.SECTION_CODES;
        for (String line : List.of("Mail could not be loaded from disk", "The pack is not enabled here", "No Discord staff feeds are set up.",
                "§aAlready coloured enabled", "two\nlines enabled")) {
            assertEquals(line, ConsoleColors.render(Level.INFO, line, codes), line);
        }
        assertEquals("Module [chat] enabled.", ConsoleColors.render(Level.WARNING, "Module [chat] enabled.", codes), "the server colours warnings");
        assertEquals("Module [chat] enabled.", ConsoleColors.render(Level.INFO, "Module [chat] enabled.", ConsoleColors.Mode.NONE));
    }

    @Test
    void theFilterColoursInfoLinesWhileTheSettingIsOnAndKeepsAnEarlierFilter() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        List<String> seen = new ArrayList<>();
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { seen.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        });
        logger.setFilter(record -> !record.getMessage().contains("secret"));
        AtomicBoolean on = new AtomicBoolean(true);
        ConsoleColors.install(logger, ConsoleColors.Mode.SECTION_CODES, on::get, "Allium", null);

        logger.info("Module [chat] enabled.");
        logger.info("a secret line");
        logger.warning("Module [chat] enabled.");
        on.set(false);
        logger.info("Module [chat] enabled.");

        assertEquals(List.of("§8Module [§achat§8] enabled.§r", "Module [chat] enabled.", "Module [chat] enabled."), seen);
    }

    @Test
    void whereTheServerPrintsTheTagItselfTheLineGoesThroughTheUntaggedLoggerWithAColouredTag() {
        Logger plugin = Logger.getAnonymousLogger(), plain = Logger.getAnonymousLogger();
        List<String> fromPlugin = capture(plugin), fromPlain = capture(plain);
        ConsoleColors.install(plugin, ConsoleColors.Mode.ANSI, () -> true, "Allium", plain);

        plugin.info("Module [chat] enabled.");
        plugin.warning("Database is not reachable");
        plugin.log(Level.INFO, "Loaded {0} kits", 3);
        plugin.info("[Allium] Already tagged by the server");

        assertEquals(List.of("\u001b[37m[\u001b[95mAllium\u001b[37m]\u001b[0m \u001b[90mModule [\u001b[92mchat\u001b[90m] enabled.\u001b[0m"), fromPlain,
                "only the plain line, written once");
        assertEquals(List.of("Database is not reachable", "\u001b[92mLoaded\u001b[37m {0} kits\u001b[0m",
                "\u001b[37m[\u001b[95mAllium\u001b[37m]\u001b[0m Already tagged by the server\u001b[0m"), fromPlugin,
                "warnings stay as they are, a line with parameters keeps the server's tag, and a line that carries the tag is coloured in place");
    }

    private static List<String> capture(Logger logger) {
        logger.setUseParentHandlers(false);
        List<String> seen = new ArrayList<>();
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { seen.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        });
        return seen;
    }

    @Test
    void nothingIsInstalledWhereTheConsoleHasNoColour() {
        Logger logger = Logger.getAnonymousLogger();
        ConsoleColors.install(logger, ConsoleColors.Mode.NONE, () -> true, "Allium", Logger.getAnonymousLogger());
        assertNull(logger.getFilter());
    }
}
