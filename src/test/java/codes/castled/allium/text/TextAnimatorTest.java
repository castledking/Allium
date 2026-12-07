package codes.castled.allium.text;

import codes.castled.allium.PluginStart;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.Server;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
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
    void anOverlayShowsOverTheActionBarUntilItEndsAndThenTheBarComesBack() {
        TextAnimator animator = new TextAnimator(plugin, now::get);
        animator.start();
        Player steve = player("Steve");
        animator.show(steve, TextAnimator.Slot.ACTION_BAR, "Away");
        animator.showOverlay(steve, "actionbarmsg", "Hello {player}", START + 3000);
        assertTrue(animator.showingOverlay(steve, "actionbarmsg"));
        assertEquals(List.of("Away", "Hello Steve"), bars(steve));

        assertTrue(tickAt(START + 100));
        assertTrue(tickAt(START + 2100));
        assertEquals(List.of("Away", "Hello Steve", "Hello Steve"), bars(steve), "the overlay is kept on screen; the AFK bar waits");

        animator.show(steve, TextAnimator.Slot.ACTION_BAR, "Still away");
        assertEquals(3, bars(steve).size(), "a new AFK bar waits under the overlay too");

        assertTrue(tickAt(START + 3000));
        assertFalse(animator.showingOverlay(steve, "actionbarmsg"));
        assertEquals("Still away", bars(steve).get(3), "the AFK bar comes back as soon as the overlay ends");
        verify(steve.spigot(), never()).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent.class));
    }

    @Test
    void theNewestOverlayShowsAndTheLastOneToEndClearsTheBar() {
        TextAnimator animator = new TextAnimator(plugin, now::get);
        animator.start();
        Player steve = player("Steve");
        animator.showOverlay(steve, "a", "First", START + 5000);
        now.set(START + 10);
        animator.showOverlay(steve, "b", "Second", START + 1000);
        assertEquals(List.of("First", "Second"), bars(steve));

        assertTrue(tickAt(START + 1000));
        assertEquals(List.of("First", "Second", "First"), bars(steve), "the older one shows again when the newer ends");

        animator.show(steve, TextAnimator.Slot.ACTION_BAR, "Away");
        animator.clear(steve, TextAnimator.Slot.ACTION_BAR);
        verify(steve.spigot(), never()).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent.class));

        animator.clearOverlay(steve, "a");
        verify(steve.spigot()).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent.class));
        assertFalse(tickAt(START + 1100), "nothing is left to animate");
    }

    private BossBar[] stubBars(int count) {
        BossBar[] bars = new BossBar[count];
        for (int i = 0; i < count; i++) bars[i] = mock(BossBar.class);
        var stub = when(plugin.getServer().createBossBar(anyString(), any(BarColor.class), any(BarStyle.class)));
        stub.thenReturn(bars[0], java.util.Arrays.copyOfRange(bars, 1, count));
        return bars;
    }

    @Test
    void aBossBarShowsItsTextAndFillBeforeThePlayerSeesItAndAnimates() {
        TextAnimator animator = new TextAnimator(plugin, now::get);
        animator.start();
        BossBar bar = stubBars(1)[0];
        Player steve = player("Steve");
        AtomicReference<Double> fill = new AtomicReference<>(1.0);
        animator.showBar(steve, "warmup", "{player} leaves in 3s{animation:dots}",
                new TextAnimator.Bar(BarColor.BLUE, BarStyle.SEGMENTED_10, fill::get));
        verify(plugin.getServer()).createBossBar("", BarColor.BLUE, BarStyle.SEGMENTED_10);
        InOrder order = inOrder(bar);
        order.verify(bar).setTitle("Steve leaves in 3s");
        order.verify(bar).setProgress(1.0);
        order.verify(bar).addPlayer(steve);
        assertTrue(animator.showingBar(steve, "warmup"));
        assertFalse(animator.showing(steve, TextAnimator.Slot.ACTION_BAR), "a boss bar is not the action bar");
        assertEquals(1, clocks.size());

        fill.set(0.9995);
        assertTrue(tickAt(START + 100));
        verify(bar, never()).setProgress(0.9995);
        fill.set(0.5);
        tickAt(START + 200);
        verify(bar).setProgress(0.5);
        verify(bar, times(1)).setTitle(anyString());
        tickAt(START + 500);
        verify(bar).setTitle("Steve leaves in 3s.");

        animator.showBar(steve, "warmup", "{player} leaves in 2s", new TextAnimator.Bar(BarColor.RED, BarStyle.SEGMENTED_10, fill::get));
        verify(plugin.getServer(), times(1)).createBossBar(anyString(), any(BarColor.class), any(BarStyle.class));
        verify(bar).setColor(BarColor.RED);
        verify(bar).setTitle("Steve leaves in 2s");
        verify(bar, times(1)).addPlayer(steve);
        fill.set(0.0);
        tickAt(START + 600);
        verify(bar).setProgress(0.0);
    }

    @Test
    void aBossBarLeavesTheScreenWhenClearedWhenThePlayerLeavesAndWhenAlliumStops() {
        TextAnimator animator = new TextAnimator(plugin, now::get);
        animator.start();
        BossBar[] bars = stubBars(3);
        Player steve = player("Steve");
        Player alex = player("Alex");
        Player sam = player("Sam");
        TextAnimator.Bar look = new TextAnimator.Bar(BarColor.YELLOW, BarStyle.SOLID, () -> 1);
        animator.show(steve, TextAnimator.Slot.ACTION_BAR, "Away");
        animator.showBar(steve, "warmup", "Leaving", look);
        animator.showBar(alex, "warmup", "Leaving", look);

        animator.clear(steve, TextAnimator.Slot.ACTION_BAR);
        assertTrue(animator.showingBar(steve, "warmup"), "clearing the action bar keeps the boss bar");
        verify(bars[0], never()).removeAll();
        animator.clearBar(steve, "warmup");
        verify(bars[0]).removeAll();
        assertFalse(animator.showingBar(steve, "warmup"));

        when(alex.isOnline()).thenReturn(false);
        assertFalse(tickAt(START + 100), "nothing is left once Alex leaves");
        verify(bars[1]).removeAll();

        animator.showBar(sam, "warmup", "Leaving", look);
        animator.stop();
        verify(bars[2]).removeAll();
        assertFalse(animator.showingBar(sam, "warmup"));
    }

    @Test
    void aBrokenFillShowsAFullBar() {
        assertEquals(1, TextAnimator.progress(new TextAnimator.Bar(BarColor.RED, BarStyle.SOLID, () -> Double.NaN)));
        assertEquals(1, TextAnimator.progress(new TextAnimator.Bar(BarColor.RED, BarStyle.SOLID, () -> { throw new IllegalStateException(); })));
        assertEquals(1, TextAnimator.progress(new TextAnimator.Bar(BarColor.RED, BarStyle.SOLID, () -> 1.7)));
        assertEquals(0, TextAnimator.progress(new TextAnimator.Bar(BarColor.RED, BarStyle.SOLID, () -> -0.2)));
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
