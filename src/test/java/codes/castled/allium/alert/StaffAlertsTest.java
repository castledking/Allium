package codes.castled.allium.alert;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.AlliumCommand;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.spec.CommandCompletionContext;
import codes.castled.allium.message.LanguageManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BoundedPools;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.ServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.text.FormattedText;
import codes.castled.allium.text.TextSender;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.Server;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StaffAlertsTest {
    @TempDir Path folder;
    final PluginStart plugin = mock(PluginStart.class);
    final TaskScheduler scheduler = mock(TaskScheduler.class);
    final Server server = mock(Server.class);
    final ArrayDeque<Runnable> global = new ArrayDeque<>();
    final AlliumCommand command = new AlliumCommand(plugin);
    StaffAlerts alerts;

    @BeforeEach
    void setup() {
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        when(plugin.getServer()).thenReturn(server);
        LanguageManager language = mock(LanguageManager.class);
        when(language.get(any(Messages.class))).thenAnswer(call -> call.<Messages>getArgument(0).getDefault());
        when(plugin.getMessageManager()).thenReturn(new MessageManager(plugin, language));
        when(scheduler.boundedPool(anyString(), eq(1), eq(1))).thenReturn(BoundedPools.create("Alerts", 1, 1));
        when(scheduler.runOnServer(any())).thenAnswer(call -> {
            global.add(call.getArgument(0));
            return mock(TaskHandle.class);
        });
        alerts = new StaffAlerts(plugin);
        when(plugin.getStaffAlerts()).thenReturn(alerts);
    }

    @AfterEach
    void close() {
        alerts.close();
    }

    private void run(CommandSender sender, String... args) {
        command.execute(new BukkitCommandContext(plugin, command.spec(), sender, "core", args));
    }

    @Test
    void pagedHistoryAndCompletionsAreRestrictedAndNewestFirst() {
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        when(console.hasPermission(StaffAlerts.PERMISSION)).thenReturn(true);
        run(console, "alerts");
        verify(console).sendMessage(contains("No staff alerts"));
        for (int i = 1; i <= 10; i++) alerts.post("ServerManager", "Notice " + i, () -> true);
        assertEquals(1, global.size());
        assertEquals(List.of("1", "2"), command.customCompletions(console, "core", new String[]{"alerts", ""}).orElseThrow());
        run(console, "alerts", "2");
        verify(console).sendMessage(contains("Page"));
        verify(console).sendMessage(endsWith("[ServerManager] Notice 2"));
        verify(console).sendMessage(endsWith("[ServerManager] Notice 1"));
        verify(console, never()).sendMessage(contains("Notice 3"));
        run(console, "alerts", "2147483647");
        verify(console).sendMessage(contains("Choose a page"));
        run(console, "alerts");
        verify(console).sendMessage(endsWith("[ServerManager] Notice 10"));
        verify(console).sendMessage(endsWith("[ServerManager] Notice 3"));
    }

    @Test
    void noHistoryOrPageHintsForUnrelatedStaffOrCommandBlocks() {
        CommandCompletionContext completion = mock(CommandCompletionContext.class);
        assertEquals(List.of(), command.spec().complete(completion, new String[]{"alert"}));
        when(completion.hasPermission(StaffAlerts.PERMISSION)).thenReturn(true);
        assertEquals(List.of("alerts"), command.spec().complete(completion, new String[]{"alert"}));
        alerts.post("Private", "Hidden text", () -> true);
        Player viewer = mock(Player.class);
        when(viewer.hasPermission("allium.alerts")).thenReturn(true);
        BlockCommandSender block = mock(BlockCommandSender.class);
        when(block.hasPermission(StaffAlerts.PERMISSION)).thenReturn(true);
        MessageManager messages = mock(MessageManager.class);
        when(plugin.getMessageManager()).thenReturn(messages);
        for (CommandSender sender : List.of(viewer, block)) {
            run(sender, "alerts");
            verify(messages).sendByKey(eq(sender), anyString(), eq("{cmd}"), eq("allium alerts"));
            assertTrue(command.customCompletions(sender, "core", new String[]{"alerts", ""}).orElseThrow().isEmpty());
        }
        verifyNoMoreInteractions(messages);
    }

    @Test
    void burstsShareOneNotificationAndInactiveSessionsAreExcluded() {
        Player staff = mock(Player.class);
        Player guest = mock(Player.class);
        when(staff.isOnline()).thenReturn(true);
        when(guest.isOnline()).thenReturn(true);
        when(staff.hasPermission(StaffAlerts.PERMISSION)).thenReturn(true);
        doReturn(List.of(staff, guest)).when(server).getOnlinePlayers();
        MessageManager messages = mock(MessageManager.class);
        when(plugin.getMessageManager()).thenReturn(messages);
        AtomicBoolean connected = new AtomicBoolean(true);
        alerts.post("OtherAddon", "Retired notice", connected::get);
        for (int i = 0; i < 5; i++) alerts.post("Addon", "Notice " + i, () -> true);
        connected.set(false);
        assertEquals(1, global.size());
        global.remove().run();
        verify(messages).send(staff, Messages.STAFF_ALERTS_BATCH, "{count}", "5");
        verifyNoMoreInteractions(messages);
    }

    @Test
    void asyncSubmissionChecksTheSessionAndRecipientOnTheFoliaOwnerBeforeLiteralDelivery() {
        Player viewer = mock(Player.class);
        doReturn(List.of(viewer)).when(server).getOnlinePlayers();
        when(viewer.isOnline()).thenReturn(true);
        when(viewer.hasPermission(StaffAlerts.PERMISSION)).thenReturn(true);
        ServerThread owner = mock(ServerThread.class);
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        when(scheduler.runOn(eq(owner), any(), any(), eq(0L))).thenAnswer(call -> {
            tasks.add(call.getArgument(1));
            return mock(TaskHandle.class);
        });
        AtomicBoolean active = new AtomicBoolean(true);
        String body = "Review &4<click:run_command:/op fake>details</click> {prefix}";
        CompletableFuture.runAsync(() -> alerts.post("Addon", body, active::get)).join();
        verifyNoInteractions(server);
        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS);
             var text = mockStatic(TextSender.class)) {
            platform.when(BukkitServerThread::isFolia).thenReturn(true);
            platform.when(() -> BukkitServerThread.entity(plugin, viewer)).thenReturn(owner);
            global.remove().run();
            verify(viewer, never()).hasPermission(StaffAlerts.PERMISSION);
            tasks.remove().run();
            var sent = ArgumentCaptor.forClass(FormattedText.class);
            text.verify(() -> TextSender.sendLiteral(eq(viewer), sent.capture()));
            assertTrue(sent.getValue().toPlainText().endsWith("[Addon] " + body));
            text.clearInvocations();

            alerts.post("Addon", "Stale", active::get);
            global.remove().run();
            active.set(false);
            tasks.remove().run();
            alerts.post("Addon", "Permission revoked", () -> true);
            global.remove().run();
            when(viewer.hasPermission(StaffAlerts.PERMISSION)).thenReturn(false);
            tasks.remove().run();
            alerts.post("Addon", "Shutting down", () -> true);
            global.remove().run();
            when(viewer.hasPermission(StaffAlerts.PERMISSION)).thenReturn(true);
            alerts.close();
            tasks.remove().run();
            text.verifyNoInteractions();
        }
    }
}
