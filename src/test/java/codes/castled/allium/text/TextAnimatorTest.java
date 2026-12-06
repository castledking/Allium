package codes.castled.allium.text;

import codes.castled.allium.PluginStart;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TextAnimatorTest {

    @TempDir
    Path dir;
    /** A moment when the dots animation is on its first frame. */
    private static final long START = 1_500_000L;
    private final AtomicLong now = new AtomicLong(START);
    private final List<BooleanSupplier> clocks = new ArrayList<>();
    private PluginStart plugin;
    private TaskScheduler scheduler;
    private AlliumLogger logger;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(PluginStart.class);
        scheduler = mock(TaskScheduler.class);
        logger = mock(AlliumLogger.class);
        Server server = mock(Server.class);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.logger()).thenReturn(logger);
        when(scheduler.repeatOnServer(any(BooleanSupplier.class), anyLong(), anyLong())).thenAnswer(inv -> {
            clocks.add(inv.getArgument(0));
            return mock(TaskHandle.class);
        });
        Files.writeString(dir.resolve(TextAnimator.FILE), "dots:\n  interval: 500\n  frames: ['', '.', '..']\n");
    }

    private Player player(String name) {
        Player player = mock(Player.class);
        when(player.getName()).thenReturn(name);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isOnline()).thenReturn(true);
        when(player.spigot()).thenReturn(mock(Player.Spigot.class));
        return player;
    }

    private static List<String> bars(Player player) {
        ArgumentCaptor<BaseComponent[]> sent = ArgumentCaptor.forClass(BaseComponent[].class);
        verify(player.spigot(), atLeastOnce()).sendMessage(eq(ChatMessageType.ACTION_BAR), sent.capture());
        return sent.getAllValues().stream().map(BaseComponent::toPlainText).toList();
    }

    private boolean tickAt(long time) {
        now.set(time);
        return clocks.get(clocks.size() - 1).getAsBoolean();
    }

    @Test
    void framesAdvanceOnOneClockAndOnlyChangesAreSent() {
        TextAnimator animator = new TextAnimator(plugin, now::get);
        animator.start();
        Player steve = player("Steve");
        Player alex = player("Alex");

        animator.show(steve, TextAnimator.Slot.ACTION_BAR, "{player} is AFK{animation:dots}");
        animator.show(alex, TextAnimator.Slot.ACTION_BAR, "Away");
        assertEquals(1, clocks.size(), "one clock for every animated target");
        verify(scheduler).repeatOnServer(any(BooleanSupplier.class), eq(100L), eq(100L));
        assertEquals(List.of("Steve is AFK"), bars(steve));

        assertTrue(tickAt(START + 100));
        assertTrue(tickAt(START + 400));
        assertEquals(List.of("Steve is AFK"), bars(steve), "nothing changed, nothing sent");
        assertTrue(tickAt(START + 500));
        assertEquals(List.of("Steve is AFK", "Steve is AFK."), bars(steve));
        assertTrue(tickAt(START + 1000));
        assertEquals("Steve is AFK..", bars(steve).get(2));

        verify(alex.spigot(), times(1)).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent[].class));
        assertTrue(tickAt(START + 2000));
        verify(alex.spigot(), times(2)).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent[].class));
        assertEquals(List.of("Away", "Away"), bars(alex), "a still bar is sent again before the client fades it");
    }

    @Test
    void animatedTagsRedrawEveryFrame() {
        TextAnimator animator = new TextAnimator(plugin, now::get);
        animator.start();
        Player steve = player("Steve");
        animator.show(steve, TextAnimator.Slot.ACTION_BAR, "<shift:#ff0000:#00ff00>AFK</shift>");
        tickAt(START + 100);
        tickAt(START + 150);
        tickAt(START + 200);
        verify(steve.spigot(), times(3)).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent[].class));
    }

    @Test
    void clearingTheLastTargetStopsTheClockAndClearsTheBar() {
        TextAnimator animator = new TextAnimator(plugin, now::get);
        animator.start();
        Player steve = player("Steve");
        animator.show(steve, TextAnimator.Slot.ACTION_BAR, "Away");
        assertTrue(animator.showing(steve, TextAnimator.Slot.ACTION_BAR));
        animator.clear(steve, TextAnimator.Slot.ACTION_BAR);
        assertFalse(animator.showing(steve, TextAnimator.Slot.ACTION_BAR));
        verify(steve.spigot()).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent.class));
        assertFalse(tickAt(START + 100), "the clock stops with nothing to animate");

        animator.show(steve, TextAnimator.Slot.ACTION_BAR, "Back again");
        assertEquals(2, clocks.size(), "showing something starts it again");
        when(steve.isOnline()).thenReturn(false);
        assertFalse(tickAt(START + 200), "a player who left is dropped");
    }

    @Test
    void reloadReadsTheFileAgainAndReportsMistakes() throws Exception {
        TextAnimator animator = new TextAnimator(plugin, now::get);
        animator.start();
        assertEquals(500, animator.animations().get("dots").intervalMs());
        Files.writeString(dir.resolve(TextAnimator.FILE), "dots:\n  interval: 5\n  frames: [a]\nwave: [nope\n");
        List<String> warnings = new ArrayList<>();
        var next = animator.prepare(warnings::add);
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("could not be read"), warnings.get(0));
        animator.install(next);
        assertTrue(animator.animations().isEmpty());

        Files.writeString(dir.resolve(TextAnimator.FILE), "dots:\n  interval: 5\n  frames: [a]\n");
        animator.install(animator.prepare(warnings::add));
        assertEquals(50, animator.animations().get("dots").intervalMs());
        assertTrue(warnings.get(1).contains("dots.interval must be 50-3600000"), warnings.get(1));
    }
}
