package codes.castled.servermanager.watch;

import codes.castled.allium.api.AddonConnection;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UpstreamWatchesTest {
    // Historical December 17 replay. No calls to GitHub, no real pending merge.
    static final String BASE = "6be44db815921f2a66b0f063afaf245518e01f86";
    static final String HEAD = "44fc624f9fcf314e26ac98eedb3e4fd1495f5bde";
    static final String SNAPSHOT = """
            mcgit:
              watches:
                - id: packetevents
                  name: PacketEvents
                  source: {repo: retrooper/packetevents, branch: "2.0"}
                  local: {kind: snapshot, path: plugins/packetevents, commit: 1234abc0}
                  incorporated: "%s"
                  review: [LibsDisguises, Vulcan, CMB]
                  notes: Review packet handling changes.
                  version-at-base: 2.15.2-SNAPSHOT
                  version-file: gradle.properties
                  patches: [old.java]
                  poll: 6h
            """.formatted(BASE);
    static final String NOTICE = "PacketEvents · 7 upstream commits · 2.15.2-SNAPSHOT unchanged · review LibsDisguises, Vulcan and CMB";
    static final String DELTA = """
            {"ahead_by":7,"behind_by":0,"files":[{"filename":"new.java","previous_filename":"old.java"}]}
            """;

    @TempDir Path root;
    private Path config;
    private final JavaPlugin plugin = mock(JavaPlugin.class);
    private final AddonConnection connection = mock(AddonConnection.class);
    private final TaskScheduler scheduler = mock(TaskScheduler.class);
    private final CommandSender sender = mock(CommandSender.class);
    private final TaskHandle timer = mock(TaskHandle.class);
    private final List<String> alerts = new CopyOnWriteArrayList<>();
    private final List<String> replies = new CopyOnWriteArrayList<>();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final List<String> etags = new CopyOnWriteArrayList<>();
    private final AtomicReference<Thread> requestThread = new AtomicReference<>();
    private UpstreamWatches service;
    private ThreadPoolExecutor worker;
    private BooleanSupplier tick;

    @BeforeEach
    void init() throws Exception {
        config = root.resolve("watches.yml");
        Files.writeString(config, SNAPSHOT);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        when(connection.scheduler()).thenReturn(scheduler);
        when(scheduler.boundedPool(anyString(), eq(1), anyInt())).thenAnswer(c -> {
            worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16));
            return worker;
        });
        when(scheduler.repeatOnServer(any(), anyLong(), anyLong())).thenAnswer(c -> {
            tick = c.getArgument(0);
            return timer;
        });
        doAnswer(c -> { c.<Runnable>getArgument(1).run(); return null; }).when(connection).onOwner(eq(sender), any());
        doAnswer(c -> { replies.add(c.<String>getArgument(0)); return null; }).when(sender).sendMessage(anyString());
    }

    @AfterEach
    void stop() {
        if (service != null) service.close();
    }

    private void start(GitHub.Fetch transport) {
        service = new UpstreamWatches(plugin, connection, alerts::add, (path, etag) -> {
            requestThread.set(Thread.currentThread());
            paths.add(path);
            etags.add(etag);
            return transport.get(path, etag);
        });
        service.start();
    }

    static GitHub.Response commits(String sha) {
        return new GitHub.Response(200, "\"head\"", "[{\"sha\":\"" + sha + "\"}]");
    }

    private GitHub.Response replay(String path, String etag) {
        if (path.contains("/compare/")) return new GitHub.Response(200, "", DELTA);
        return "\"head\"".equals(etag) ? new GitHub.Response(304, "", "") : commits(HEAD);
    }

    private void drain() throws Exception {
        worker.submit(() -> {}).get(4, TimeUnit.SECONDS);
    }

    private String command(String... args) throws Exception {
        replies.clear();
        service.command(sender, args);
        drain();
        return String.join("\n", replies);
    }

    @Test
    void bundledWatchesMakeNoRequestsUntilConfigured() throws Exception {
        try (var stream = getClass().getResourceAsStream("/watches.yml")) {
            assertNotNull(stream);
            Files.write(config, stream.readAllBytes());
        }
        start(this::replay);
        assertTrue(tick.getAsBoolean());
        assertTrue(command("check").contains("No upstream watches"));
        assertTrue(paths.isEmpty());
        assertTrue(alerts.isEmpty());
    }

    @Test
    void startupRejectsInvalidDefinitionsBeforeSchedulingAnyWorker() throws Exception {
        Files.writeString(config, SNAPSHOT.replace("poll: 6h", "poll: 1s"));
        assertThrows(IllegalArgumentException.class, () -> start(this::replay));
        verifyNoInteractions(scheduler);
    }

    @Test
    void packetEventsReplayPersistsAndOnlyRecordedIncorporationClearsTheNotice() throws Exception {
        start(this::replay);
        assertTrue(tick.getAsBoolean());
        drain();
        assertNotSame(Thread.currentThread(), requestThread.get());
        assertEquals(List.of("/repos/retrooper/packetevents/commits?sha=refs%2Fheads%2F2.0&per_page=1",
                "/repos/retrooper/packetevents/compare/" + BASE + "..." + HEAD + "?per_page=1"), paths);
        assertEquals(List.of(NOTICE + " · /sm watch status packetevents"), alerts);
        tick.getAsBoolean();
        drain();
        assertEquals(2, paths.size(), "scheduled checks obey the interval");
        String detail = command("check", "packetevents");
        assertTrue(detail.contains("https://github.com/retrooper/packetevents/compare/" + BASE + "..." + HEAD));
        assertTrue(detail.contains("new.java"));
        assertTrue(detail.contains("Notes · Review packet handling changes."));
        assertTrue(detail.contains("Incorporated upstream commit " + BASE));
        assertTrue(detail.contains("Last notified head " + HEAD));
        assertTrue(detail.contains("Overlapping local patches · old.java"));
        assertEquals(List.of("", "", "\"head\""), etags);
        assertTrue(command("ack", "packetevents").contains("remains pending"));
        service.close();
        verify(timer).cancel();
        assertTrue(worker.isShutdown());
        start(this::replay);
        assertTrue(command("check", "packetevents").contains("acknowledged, merge pending"));
        assertEquals(1, alerts.size());
        Files.writeString(config, SNAPSHOT.replace(BASE, HEAD).replace("1234abc0", "31cbda4a"));
        service.reload();
        String synced = command("status", "packetevents");
        assertTrue(synced.contains("up to date"));
        assertTrue(synced.contains("31cbda4a"));
        assertFalse(synced.contains("pending"));
        assertTrue(command("check").contains("up to date"));
        assertEquals(1, alerts.size());
        verify(connection, atLeastOnce()).onOwner(eq(sender), any());
        verify(scheduler, never()).runOnServer(any());
    }

    @Test
    void changingReviewPathsReevaluatesTheSameHeadWithoutSendingAnotherNotice() throws Exception {
        start(this::replay);
        assertTrue(command("check", "packetevents").contains("unchanged"));
        Files.writeString(config, SNAPSHOT.replace("gradle.properties", "new.java").replace("old.java", "other.java"));
        service.reload();
        String refreshed = command("check", "packetevents");
        assertFalse(refreshed.contains("unchanged"));
        assertFalse(refreshed.contains("Overlapping local patches"));
        assertEquals(1, alerts.size());
    }

    @Test
    void staleDataRemainsVisibleAndRateLimitSurvivesRestartAndManualCheck() throws Exception {
        var rate = new AtomicInteger();
        start((path, etag) -> {
            if (rate.get() == 1) throw new IOException("timeout");
            if (rate.get() == 2) throw new GitHub.RateLimited(System.currentTimeMillis() + 600_000);
            return replay(path, etag);
        });
        command("check");
        rate.set(1);
        String stale = command("check", "packetevents");
        assertTrue(stale.contains(NOTICE));
        assertTrue(stale.contains("stale (timeout)"));
        assertTrue(stale.contains("Last good check"));
        rate.set(2);
        assertTrue(command("check").contains("GitHub rate limit"));
        int requests = paths.size();
        service.close();
        start(this::replay);
        assertTrue(command("check").contains("rate limited"));
        assertEquals(requests, paths.size());
        assertEquals(1, alerts.size());
    }

    @Test
    void unacknowledgedHeadIsNotRepeatedAfterRestartButAnotherHeadIsDelivered() throws Exception {
        start(this::replay);
        command("check");
        service.close();
        start(this::replay);
        command("check");
        assertEquals(1, alerts.size());
        service.close();
        start((path, etag) -> path.contains("/compare/") ? replay(path, etag) : commits("b".repeat(40)));
        command("check");
        assertEquals(2, alerts.size());
    }

    @Test
    void reloadDiscardsLateNetworkResultsAndCloseRejectsQueuedCallbacks() throws Exception {
        var started = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        start((path, etag) -> {
            if (!path.contains("/compare/")) {
                started.countDown();
                try {
                    if (!proceed.await(3, TimeUnit.SECONDS)) throw new IOException("timeout");
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
            return replay(path, etag);
        });
        service.command(sender, new String[]{"check"});
        assertTrue(started.await(3, TimeUnit.SECONDS));
        Files.writeString(config, "mcgit:\n  watches: []\n");
        service.reload();
        proceed.countDown();
        drain();
        assertTrue(alerts.isEmpty());
        assertFalse(Files.exists(root.resolve("watch-state.json")));
        assertTrue(command("status").contains("No upstream watches"));
        service.close();
        Files.writeString(config, SNAPSHOT);
        var second = new CountDownLatch(1);
        start((path, etag) -> {
            if (path.contains("/compare/")) {
                second.countDown();
                try {
                    new CountDownLatch(1).await(3, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            }
            return replay(path, etag);
        });
        service.command(sender, new String[]{"check"});
        assertTrue(second.await(3, TimeUnit.SECONDS));
        service.close();
        assertTrue(worker.awaitTermination(2, TimeUnit.SECONDS));
        assertFalse(tick.getAsBoolean());
        assertTrue(alerts.isEmpty());
        assertFalse(Files.exists(root.resolve("watch-state.json")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"poll: 0m", "poll: 8d", "policy: deploy", "source: {repo: 'https://localhost/', branch: x}",
            "source: {repo: owner/name, branch: '../dir'}", "incorporated: wrong", "review: text"})
    void invalidReloadKeepsLiveDefinitions(String invalid) throws Exception {
        start(this::replay);
        String key = invalid.substring(0, invalid.indexOf(':'));
        String yaml = SNAPSHOT.replaceAll("(?m)^      " + key + ":.*$", "");
        Files.writeString(config, yaml + "      " + invalid + "\n");
        assertThrows(IllegalArgumentException.class, () -> service.reload(() -> {
            throw new AssertionError("Applied other settings before validating watches");
        }));
        assertEquals(List.of("packetevents"), service.complete(new String[]{"check", "p"}));
        assertTrue(command("check").contains(NOTICE));
    }
}
