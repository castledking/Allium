package codes.castled.allium.command;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code /allium debug [type] [on|off]} (and {@code /core debug}) lists the debug types, or turns one on or
 * off in config.yml and reloads.
 */
class AlliumDebugCommandTest {

    @TempDir
    Path dataFolder;

    private PluginStart plugin;
    private MessageManager messages;
    private CommandSender sender;
    private final YamlConfiguration live = new YamlConfiguration();
    private final AtomicInteger reloads = new AtomicInteger();
    private Path configFile;

    @BeforeEach
    void setUp() throws Exception {
        configFile = dataFolder.resolve("config.yml");
        Files.writeString(configFile, """
                # General settings
                settings:
                  # Extra console lines for troubleshooting.
                  debug: false
                  locale: en_US
                """, StandardCharsets.UTF_8);
        live.load(configFile.toFile());
        plugin = mock(PluginStart.class);
        messages = mock(MessageManager.class);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getConfig()).thenReturn(live);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        // A reload reads config.yml again, as PluginStart's does.
        when(plugin.reloadConfiguration(isNull(), any())).thenAnswer(call -> {
            reloads.incrementAndGet();
            live.load(configFile.toFile());
            return true;
        });
        sender = mock(CommandSender.class);
        when(sender.hasPermission("allium.debug")).thenReturn(true);
    }

    private void run(String... args) {
        new AlliumCommand(plugin).execute(new BukkitCommandContext(plugin, CoreCommandSpecs.ALLIUM, sender, "core", args));
    }

    @Test
    void foliaReloadMovesFromTheSenderToGlobalAndBackForTheResult() {
        var scheduler = mock(TaskScheduler.class);
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(sender.hasPermission("allium.reload")).thenReturn(true);
        when(plugin.reloadConfiguration(eq("chat"), any())).thenReturn(true);
        var global = ArgumentCaptor.forClass(Runnable.class);
        var reply = ArgumentCaptor.forClass(Runnable.class);
        String key = CoreCommandSpecs.ALLIUM.messageKeys().outcomeKey("reloaded");
        try (var threads = mockStatic(BukkitServerThread.class)) {
            threads.when(BukkitServerThread::isFolia).thenReturn(true);
            run("reload", "chat");
            verify(scheduler).runOnServer(global.capture());
            verify(plugin, never()).reloadConfiguration(eq("chat"), any());

            when(scheduler.isServerThread()).thenReturn(true);
            global.getValue().run();
            verify(plugin).reloadConfiguration(eq("chat"), any());
            threads.verify(() -> BukkitServerThread.onOwner(eq(plugin), eq(scheduler), eq(sender), reply.capture()));
            verify(messages, never()).sendByKey(sender, key);
            reply.getValue().run();
            verify(messages).sendByKey(sender, key);
        }
    }

    @Test
    void withoutAnArgumentItListsTheTypesAndChangesNothing() throws Exception {
        String before = Files.readString(configFile);
        run("debug");
        assertEquals(before, Files.readString(configFile));
        assertEquals(0, reloads.get());
        verify(messages).sendInteractive(eq(sender), eq(Messages.DEBUG_STATUS), eq("{types}"), any());
        for (String type : AlliumLogger.DEBUG_TYPES) {
            verify(messages).resolve(eq(Messages.DEBUG_TYPE_OFF), eq("{type}"), eq(type));
        }
    }

    @Test
    void aTypeAloneFlipsItAndReloads() throws Exception {
        run("debug", "general");
        assertTrue(live.getBoolean("settings.debug"), "the reloaded config has debug on");
        assertEquals(1, reloads.get());
        verify(messages).sendByKey(eq(sender), eq("core.debug-on"), eq("{type}"), eq("general"));
        String saved = Files.readString(configFile);
        assertTrue(saved.contains("debug: true"), saved);
        assertTrue(saved.contains("# Extra console lines for troubleshooting."), "comments survive: " + saved);

        run("debug", "general");
        assertFalse(live.getBoolean("settings.debug"));
        verify(messages).sendByKey(eq(sender), eq("core.debug-off"), eq("{type}"), eq("general"));
    }

    @Test
    void onAndOffAloneSetTheGeneralTypeWhateverItWas() throws Exception {
        run("debug", "off");
        assertFalse(live.getBoolean("settings.debug"));
        run("debug", "ON");
        run("debug", "on");
        assertTrue(YamlConfiguration.loadConfiguration(configFile.toFile()).getBoolean("settings.debug"));
        assertEquals(3, reloads.get());
        assertEquals(List.of(), live.getStringList("settings.debug-types"), "no other type was touched");
    }

    @Test
    void eachTypeIsSetOnItsOwn() throws Exception {
        run("debug", "hide");
        run("debug", "chat", "on");
        run("debug", "Modguard", "ON");
        assertEquals(List.of("hide", "chat", "modguard"), live.getStringList("settings.debug-types"));
        run("debug", "hide", "off");
        run("debug", "hide", "off");
        assertEquals(List.of("chat", "modguard"), live.getStringList("settings.debug-types"));
        assertFalse(live.getBoolean("settings.debug"), "general stays off");
        assertTrue(AlliumLogger.debugging(live, "chat"));
        assertFalse(AlliumLogger.debugging(live, "hide"));
        verify(messages).sendByKey(eq(sender), eq("core.debug-on"), eq("{type}"), eq("modguard"));
    }

    @Test
    void allTurnsEveryTypeOnUntilAllAreOnThenOff() throws Exception {
        run("debug", "chat", "on");
        run("debug", "all");
        assertTrue(live.getBoolean("settings.debug"));
        assertEquals(List.of("chat", "hide", "modguard", "channel", "discord", "filter"), live.getStringList("settings.debug-types"));
        run("debug", "all");
        assertFalse(live.getBoolean("settings.debug"));
        assertEquals(List.of(), live.getStringList("settings.debug-types"));
        run("debug", "all", "on");
        assertTrue(AlliumLogger.DEBUG_TYPES.stream().allMatch(type -> AlliumLogger.debugging(live, type)));
    }

    @Test
    void aBadArgumentOrMissingPermissionChangesNothing() throws Exception {
        String before = Files.readString(configFile);
        run("debug", "maybe");
        run("debug", "hide", "maybe");
        run("debug", "hide", "on", "now");
        run("debug", "on", "off");
        when(sender.hasPermission("allium.debug")).thenReturn(false);
        run("debug", "on");
        assertEquals(before, Files.readString(configFile));
        assertEquals(0, reloads.get());
        verify(messages).sendByKey(eq(sender), eq(CoreCommandSpecs.ALLIUM.messageKeys().noPermissionKey()), eq("{cmd}"), eq("allium debug"));
    }

    @Test
    void aConfigThatDoesNotParseIsNotOverwritten() throws Exception {
        Files.writeString(configFile, "settings:\n  debug: [unclosed\n", StandardCharsets.UTF_8);
        String before = Files.readString(configFile);
        run("debug", "on");
        assertEquals(before, Files.readString(configFile));
        assertEquals(0, reloads.get());
        verify(messages).sendByKey(eq(sender), eq("core.reload-failed"));
        verify(messages, never()).sendByKey(eq(sender), eq("core.debug-on"), any());
    }

    @Test
    void theDebugNodeIsInTheSpecWithOnAndOff() {
        var node = CoreCommandSpecs.ALLIUM.children().stream().filter(n -> n.name().equals("debug")).findFirst().orElseThrow();
        assertEquals("allium.debug", node.permissionNode());
        assertEquals("/allium debug [type] [on|off]", node.usage());
        assertEquals("core.debug-on", CoreCommandSpecs.ALLIUM.messageKeys().outcomeKey("debug-on"));
        assertEquals("core.debug-off", CoreCommandSpecs.ALLIUM.messageKeys().outcomeKey("debug-off"));
        // MessageManager.sendByKey drops a key Messages does not know, so each outcome needs an entry.
        for (String outcome : java.util.List.of("debug-on", "debug-off")) {
            assertNotNull(codes.castled.allium.message.Messages.fromKey(CoreCommandSpecs.ALLIUM.messageKeys().outcomeKey(outcome)), outcome);
        }
    }
}
