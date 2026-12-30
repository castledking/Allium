package codes.castled.allium.teleport;

import codes.castled.allium.PluginStart;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.messaging.IgnoreService;
import codes.castled.allium.messaging.MessagePolicy;
import codes.castled.allium.messaging.MessagingService;
import codes.castled.allium.module.MessagingModule;
import codes.castled.allium.module.ModerationModule;
import codes.castled.allium.module.PreferencesModule;
import codes.castled.allium.moderation.DisciplineService;
import codes.castled.allium.naming.NameCache;
import codes.castled.allium.preference.EffectivePreferences;
import codes.castled.allium.preference.PreferenceKey;
import codes.castled.allium.preference.PreferenceSessions;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.ServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.text.TextAnimator;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TeleportServiceTest {
    private final Map<UUID, Player> online = new HashMap<>();
    private final Deque<Runnable> worker = new ArrayDeque<>();
    private final Deque<Runnable> later = new ArrayDeque<>();
    private final YamlConfiguration config = new YamlConfiguration();
    private PluginStart plugin;
    private Server server;
    private TeleportRepository repository;
    private ThreadPoolExecutor io;
    private TaskScheduler scheduler;
    private DestinationSafety safety;
    private PreferencesModule preferences;
    private ModuleManager modules;
    private MessagingModule messagingModule;
    private IgnoreService ignores;
    private World world;
    private Player mover;
    private Player target;
    private Player staff;
    private TeleportService service;
    private BooleanSupplier tick;
    private boolean rejecting;
    private boolean disabled;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(PluginStart.class);
        server = mock(Server.class);
        repository = mock(TeleportRepository.class);
        io = mock(ThreadPoolExecutor.class);
        scheduler = mock(TaskScheduler.class);
        safety = mock(DestinationSafety.class);
        modules = mock(ModuleManager.class);
        preferences = mock(PreferencesModule.class);
        messagingModule = mock(MessagingModule.class);
        MessagingService messaging = mock(MessagingService.class);
        ignores = mock(IgnoreService.class);
        world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getName()).thenReturn("world");
        when(server.getWorld(world.getUID())).thenReturn(world);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(server.getPlayer(any(UUID.class))).thenAnswer(call -> online.get(call.getArgument(0)));
        when(server.getOnlinePlayers()).thenAnswer(call -> List.copyOf(online.values()));
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getMessageManager()).thenReturn(mock(MessageManager.class));
        when(plugin.getModuleManager()).thenReturn(modules);
        when(modules.getModule("preferences")).thenReturn(preferences);
        when(modules.getModule("messaging")).thenReturn(messagingModule);
        when(preferences.isEnabled()).thenReturn(true);
        when(preferences.effective(any(UUID.class)))
                .thenReturn(Optional.of(new EffectivePreferences(true, true, true, 1, false)));
        when(preferences.acceptance(any(UUID.class), eq(PreferenceKey.ACCEPT_TELEPORT_REQUESTS)))
                .thenReturn(PreferenceSessions.Acceptance.ACCEPTS);
        when(messagingModule.isEnabled()).thenReturn(true);
        when(messagingModule.messaging()).thenReturn(messaging);
        when(messagingModule.ignores()).thenReturn(ignores);
        when(messaging.visibleTo(any(), any(Player.class))).thenReturn(true);
        when(ignores.ignores(any(UUID.class), any(UUID.class))).thenReturn(MessagePolicy.Ignore.NO);
        when(repository.load(any(UUID.class), anyString())).thenReturn(Optional.empty());
        when(repository.loadCooldowns(any(UUID.class))).thenReturn(Map.of());
        when(safety.requestLanding(eq(plugin), any(Location.class)))
                .thenAnswer(call -> Optional.of(((Location) call.getArgument(1)).clone()));
        when(safety.resolve(any(Location.class), any(TeleportSettings.class)))
                .thenAnswer(call -> Optional.of(((Location) call.getArgument(0)).clone()));
        when(scheduler.runOnServer(any(Runnable.class))).thenAnswer(call -> {
            ((Runnable) call.getArgument(0)).run();
            return TaskHandle.NONE;
        });
        when(scheduler.runOnServerLater(any(Runnable.class), anyLong())).thenAnswer(call -> {
            later.addLast(call.getArgument(0));
            return TaskHandle.NONE;
        });
        when(scheduler.repeatOnServer(any(BooleanSupplier.class), anyLong(), anyLong())).thenAnswer(call -> {
            tick = call.getArgument(0);
            return mock(TaskHandle.class);
        });
        doAnswer(call -> {
            if (rejecting) throw new RejectedExecutionException("test worker full");
            worker.addLast(call.getArgument(0));
            return null;
        }).when(io).execute(any(Runnable.class));
        when(io.awaitTermination(anyLong(), any(TimeUnit.class))).thenAnswer(call -> {
            drainWorker();
            return true;
        });
        when(io.isTerminated()).thenReturn(true);
        config.set("teleport.warmup-seconds", 0);
        config.set("teleport.cooldowns.home", 600);
        mover = player("Mover", UUID.randomUUID());
        target = player("Target", UUID.randomUUID());
        staff = player("Staff", UUID.randomUUID());
    }

    private final java.util.Set<String> granted = new java.util.HashSet<>();

    @Test void tpaUsesLandingEvenWithFlightAndUnsafePermission() {
        enable();
        Location air = new Location(world, 7.5, 160, 42.5);
        Location ground = new Location(world, 7.5, -32, 42.5);
        when(target.getLocation()).thenReturn(air);
        when(mover.getAllowFlight()).thenReturn(true);
        when(safety.requestLanding(plugin, air)).thenReturn(Optional.of(ground));
        service.request(mover, target, RequestTracker.Kind.TO_TARGET);
        service.accept(target, null);
        verify(mover).teleport(ground, PlayerTeleportEvent.TeleportCause.PLUGIN);
        verify(mover).setFallDistance(0);
        verify(mover).setVelocity(new org.bukkit.util.Vector());
        verify(safety, never()).resolve(any(), any());
    }

    @Test void automaticHereMovesTheRecipientAndLeavesTheFlyingRequesterAlone() {
        enable();
        when(preferences.effective(target.getUniqueId())).thenReturn(Optional.of(
                new EffectivePreferences(true, true, true, 1, false, false, false, true)));
        Location air = new Location(world, 3.5, 200, 4.5);
        Location ground = new Location(world, 3.5, 68, 4.5);
        when(mover.getLocation()).thenReturn(air);
        when(safety.requestLanding(plugin, air)).thenReturn(Optional.of(ground));
        service.request(mover, target, RequestTracker.Kind.HERE);
        verify(target).teleport(ground, PlayerTeleportEvent.TeleportCause.PLUGIN);
        verify(target).setFallDistance(0);
        verify(mover, never()).setFallDistance(anyFloat());
        assertEquals(0, service.pendingRequests());
    }

    @Test void hereChecksTheLiveColumnAgainAfterWarmupAndRejectsDangerForBothPlayers() throws Exception {
        warmup();
        enable();
        service.request(mover, target, RequestTracker.Kind.HERE);
        service.accept(target, mover);
        assertTrue(service.warming(target.getUniqueId()));
        var overLava = new Location(world, 125, 250, 125);
        when(mover.getLocation()).thenReturn(overLava);
        when(safety.requestLanding(plugin, overLava)).thenReturn(Optional.empty());
        tickAfterWarmup();
        drainWorker();
        verify(safety).requestLanding(plugin, overLava);
        verify(target, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        verify(target, never()).setFallDistance(anyFloat());
        verify(target, never()).setVelocity(any());
        verify(plugin.getMessageManager()).send(mover, codes.castled.allium.message.Messages.TELEPORT_UNSAFE);
        verify(plugin.getMessageManager()).send(target, codes.castled.allium.message.Messages.TELEPORT_UNSAFE);
        verify(repository, never()).saveHistory(any(), any(), anyMap());
    }

    @Test
    void regionalMoveAwaitsSafetyAndNativeCompletionBeforeReportingArrival() throws Exception {
        enable();
        clearInvocations(mover);
        var console = mock(org.bukkit.command.ConsoleCommandSender.class);
        when(console.hasPermission(anyString())).thenReturn(true);
        var owner = mock(ServerThread.class);
        var regional = new ArrayDeque<Runnable>();
        when(scheduler.runOn(eq(owner), any(), any(), eq(0L))).thenAnswer(call -> {
            regional.add(call.getArgument(1));
            return TaskHandle.NONE;
        });
        var destination = destination();
        var checked = new CompletableFuture<DestinationSafety.RegionalResult>();
        when(safety.resolveRegional(eq(plugin), eq(destination), any())).thenReturn(checked);
        var moved = new CompletableFuture<Boolean>();
        var outcomes = new ArrayList<Boolean>();
        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS)) {
            platform.when(BukkitServerThread::isFolia).thenReturn(true);
            platform.when(() -> BukkitServerThread.entity(plugin, mover)).thenReturn(owner);
            platform.when(() -> BukkitServerThread.teleportRegional(mover, destination, PlayerTeleportEvent.TeleportCause.PLUGIN))
                    .thenReturn(moved);
            service.forceLocation(console, mover, destination, "tp", outcomes::add);
            verify(mover, never()).getLocation();
            when(owner.isServerThread()).thenReturn(true);
            regional.remove().run();
            assertTrue(service.warming(mover.getUniqueId()));
            assertTrue(outcomes.isEmpty());
            platform.verify(() -> BukkitServerThread.teleportRegional(any(), any(), any()), never());

            when(owner.isServerThread()).thenReturn(false);
            checked.complete(new DestinationSafety.RegionalResult(Optional.of(destination), false));
            when(owner.isServerThread()).thenReturn(true);
            regional.remove().run();
            assertTrue(service.warming(mover.getUniqueId()));
            assertTrue(outcomes.isEmpty());
            verify(mover, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));

            when(owner.isServerThread()).thenReturn(false);
            moved.complete(true);
            assertTrue(outcomes.isEmpty());
            when(owner.isServerThread()).thenReturn(true);
            regional.remove().run();
            assertEquals(List.of(true), outcomes);
            assertTrue(service.historyPending(mover.getUniqueId()));
            drainWorker();
            regional.remove().run();
            assertFalse(service.warming(mover.getUniqueId()));
            assertFalse(service.historyPending(mover.getUniqueId()));
            verify(repository).saveHistory(eq(mover.getUniqueId()), any(SavedLocation.class), anyMap());

            config.set("teleport.warmup-seconds", 5);
            service.reloadSettings();
            assertTrue(service.teleport(mover, destination, "tp", outcomes::add));
            verify(scheduler).repeatOn(eq(owner), any(BooleanSupplier.class), eq(50L), eq(50L));
            service.move(new org.bukkit.event.player.PlayerMoveEvent(mover, mover.getLocation(), destination));
            assertEquals(List.of(true, false), outcomes);
            assertFalse(service.warming(mover.getUniqueId()));
        }
    }

    @Test
    void theWarmupBarCountsDownWithTheWarmupAndLeavesOnArrival() throws Exception {
        config.set("teleport.warmup-seconds", 1.05);
        config.set("teleport.warmup-bar.text", "&eTeleporting in &f{time}s");
        config.set("teleport.warmup-bar.color", "blue");
        config.set("teleport.warmup-bar.style", "segmented-10");
        TextAnimator animator = mock(TextAnimator.class);
        when(plugin.getTextAnimator()).thenReturn(animator);
        enable();
        assertTrue(service.teleport(mover, destination(), "home"));
        ArgumentCaptor<TextAnimator.Bar> look = ArgumentCaptor.forClass(TextAnimator.Bar.class);
        verify(animator).showBar(eq(mover), eq(WarmupBar.ID), eq("&eTeleporting in &f2s"), look.capture());
        assertEquals(BarColor.BLUE, look.getValue().color());
        assertEquals(BarStyle.SEGMENTED_10, look.getValue().style());
        assertTrue(look.getValue().progress().getAsDouble() > 0.9, "a draining bar starts full");

        Thread.sleep(150);
        assertTrue(tick.getAsBoolean());
        verify(animator).showBar(eq(mover), eq(WarmupBar.ID), eq("&eTeleporting in &f1s"), any(TextAnimator.Bar.class));
        assertTrue(look.getValue().progress().getAsDouble() < 0.9, "and empties as the time runs out");
        verify(animator, never()).clearBar(any(), anyString());

        Thread.sleep(950);
        assertTrue(tick.getAsBoolean());
        verify(mover).teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(animator).clearBar(mover, WarmupBar.ID);
    }

    @Test
    void theWarmupBarNeedsTextAndLeavesWhenTheWarmupIsInterrupted() throws Exception {
        config.set("teleport.warmup-seconds", 5);
        TextAnimator animator = mock(TextAnimator.class);
        when(plugin.getTextAnimator()).thenReturn(animator);
        enable();
        assertTrue(service.teleport(mover, destination(), "home"));
        verify(animator, never()).showBar(any(), anyString(), anyString(), any());
        service.move(new org.bukkit.event.player.PlayerMoveEvent(mover, mover.getLocation(), destination()));
        assertFalse(service.warming(mover.getUniqueId()));
        verify(animator, never()).clearBar(any(), anyString());

        config.set("teleport.warmup-bar.text", "Leaving in {time}");
        config.set("teleport.warmup-bar.progress", "fill");
        assertTrue(service.reloadSettings());
        assertTrue(service.teleport(mover, destination(), "home"));
        ArgumentCaptor<TextAnimator.Bar> look = ArgumentCaptor.forClass(TextAnimator.Bar.class);
        verify(animator).showBar(eq(mover), eq(WarmupBar.ID), eq("Leaving in 5"), look.capture());
        assertTrue(look.getValue().progress().getAsDouble() < 0.1, "a filling bar starts empty");
        service.move(new org.bukkit.event.player.PlayerMoveEvent(mover, mover.getLocation(), destination()));
        assertFalse(service.warming(mover.getUniqueId()));
        verify(animator).clearBar(mover, WarmupBar.ID);
    }

    @Test
    void perTypeCooldownBypassCoversTheTypeOrItsGroup() throws Exception {
        enable();
        assertTrue(service.teleport(mover, destination(), "home"));
        drainWorker();
        assertFalse(service.teleport(mover, destination(), "home"), "the home cooldown applies");
        granted.add("allium.teleport.cooldown.bypass.warp");
        assertFalse(service.teleport(mover, destination(), "home"), "another type's node does not help");
        granted.add("allium.teleport.cooldown.bypass.homes");
        assertTrue(service.teleport(mover, destination(), "home"), "the homes group skips the home cooldown");
    }

    @Test
    void perTypeTimerBypassSkipsTheWarmupOfThatTypeOnly() throws Exception {
        warmup();
        granted.add("allium.teleport.timer.bypass.home");
        enable();
        assertTrue(service.teleport(mover, destination(), "spawnless"));
        assertTrue(service.warming(mover.getUniqueId()), "other types still warm up");
        tickAfterWarmup();
        drainWorker();
        assertTrue(service.teleport(mover, destination(), "home"));
        assertFalse(service.warming(mover.getUniqueId()), "allium.teleport.timer.bypass.home teleports at once");
    }

    @Test
    void perTypeWarmupConfigControlsDelayPerTeleportType() throws Exception {
        config.set("teleport.warmup-seconds", 5);
        config.set("teleport.warmups.spawn", 0);
        config.set("teleport.warmups.home", -1);
        config.set("teleport.warmups.warp", 2);
        enable();

        // /spawn is overridden to 0s -> instant teleport with no warmup.
        assertTrue(service.teleport(mover, destination(), "spawn"));
        assertFalse(service.warming(mover.getUniqueId()), "spawn warmup=0 executes immediately");
        drainWorker();

        // /warp is overridden to 2s -> enters warmup with 2s countdown.
        assertTrue(service.teleport(mover, destination(), "warp"));
        assertTrue(service.warming(mover.getUniqueId()), "warp warmup=2 enters warmup");
        verify(plugin.getMessageManager()).send(eq(mover), eq(codes.castled.allium.message.Messages.TELEPORT_WARMUP),
                eq("{warmup}"), eq("2"), eq("{time}"), eq("2"));

        // Cancel warmup, then verify /home (-1) inherits teleport.warmup-seconds (5s).
        service.move(new org.bukkit.event.player.PlayerMoveEvent(mover, mover.getLocation(), destination()));
        assertFalse(service.warming(mover.getUniqueId()));
        assertTrue(service.teleport(mover, destination(), "home"));
        assertTrue(service.warming(mover.getUniqueId()), "home warmup=-1 inherits warmup-seconds");
        verify(plugin.getMessageManager()).send(eq(mover), eq(codes.castled.allium.message.Messages.TELEPORT_WARMUP),
                eq("{warmup}"), eq("5"), eq("{time}"), eq("5"));
    }

    @Test
    void perTypeTimerMoveKeepsTheWarmupWhileMoving() throws Exception {
        warmup();
        enable();
        Location far = new Location(world, 30, 64, 2);
        assertTrue(service.teleport(mover, destination(), "home"));
        service.move(new org.bukkit.event.player.PlayerMoveEvent(mover, mover.getLocation(), far));
        assertFalse(service.warming(mover.getUniqueId()), "moving cancels the warmup by default");
        drainWorker();
        granted.add("allium.teleport.timer.move.homes");
        assertTrue(service.teleport(mover, destination(), "home"));
        service.move(new org.bukkit.event.player.PlayerMoveEvent(mover, mover.getLocation(), far));
        assertTrue(service.warming(mover.getUniqueId()), "allium.teleport.timer.move.homes keeps it going");
        tickAfterWarmup();
        verify(mover).teleport(eq(destination()), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
    }

    @Test
    void anOutcomeIsReportedOnceForArrivalRefusalAndInterruptionAndAProviderSetsTheCooldown() throws Exception {
        warmup();
        enable();
        List<Boolean> outcomes = new java.util.ArrayList<>();
        Location far = new Location(world, 30, 64, 2);
        assertTrue(service.teleport(mover, destination(), "rtp", outcomes::add));
        assertTrue(outcomes.isEmpty(), "nothing is reported while warming up");
        service.move(new org.bukkit.event.player.PlayerMoveEvent(mover, mover.getLocation(), far));
        assertEquals(List.of(false), outcomes, "moving interrupts: not arrived");
        drainWorker();

        service.cooldownProvider("rtp", player -> 60_000L);
        assertTrue(service.teleport(mover, destination(), "rtp", outcomes::add));
        tickAfterWarmup();
        assertEquals(List.of(false, true), outcomes, "arrived");
        drainWorker();
        assertFalse(service.teleport(mover, destination(), "rtp", outcomes::add), "the provider's 60 s cooldown applies");
        assertEquals(List.of(false, true, false), outcomes, "a refused start reports once");
        assertTrue(service.cooldownSeconds(mover, mover.getUniqueId(), "rtp") > 50);
        granted.add("allium.teleport.cooldown.bypass.rtp");
        assertEquals(0, service.cooldownSeconds(mover, mover.getUniqueId(), "rtp"), "the per-type bypass counts");
        service.cooldownProvider("rtp", null);
    }

    @Test
    void perTypeNodesNameTheCommandAndItsGroup() {
        // allium.teleport.{cooldown.bypass,timer.bypass,timer.move}.<type>
        assertEquals(java.util.List.of("home", "homes"), TeleportService.typeNames("home"));
        assertEquals(java.util.List.of("warp", "warps"), TeleportService.typeNames("warp"));
        assertEquals(java.util.List.of("tpa", "requests"), TeleportService.typeNames("tpa"));
        assertEquals(java.util.List.of("tpahere", "requests"), TeleportService.typeNames("tpahere"));
        assertEquals(java.util.List.of("tppos"), TeleportService.typeNames("tppos"));
        assertEquals(java.util.List.of("spawn"), TeleportService.typeNames("spawn"));
        assertEquals(java.util.List.of("tpo", "tp"), TeleportService.typeNames("tpo"));
        assertEquals(java.util.List.of("tpohere", "tphere"), TeleportService.typeNames("tpohere"));
    }

    @Test
    void tpAtSelfAndTargetCoordinatesWorkAndRespectPermissions() throws Exception {
        enable();
        when(server.getPlayerExact("Mover")).thenReturn(mover);
        when(server.getPlayerExact("Target")).thenReturn(target);
        when(mover.hasPermission("allium.selectors")).thenReturn(false);
        when(mover.hasPermission("allium.tp.others")).thenReturn(false);

        var tpSpec = codes.castled.allium.command.spec.CoreCommandSpecs.TELEPORT_SPECS.stream()
                .filter(s -> s.canonicalName().equals("tp")).findFirst().orElseThrow();
        var cmd = new codes.castled.allium.command.teleport.TeleportCommand(plugin, service, tpSpec);
        cmd.execute(new codes.castled.allium.command.BukkitCommandContext(
                plugin, tpSpec, mover, "tp",
                new String[]{"@s", "-341", "74", "-122"}));

        ArgumentCaptor<Location> selfDest = ArgumentCaptor.forClass(Location.class);
        verify(mover).teleport(selfDest.capture(), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        assertEquals(-340.5, selfDest.getValue().getX(), 1e-6);
        assertEquals(74.0, selfDest.getValue().getY(), 1e-6);
        assertEquals(-121.5, selfDest.getValue().getZ(), 1e-6);
        drainWorker();

        // Moving another player to coordinates requires allium.tp.others
        cmd.execute(new codes.castled.allium.command.BukkitCommandContext(
                plugin, tpSpec, mover, "tp",
                new String[]{"Target", "-341", "74", "-122"}));
        verify(target, never()).teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(plugin.getMessageManager()).send(mover, codes.castled.allium.message.Messages.NO_PERMISSION);

        // Staff with allium.tp.others can move Target to coordinates
        cmd.execute(new codes.castled.allium.command.BukkitCommandContext(
                plugin, tpSpec, staff, "tp",
                new String[]{"Target", "-341", "74", "-122"}));
        ArgumentCaptor<Location> targetDest = ArgumentCaptor.forClass(Location.class);
        verify(target).teleport(targetDest.capture(), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        assertEquals(-340.5, targetDest.getValue().getX(), 1e-6);
        assertEquals(74.0, targetDest.getValue().getY(), 1e-6);
        assertEquals(-121.5, targetDest.getValue().getZ(), 1e-6);
        drainWorker();
    }

    @Test
    void teleportWarmupAndCooldownBypassDefaultToOpWhilePrivacyBypassesStayExplicit() throws Exception {
        try (var stream = getClass().getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(stream, "plugin.yml must be on classpath");
            YamlConfiguration pluginYml = YamlConfiguration.loadConfiguration(
                    new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8));
            assertEquals("op", pluginYml.getString("permissions.allium.teleport.bypass.warmup.default"));
            assertEquals("op", pluginYml.getString("permissions.allium.teleport.bypass.cooldown.default"));
            for (String type : List.of("there", "tp", "tphere", "tppos", "tpoffline", "top", "bottom",
                    "home", "warp", "tpa", "tpahere", "back", "spawn")) {
                assertEquals("op", pluginYml.getString("permissions.allium.teleport.timer.bypass." + type + ".default"),
                        "timer bypass default for " + type);
                assertEquals("op", pluginYml.getString("permissions.allium.teleport.cooldown.bypass." + type + ".default"),
                        "cooldown bypass default for " + type);
            }
            assertEquals("false", String.valueOf(pluginYml.get("permissions.allium.teleport.bypass.toggle.default")));
            assertEquals("false", String.valueOf(pluginYml.get("permissions.allium.teleport.bypass.ignore.default")));
        }
    }

    @Test
    void vanishedRequesterLooksOfflineOnAcceptDenyAndCancelInvisibleRequests() throws Exception {
        enable();
        when(target.hasPermission("allium.tpaccept")).thenReturn(true);
        when(target.hasPermission("allium.tpdeny")).thenReturn(true);
        when(mover.hasPermission("allium.tpa")).thenReturn(true);

        // 1. Mover requests TP to target while visible
        service.request(mover, target, RequestTracker.Kind.TO_TARGET);
        assertEquals(1, service.pendingRequests());

        // Mover vanishes from target -> accept reports TELEPORT_NO_PENDING (not PLAYER_NOT_FOUND to mover)
        MessagingService messaging = messagingModule.messaging();
        when(messaging.visibleTo(target, mover)).thenReturn(false);
        service.accept(target, null);
        verify(plugin.getMessageManager()).send(target, codes.castled.allium.message.Messages.TELEPORT_NO_PENDING);
        assertEquals(0, service.pendingRequests());

        // 2. Same for deny when requester becomes invisible
        when(messaging.visibleTo(target, mover)).thenReturn(true);
        service.request(mover, target, RequestTracker.Kind.TO_TARGET);
        when(messaging.visibleTo(target, mover)).thenReturn(false);
        service.deny(target, null);
        verify(plugin.getMessageManager(), times(2)).send(target, codes.castled.allium.message.Messages.TELEPORT_NO_PENDING);
        assertEquals(0, service.pendingRequests());

        // 3. cancelInvisibleRequests clears normal-player pending requests without messaging, keeping staff observer request
        when(messaging.visibleTo(target, mover)).thenReturn(true);
        service.request(mover, target, RequestTracker.Kind.TO_TARGET);
        when(staff.hasPermission("allium.tpa")).thenReturn(true);
        service.request(staff, target, RequestTracker.Kind.TO_TARGET);
        assertEquals(2, service.pendingRequests());
        when(messaging.visibleTo(mover, target)).thenReturn(false);
        when(messaging.visibleTo(staff, target)).thenReturn(true);
        service.cancelInvisibleRequests(target);
        assertEquals(1, service.pendingRequests());
    }

    @AfterEach
    void close() throws Exception {
        if (service != null && !disabled) {
            // A failed assertion must not make fixture cleanup repeat a simulated SQL outage.
            doNothing().when(repository).saveHistory(any(UUID.class), any(SavedLocation.class), anyMap());
            rejecting = false;
            service.disable();
        }
    }

    @Test
    void successfulTeleportPersistsTheOriginAndCooldownAfterBukkitSuccess() throws Exception {
        enable();
        Location origin = mover.getLocation();
        long before = System.currentTimeMillis();

        assertTrue(service.teleport(mover, destination(), "home"));

        verify(mover).teleport(eq(destination()), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(repository, never()).saveHistory(any(), any(), anyMap());
        assertTrue(service.historyPending(mover.getUniqueId()));
        assertFalse(service.ready(mover.getUniqueId()));
        drainWorker();

        ArgumentCaptor<SavedLocation> saved = ArgumentCaptor.forClass(SavedLocation.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Long>> cooldowns = ArgumentCaptor.forClass(Map.class);
        verify(repository).saveHistory(eq(mover.getUniqueId()), saved.capture(), cooldowns.capture());
        assertEquals(snapshot(origin), saved.getValue());
        assertTrue(cooldowns.getValue().get("home") >= before + 600_000);
        assertFalse(service.historyPending(mover.getUniqueId()));
        assertTrue(service.ready(mover.getUniqueId()));
        assertFalse(service.teleport(mover, destination(), "home"), "success starts the cooldown");
    }

    @Test
    void targetedBackRequiresItsOwnPermissionAndCommitsOnlyTheMoversHistory() throws Exception {
        Location previous = new Location(world, -20, 70, 4);
        Location origin = mover.getLocation();
        SavedLocation saved = snapshot(previous);
        when(repository.load(mover.getUniqueId(), "back")).thenReturn(Optional.of(saved));
        when(staff.hasPermission("allium.back.others")).thenReturn(false);
        when(mover.hasPermission("allium.silent.bypass")).thenReturn(false);
        enable();
        MessageManager messages = plugin.getMessageManager();

        service.back(staff, mover, true);
        verify(mover, never()).teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(messages).send(staff, Messages.NO_PERMISSION, "{cmd}", "back for others");

        when(staff.hasPermission("allium.back.others")).thenReturn(true);
        service.back(staff, mover, true);
        drainWorker();
        verify(mover).teleport(eq(previous), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(staff, never()).teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        SavedLocation savedOrigin = snapshot(origin);
        verify(repository).saveHistory(eq(mover.getUniqueId()), eq(savedOrigin), anyMap());
        verify(messages).send(staff, Messages.TELEPORT_BACK_OTHER, "{player}", "Mover");
        verify(messages, never()).send(mover, Messages.TELEPORT_BACK);
        verify(messages, never()).send(eq(mover), eq(Messages.TELEPORT_BACK_BY), any(String[].class));
    }

    @Test
    void targetedBackRechecksStaffPermissionAfterWarmup() throws Exception {
        warmup();
        Location previous = new Location(world, -20, 70, 4);
        SavedLocation saved = snapshot(previous);
        when(repository.load(mover.getUniqueId(), "back")).thenReturn(Optional.of(saved));
        when(mover.hasPermission("allium.silent.bypass")).thenReturn(false);
        enable();
        service.back(staff, mover, true);
        when(staff.hasPermission("allium.back.others")).thenReturn(false);
        tickAfterWarmup();
        verify(mover, never()).teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(plugin.getMessageManager()).send(staff, Messages.TELEPORT_INTERRUPTED, "{reason}", "permission changed");
        verify(plugin.getMessageManager(), never()).send(eq(mover), eq(Messages.TELEPORT_WARMUP), any(String[].class));
        verify(repository, never()).saveHistory(any(), any(), anyMap());
    }

    @Test
    void cancelledBukkitTeleportWritesNeitherHistoryNorCooldownAndPreservesBack() throws Exception {
        Location previousBack = new Location(world, -20, 70, 4);
        SavedLocation savedBack = snapshot(previousBack);
        when(repository.load(mover.getUniqueId(), "back")).thenReturn(Optional.of(savedBack));
        enable();
        when(mover.teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN)))
                .thenReturn(false, true, true);

        assertTrue(service.teleport(mover, destination(), "home"));
        drainWorker();

        verify(repository, never()).saveHistory(any(), any(), anyMap());
        assertFalse(service.historyPending(mover.getUniqueId()));
        assertTrue(service.ready(mover.getUniqueId()));
        service.back(mover);
        verify(mover).teleport(eq(previousBack), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        drainWorker();
        assertTrue(service.teleport(mover, destination(), "home"), "a cancelled home must not start its cooldown");
        verify(mover, times(2)).teleport(eq(destination()), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
    }

    @Test
    void backUsesDedicatedSuccessKeyAfterHistoryCommit()throws Exception{
        var previous=snapshot(destination());when(repository.load(mover.getUniqueId(),"back")).thenReturn(Optional.of(previous));enable();service.back(mover);
        verify(plugin.getMessageManager(),never()).send(eq(mover),eq(codes.castled.allium.message.Messages.TELEPORT_BACK),any(String[].class));
        drainWorker();verify(plugin.getMessageManager()).send(eq(mover),eq(codes.castled.allium.message.Messages.TELEPORT_BACK),any(String[].class));
    }

    @Test
    void backOnDeathPermissionReportsBackOnDeathAndUsesDeathReturnMessage() throws Exception {
        enable();
        Location deathSpot = new Location(world, 42, 70, -18, 90, 0);
        Location respawnSpot = new Location(world, 0, 64, 0, 0, 0);
        when(mover.getLocation()).thenReturn(deathSpot, respawnSpot, deathSpot);
        org.bukkit.event.entity.PlayerDeathEvent deathEvent = mock(org.bukkit.event.entity.PlayerDeathEvent.class);
        when(deathEvent.getEntity()).thenReturn(mover);

        service.death(deathEvent);
        drainWorker();
        verify(plugin.getMessageManager()).send(eq(mover), eq(codes.castled.allium.message.Messages.TELEPORT_BACK_ON_DEATH), any(String[].class));

        // First /back returns to death location with TELEPORT_BACK_DEATH
        service.back(mover);
        drainWorker();
        verify(mover).teleport(eq(deathSpot), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(plugin.getMessageManager()).send(eq(mover), eq(codes.castled.allium.message.Messages.TELEPORT_BACK_DEATH), any(String[].class));

        // Second /back returns to respawn spot with ordinary TELEPORT_BACK
        service.back(mover);
        drainWorker();
        verify(plugin.getMessageManager()).send(eq(mover), eq(codes.castled.allium.message.Messages.TELEPORT_BACK), any(String[].class));
    }

    @Test
    void deathWithoutBackOnDeathPermissionDoesNotSaveOrNotifyWhenConfigDisabled() throws Exception {
        when(mover.hasPermission(TeleportService.PERMISSION_BACK_ON_DEATH)).thenReturn(false);
        enable();
        org.bukkit.event.entity.PlayerDeathEvent deathEvent = mock(org.bukkit.event.entity.PlayerDeathEvent.class);
        when(deathEvent.getEntity()).thenReturn(mover);

        service.death(deathEvent);
        drainWorker();
        verify(plugin.getMessageManager(), never()).send(eq(mover), eq(codes.castled.allium.message.Messages.TELEPORT_BACK_ON_DEATH), any(String[].class));
        verify(repository, never()).saveHistory(any(), any(), anyMap());

        service.back(mover);
        verify(plugin.getMessageManager()).send(eq(mover), eq(codes.castled.allium.message.Messages.TELEPORT_NO_BACK), any(String[].class));
    }
    @Test
    void deathWithoutBedUsesPersistedSpawnWithExactHeightAndRotation() throws Exception {
        Location point = new Location(world, 12.25, 66.5, -10.25, 45, 20);
        doReturn(Optional.of(snapshot(point))).when(repository).load(TeleportService.SERVER, "spawn");
        enable();
        var respawn = mock(org.bukkit.event.player.PlayerRespawnEvent.class);
        when(respawn.getPlayer()).thenReturn(mover);
        when(respawn.getRespawnReason()).thenReturn(org.bukkit.event.player.PlayerRespawnEvent.RespawnReason.DEATH);

        service.respawn(respawn);
        verify(respawn).setRespawnLocation(point);

        reset(respawn);
        when(respawn.getRespawnReason()).thenReturn(org.bukkit.event.player.PlayerRespawnEvent.RespawnReason.DEATH);
        when(respawn.isAnchorSpawn()).thenReturn(true);
        service.respawn(respawn);
        verify(respawn, never()).setRespawnLocation(any());
    }

    @Test
    void primaryGroupSpawnOverridesDefaultForDeathAndSpawnCommand() throws Exception {
        Location point = destination();
        doReturn(Optional.of(snapshot(new Location(world, 1, 64, 1)))).when(repository).load(TeleportService.SERVER, "spawn");
        doReturn(Map.of("vip", snapshot(point))).when(repository).loadGroupSpawns();
        enable();
        when(server.getWorlds()).thenReturn(List.of(world));
        var respawn = mock(org.bukkit.event.player.PlayerRespawnEvent.class);
        when(respawn.getPlayer()).thenReturn(mover);
        when(respawn.getRespawnReason()).thenReturn(org.bukkit.event.player.PlayerRespawnEvent.RespawnReason.DEATH);
        try (var groups = mockStatic(codes.castled.allium.text.PlayerMeta.class)) {
            groups.when(() -> codes.castled.allium.text.PlayerMeta.primaryGroup(plugin, mover)).thenReturn("VIP");
            service.respawn(respawn);
            service.spawn(mover);
            drainWorker();
        }
        verify(respawn).setRespawnLocation(point);
        verify(mover).teleport(eq(point), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
    }

    @Test
    void groupWriteKeepsTheDefaultSpawnSlot() throws Exception {
        enable();
        when(mover.hasPermission("allium.setspawn")).thenReturn(true);
        service.setSpawn(mover, "VIP");
        drainWorker();
        verify(repository).save(eq(TeleportService.SERVER), eq("spawn:vip"), any(SavedLocation.class));
        verify(repository, never()).save(eq(TeleportService.SERVER), eq("spawn"), any(SavedLocation.class));
    }

    @Test
    void thereReportsTheLandingSpotInsteadOfTheCommandName() throws Exception {
        enable();
        service.forceLocation(mover, mover, destination(), "there");
        drainWorker();
        verify(plugin.getMessageManager()).send(mover, codes.castled.allium.message.Messages.TELEPORT_THERE,
                "{x}", "1.0", "{y}", "64.0", "{z}", "2.0", "{world}", "world");
        verify(plugin.getMessageManager(), never()).send(eq(mover), eq(codes.castled.allium.message.Messages.TELEPORT_SUCCESS), any(String[].class));
    }

    @Test
    void thereOnAnotherPlayerTellsTheSenderAndTheMover() throws Exception {
        enable();
        service.forceLocation(staff, mover, destination(), "there");
        drainWorker();
        verify(plugin.getMessageManager()).send(mover, codes.castled.allium.message.Messages.TELEPORT_THERE_TARGET,
                "{x}", "1.0", "{y}", "64.0", "{z}", "2.0", "{world}", "world", "{player}", "Staff");
        verify(plugin.getMessageManager()).send(staff, codes.castled.allium.message.Messages.TELEPORT_THERE_SENT,
                "{x}", "1.0", "{y}", "64.0", "{z}", "2.0", "{world}", "world", "{player}", "Mover");
    }

    @Test
    void staffSummonSkipsTheRecipientsMovementTimer() throws Exception {
        config.set("teleport.warmup-seconds", 10);
        enable();
        service.force(staff, mover, staff, "tphere");
        service.move(new org.bukkit.event.player.PlayerMoveEvent(mover, mover.getLocation(), destination()));
        drainWorker();
        verify(mover).teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(plugin.getMessageManager()).send(staff, codes.castled.allium.message.Messages.TELEPORT_HERE_SUCCESS,
                "{player}", "Mover");
    }

    @Test
    void tphereTellsTheMoverWhoBroughtThemAndConfirmsToTheActor() throws Exception {
        enable();
        service.force(staff, mover, staff, "tphere");
        drainWorker();
        verify(plugin.getMessageManager()).send(mover, codes.castled.allium.message.Messages.TELEPORT_HERE_TARGET,
                "{player}", "Staff", "{target}", "Staff");
        verify(plugin.getMessageManager()).send(staff, codes.castled.allium.message.Messages.TELEPORT_HERE_SUCCESS,
                "{player}", "Mover");
        verify(plugin.getMessageManager(), never()).send(eq(mover), eq(codes.castled.allium.message.Messages.TELEPORT_SUCCESS), any(String[].class));
    }

    @Test
    void hereWithoutAPlayerReportsCoordinates() throws Exception {
        enable();
        service.forceLocation(mover, mover, mover.getLocation(), "tphere");
        drainWorker();
        verify(plugin.getMessageManager()).send(mover, codes.castled.allium.message.Messages.TELEPORT_POSITION,
                "{x}", "1.0", "{y}", "64.0", "{z}", "2.0", "{world}", "world");
    }

    @Test
    void spawnUsesDedicatedSuccessKey()throws Exception{
        when(server.getWorlds()).thenReturn(List.of(world));when(world.getSpawnLocation()).thenReturn(destination());enable();service.spawn(mover);drainWorker();
        verify(plugin.getMessageManager()).send(eq(mover),eq(codes.castled.allium.message.Messages.SPAWN_TELEPORT),any(String[].class));
    }

    @Test
    void acceptRechecksRecipientPolicyInsteadOfTrustingTheOriginalRequest() throws Exception {
        enable();
        service.request(mover, target, RequestTracker.Kind.TO_TARGET);
        assertEquals(1, service.pendingRequests());
        when(preferences.acceptance(target.getUniqueId(), PreferenceKey.ACCEPT_TELEPORT_REQUESTS))
                .thenReturn(PreferenceSessions.Acceptance.REFUSES);

        service.accept(target, mover);
        drainWorker();

        assertEquals(0, service.pendingRequests());
        verify(mover, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        verify(repository, never()).saveHistory(any(), any(), anyMap());
    }

    @Test
    void separateIssuingStaffQuitCancelsTheMoversWarmup() throws Exception {
        warmup();
        enable();
        service.force(staff, mover, target, "tp");
        assertTrue(service.warming(mover.getUniqueId()));
        PlayerQuitEvent quit = mock(PlayerQuitEvent.class);
        when(quit.getPlayer()).thenReturn(staff);

        service.quit(quit);
        assertFalse(service.warming(mover.getUniqueId()));
        tickAfterWarmup();
        drainWorker();

        verify(mover, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        verify(repository, never()).saveHistory(any(), any(), anyMap());
    }

    @Test
    void rejectedHistoryRemainsABarrierAcrossReconnectUntilItIsSaved() throws Exception {
        enable();
        clearInvocations(repository);
        rejecting = true;
        assertTrue(service.teleport(mover, destination(), "home"));
        assertTrue(service.historyPending(mover.getUniqueId()));
        assertFalse(service.ready(mover.getUniqueId()));
        Player reconnect = player("Mover", mover.getUniqueId());
        join(reconnect);

        assertTrue(service.historyPending(mover.getUniqueId()));
        assertFalse(service.ready(reconnect.getUniqueId()));
        assertFalse(service.teleport(reconnect, destination(), "spawn"));
        verify(repository, never()).load(eq(mover.getUniqueId()), eq("back"));
        verify(repository, never()).loadCooldowns(mover.getUniqueId());

        rejecting = false;
        join(reconnect);
        assertEquals(1, worker.size(), "retry history before submitting a SQL load");
        drainWorker();
        assertFalse(service.historyPending(reconnect.getUniqueId()));
        assertFalse(service.ready(reconnect.getUniqueId()), "the new session still needs its load");
        assertFalse(later.isEmpty());
        later.removeFirst().run();
        drainWorker();
        assertTrue(service.ready(reconnect.getUniqueId()));
        var order = inOrder(repository);
        order.verify(repository).saveHistory(eq(reconnect.getUniqueId()), any(), anyMap());
        order.verify(repository).load(reconnect.getUniqueId(), "back");
        order.verify(repository).loadCooldowns(reconnect.getUniqueId());
    }

    @Test
    void setOfflineCapturesPositionBeforeLookupAndConfirmsOnlyAfterSaving() throws Exception {
        enable();
        UUID id = offlineFixture();
        var lookup = new CompletableFuture<Optional<NameCache.Entry>>();
        when(plugin.getPlayerNames().resolve("Departed")).thenReturn(lookup);
        SavedLocation point = snapshot(staff.getLocation());
        service.setOffline(staff, "Departed");
        when(staff.getLocation()).thenReturn(destination());
        lookup.complete(Optional.of(new NameCache.Entry(id, "Departed", 1)));
        verify(repository, never()).save(any(), anyString(), any());
        verify(plugin.getMessageManager(), never()).send(eq(staff), eq(Messages.TELEPORT_OFFLINE_SET), any(String[].class));
        drainWorker();
        verify(repository).save(id, "join", point);
        verify(repository, never()).save(eq(id), eq("logout"), any());
        verify(plugin.getMessageManager()).send(eq(staff), eq(Messages.TELEPORT_OFFLINE_SET), any(String[].class));
    }

    @Test
    void setOfflineRejectsUnknownPlayersAndRechecksOnlineStatusAndPermissionAfterLookup() throws Exception {
        enable();
        UUID id = offlineFixture();
        when(plugin.getPlayerNames().resolve("Unknown")).thenReturn(CompletableFuture.completedFuture(Optional.empty()));
        service.setOffline(staff, "Unknown");
        var lookup = new CompletableFuture<Optional<NameCache.Entry>>();
        when(plugin.getPlayerNames().resolve("Departed")).thenReturn(lookup);
        service.setOffline(staff, "Departed");
        when(staff.hasPermission("allium.tp.offline.set")).thenReturn(false);
        lookup.complete(Optional.of(new NameCache.Entry(id, "Departed", 1)));
        verify(plugin.getMessageManager()).send(staff, Messages.NO_PERMISSION);
        when(staff.hasPermission("allium.tp.offline.set")).thenReturn(true);
        var reconnect = new CompletableFuture<Optional<NameCache.Entry>>();
        when(plugin.getPlayerNames().resolve("Departed")).thenReturn(reconnect);
        service.setOffline(staff, "Departed");
        join(player("NewName", id));
        reconnect.complete(Optional.of(new NameCache.Entry(id, "Departed", 1)));
        drainWorker();
        verify(plugin.getMessageManager(), times(2)).send(staff, Messages.TELEPORT_OFFLINE_REQUIRED);
        verify(repository, never()).save(any(), eq("join"), any());
    }

    private Player assignedLogin() throws Exception {
        UUID id = UUID.randomUUID();
        when(server.getConsoleSender()).thenReturn(mock(org.bukkit.command.ConsoleCommandSender.class));
        SavedLocation point = snapshot(destination());
        when(repository.load(id, "join")).thenReturn(Optional.of(point));
        Player recipient = player("Departed", id);
        join(recipient);
        return recipient;
    }

    @Test
    void loginSkipsWarmupAndPreferencesAndKeepsBackAndLogoutIntact() throws Exception {
        config.set("teleport.warmup-seconds", 10);
        when(preferences.isEnabled()).thenReturn(false);
        enable();
        verify(repository, never()).load(any(), eq("join")); // Enabling with players online is not a login.
        Player recipient = assignedLogin();
        UUID id = recipient.getUniqueId();
        drainWorker();
        verify(recipient).teleport(destination(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        verify(repository).removeIfUnchanged(id, "join", snapshot(destination()));
        verify(repository, never()).saveHistory(eq(id), any(), anyMap());
        verify(repository, never()).save(eq(id), anyString(), any());
        assertTrue(service.assignedArrival(recipient).orElseThrow().toCompletableFuture().getNow(false));
        assertFalse(service.warming(id));
    }

    @Test
    void cancelledArrivalStaysQueuedUntilASuccessfulLogin() throws Exception {
        enable();
        Player first = assignedLogin();
        UUID id = first.getUniqueId();
        when(first.teleport(destination(), PlayerTeleportEvent.TeleportCause.PLUGIN)).thenReturn(false);
        drainWorker();
        verify(first).teleport(destination(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        verify(repository, never()).removeIfUnchanged(any(), anyString(), any());
        assertFalse(service.assignedArrival(first).orElseThrow().toCompletableFuture().getNow(true));
        Player next = player("Departed", id);
        join(next);
        drainWorker();
        assertTrue(service.assignedArrival(first).isEmpty());
        verify(next).teleport(destination(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        verify(repository).removeIfUnchanged(id, "join", snapshot(destination()));
    }

    @Test
    void loginDefersToModerationAndNeverConsumesAnUnavailableWorld() throws Exception {
        enable();
        var module = mock(ModerationModule.class);
        var discipline = mock(DisciplineService.class);
        when(modules.getModule("moderation")).thenReturn(module);
        when(module.isEnabled()).thenReturn(true);
        when(module.discipline()).thenReturn(discipline);
        Player jailed = assignedLogin();
        when(discipline.jailed(jailed.getUniqueId())).thenReturn(true);
        Player frozen = assignedLogin();
        when(discipline.isFrozen(frozen.getUniqueId())).thenReturn(true);
        Player waiting = assignedLogin();
        drainWorker();
        assertFalse(service.assignedArrival(waiting).orElseThrow().toCompletableFuture().isDone());
        when(discipline.ready(waiting.getUniqueId())).thenReturn(true);
        when(server.getWorld(world.getUID())).thenReturn(null);
        later.removeFirst().run();
        drainWorker();
        for (Player player : List.of(jailed, frozen, waiting)) {
            verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
            assertFalse(service.assignedArrival(player).orElseThrow().toCompletableFuture().getNow(true));
        }
        verify(repository, never()).removeIfUnchanged(any(), anyString(), any());
    }

    private UUID offlineFixture()throws Exception{
        UUID id=UUID.randomUUID();var names=mock(codes.castled.allium.naming.PlayerNameService.class);when(plugin.getPlayerNames()).thenReturn(names);
        when(names.resolve("Departed")).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(Optional.of(new codes.castled.allium.naming.NameCache.Entry(id,"Departed",1))));
        SavedLocation point=snapshot(destination());when(repository.load(id,"logout")).thenReturn(Optional.of(point));return id;
    }
    @Test void offlineReadsOnWorkerAndUsesHistoryWithDedicatedAcknowledgement()throws Exception{
        enable();UUID id=offlineFixture();clearInvocations(repository);service.offline(mover,"Departed");
        verify(repository,never()).load(id,"logout");drainWorker();
        verify(mover).teleport(argThat((Location p)->p.getX()==100&&p.getZ()==-30),eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(repository).saveHistory(eq(mover.getUniqueId()),any(),argThat(v->v.containsKey("tpoffline")));
        verify(plugin.getMessageManager()).send(mover,codes.castled.allium.message.Messages.TELEPORT_OFFLINE_SUCCESS,"{target}","Departed");
    }
    @Test void offlineMissingAndUnloadedWorldNeverMoveOrWriteHistory()throws Exception{
        enable();UUID id=offlineFixture();when(repository.load(id,"logout")).thenReturn(Optional.empty());service.offline(mover,"Departed");drainWorker();
        when(repository.load(id,"logout")).thenReturn(Optional.of(new SavedLocation(UUID.randomUUID(),"missing",1,2,3,0,0)));service.offline(mover,"Departed");drainWorker();
        verify(mover,never()).teleport(any(Location.class),any(PlayerTeleportEvent.TeleportCause.class));verify(repository,never()).saveHistory(any(),any(),any());
    }
    @Test void offlineTargetJoiningThenLeavingDuringReadInvalidatesSnapshot()throws Exception{
        enable();UUID id=offlineFixture();service.offline(mover,"Departed");Player live=player("Departed",id);join(live);online.remove(id);drainWorker();
        verify(mover,never()).teleport(any(Location.class),any(PlayerTeleportEvent.TeleportCause.class));
    }
    @Test void offlineWarmupRechecksPermissionAndTargetIncarnation()throws Exception{
        warmup();enable();UUID id=offlineFixture();service.offline(mover,"Departed");drainWorker();assertTrue(service.warming(mover.getUniqueId()));
        Player live=player("Departed",id);join(live);online.remove(id);tickAfterWarmup();drainWorker();assertFalse(service.warming(mover.getUniqueId()));
        service.offline(mover,"Departed");drainWorker();when(mover.hasPermission("allium.tp.offline")).thenReturn(false);tickAfterWarmup();drainWorker();
        verify(mover,never()).teleport(any(Location.class),any(PlayerTeleportEvent.TeleportCause.class));
    }
    @Test void cancelAndReconnectFenceLateOfflineReplies()throws Exception{
        enable();offlineFixture();service.offline(mover,"Departed");service.cancel(mover);drainWorker();
        service.offline(mover,"Departed");Player reconnect=player("Mover",mover.getUniqueId());join(reconnect);drainWorker();
        verify(mover,never()).teleport(any(Location.class),any(PlayerTeleportEvent.TeleportCause.class));verify(reconnect,never()).teleport(any(Location.class),any(PlayerTeleportEvent.TeleportCause.class));
    }
    @Test void offlineQueueRejectionAndStorageFailureLeaveNoStuckBusyState()throws Exception{
        enable();UUID id=offlineFixture();rejecting=true;service.offline(mover,"Departed");rejecting=false;
        when(repository.load(id,"logout")).thenThrow(new java.sql.SQLException("test"));service.offline(mover,"Departed");drainWorker();
        SavedLocation point=snapshot(destination());doReturn(Optional.of(point)).when(repository).load(id,"logout");service.offline(mover,"Departed");drainWorker();verify(mover).teleport(any(Location.class),eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
    }
    @Test void offlinePermissionAndModuleAreCheckedAtServiceAdmission()throws Exception{
        enable();var names=mock(codes.castled.allium.naming.PlayerNameService.class);when(plugin.getPlayerNames()).thenReturn(names);
        when(mover.hasPermission("allium.tp.offline")).thenReturn(false);service.offline(mover,"Departed");verifyNoInteractions(names);
        when(mover.hasPermission("allium.tp.offline")).thenReturn(true);config.set("modules.teleport",false);service.offline(mover,"Departed");verifyNoInteractions(names);
    }
    @Test void offlinePendingReadRefusesDuplicateAndOtherTeleport()throws Exception{
        enable();offlineFixture();service.offline(mover,"Departed");service.offline(mover,"Departed");assertFalse(service.teleport(mover,destination(),"home"));drainWorker();
        verify(plugin.getPlayerNames(),times(1)).resolve("Departed");verify(mover,times(1)).teleport(any(Location.class),eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
    }
    @Test void quitSnapshotsLogoutBeforeAsyncSaveAndCleanShutdownSavesOnlinePlayers()throws Exception{
        enable();clearInvocations(repository);var event=mock(PlayerQuitEvent.class);when(event.getPlayer()).thenReturn(target);service.quit(event);
        verify(repository,never()).save(eq(target.getUniqueId()),eq("logout"),any());drainWorker();verify(repository).save(eq(target.getUniqueId()),eq("logout"),argThat(p->p.x()==1&&p.y()==64));
        service.disable();disabled=true;verify(repository).save(eq(mover.getUniqueId()),eq("logout"),any());
    }
    @Test void arrivalPvpGraceBlocksInboundOutboundAndProjectilePvpWithoutBlockingNonPvp() {
        config.set("teleport.arrival-pvp-grace-seconds", 5);
        enable();
        MessageManager messages = plugin.getMessageManager();
        assertFalse(service.hasArrivalPvpGrace(mover.getUniqueId()));
        assertTrue(service.teleport(mover, destination(), "home"));
        drainWorker();
        assertTrue(service.hasArrivalPvpGrace(mover.getUniqueId()));

        // Inbound melee PvP blocked
        var inbound = mock(org.bukkit.event.entity.EntityDamageByEntityEvent.class);
        when(inbound.getEntity()).thenReturn(mover);
        when(inbound.getDamager()).thenReturn(target);
        service.guardArrivalPvp(inbound);
        verify(inbound).setCancelled(true);
        verify(messages).send(target, Messages.TELEPORT_ARRIVAL_PVP_TARGET, "{player}", mover.getName());

        // Inbound projectile PvP blocked
        var arrow = mock(org.bukkit.entity.Projectile.class);
        when(arrow.getShooter()).thenReturn(target);
        var projectileHit = mock(org.bukkit.event.entity.EntityDamageByEntityEvent.class);
        when(projectileHit.getEntity()).thenReturn(mover);
        when(projectileHit.getDamager()).thenReturn(arrow);
        service.guardArrivalPvp(projectileHit);
        verify(projectileHit).setCancelled(true);

        // Outbound PvP blocked while protected
        var outbound = mock(org.bukkit.event.entity.EntityDamageByEntityEvent.class);
        when(outbound.getEntity()).thenReturn(target);
        when(outbound.getDamager()).thenReturn(mover);
        service.guardArrivalPvp(outbound);
        verify(outbound).setCancelled(true);
        verify(messages).send(mover, Messages.TELEPORT_ARRIVAL_PVP_SELF);

        // Self-damage and non-player mob damage are NOT blocked
        var selfDamage = mock(org.bukkit.event.entity.EntityDamageByEntityEvent.class);
        when(selfDamage.getEntity()).thenReturn(mover);
        when(selfDamage.getDamager()).thenReturn(mover);
        service.guardArrivalPvp(selfDamage);
        verify(selfDamage, never()).setCancelled(true);

        var mob = mock(org.bukkit.entity.Zombie.class);
        var mobHit = mock(org.bukkit.event.entity.EntityDamageByEntityEvent.class);
        when(mobHit.getEntity()).thenReturn(mover);
        when(mobHit.getDamager()).thenReturn(mob);
        service.guardArrivalPvp(mobHit);
        verify(mobHit, never()).setCancelled(true);

        // Death clears arrival grace
        var deathEvent = mock(PlayerDeathEvent.class);
        when(deathEvent.getEntity()).thenReturn(mover);
        service.death(deathEvent);
        assertFalse(service.hasArrivalPvpGrace(mover.getUniqueId()));
    }
    @Test void cancelWithOptionalPlayerNarrowsRequestsAndWarmupsAndNotifiesPeer() {
        warmup();
        enable();
        MessageManager messages = plugin.getMessageManager();
        Player third = player("Third", UUID.randomUUID());
        join(third);
        drainWorker();

        // mover -> target, and third -> mover
        service.request(mover, target, RequestTracker.Kind.TO_TARGET);
        service.request(third, mover, RequestTracker.Kind.TO_TARGET);
        assertEquals(2, service.pendingRequests());

        // Narrowing cancel to 'target' cancels only mover <-> target and notifies target, leaving third -> mover intact
        service.cancel(mover, target);
        assertEquals(1, service.pendingRequests());
        verify(messages).send(mover, Messages.TELEPORT_REQUEST_CANCELLED);
        verify(messages).send(target, Messages.TELEPORT_REQUEST_CANCELLED);
        verify(messages, never()).send(third, Messages.TELEPORT_REQUEST_CANCELLED);

        // Unrelated player's /home warmup cannot be cancelled by another player via /tpcancel <player>
        service.teleport(target, destination(), "home");
        assertTrue(service.warming(target.getUniqueId()));
        service.cancel(mover, target);
        assertTrue(service.warming(target.getUniqueId()));

        // Cancelling incoming request from 'third' by target name works and notifies third
        service.cancel(mover, third);
        assertEquals(0, service.pendingRequests());
        verify(messages).send(third, Messages.TELEPORT_REQUEST_CANCELLED);

        // Accepted request warmup between third and mover can be cancelled by mover targeting third
        service.request(third, mover, RequestTracker.Kind.TO_TARGET);
        service.accept(mover, third);
        assertTrue(service.warming(third.getUniqueId()));
        service.cancel(mover, third);
        assertFalse(service.warming(third.getUniqueId()));
    }
    @Test void worldCommandListsAccessibleWorldsResolvesEnvironmentsAndEnforcesTravelPolicy() throws Exception {
        World nether = mock(World.class);
        UUID netherId = UUID.randomUUID();
        Location netherSpawn = new Location(nether, 12.5, 64, -8.5);
        when(nether.getUID()).thenReturn(netherId);
        when(nether.getName()).thenReturn("world_nether");
        when(nether.getEnvironment()).thenReturn(World.Environment.NETHER);
        when(nether.getSpawnLocation()).thenReturn(netherSpawn);
        when(server.getWorld(netherId)).thenReturn(nether);

        World restricted = mock(World.class);
        UUID restrictedId = UUID.randomUUID();
        when(restricted.getUID()).thenReturn(restrictedId);
        when(restricted.getName()).thenReturn("restricted");
        when(restricted.getEnvironment()).thenReturn(World.Environment.NORMAL);
        when(restricted.getSpawnLocation()).thenReturn(new Location(restricted, 0, 64, 0));
        when(server.getWorld(restrictedId)).thenReturn(restricted);

        when(world.getEnvironment()).thenReturn(World.Environment.NORMAL);
        when(server.getWorlds()).thenReturn(List.of(world, nether, restricted));

        // Deny mover access to "restricted" world
        when(mover.hasPermission("allium.worlds.restricted")).thenReturn(false);
        when(mover.isPermissionSet("allium.worlds.restricted")).thenReturn(true);
        when(mover.hasPermission("allium.world.others")).thenReturn(false);

        enable();
        MessageManager messages = plugin.getMessageManager();

        // Exact case-insensitive lookup and environment shorthand resolution
        assertSame(nether, service.resolveWorld("WORLD_NETHER"));
        assertSame(nether, service.resolveWorld("nether"));
        assertSame(world, service.resolveWorld("overworld"));
        assertNull(service.resolveWorld("missing_world"));

        // accessibleWorlds and /world listing hide worlds the player cannot enter
        assertEquals(List.of("world", "world_nether"), service.accessibleWorlds(mover));
        assertEquals(List.of("restricted", "world", "world_nether"), service.accessibleWorlds(staff));
        service.listWorlds(mover);
        verify(messages).send(mover, Messages.TELEPORT_WORLD_LIST, "{worlds}", "world, world_nether");

        // Denied world is refused before teleporting
        service.world(mover, mover, restricted);
        verify(messages).send(mover, Messages.WORLD_ACCESS_DENIED, "{world}", "restricted");
        verify(mover, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));

        // Moving another player requires allium.world.others
        service.world(mover, target, nether);
        verify(messages).send(mover, Messages.NO_PERMISSION);

        // Allowed world teleports through the full TeleportService pipeline
        when(mover.getWorld()).thenReturn(nether);
        when(mover.getLocation()).thenReturn(netherSpawn.clone());
        service.world(mover, mover, nether);
        drainWorker();
        verify(mover).teleport(eq(netherSpawn), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
        verify(messages).send(mover, Messages.TELEPORT_WORLD_SUCCESS, "{world}", "world_nether");

        // Warmup rechecks world access permission before committing
        warmup();
        assertTrue(service.reloadSettings());
        clearInvocations(mover);
        when(mover.hasPermission("allium.worlds.world_nether")).thenReturn(true);
        service.world(mover, mover, nether);
        assertTrue(service.warming(mover.getUniqueId()));
        when(mover.hasPermission("allium.worlds.world_nether")).thenReturn(false);
        when(mover.isPermissionSet("allium.worlds.world_nether")).thenReturn(true);
        tickAfterWarmup();
        assertFalse(service.warming(mover.getUniqueId()));
        verify(mover, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
    }
    private Player player(String name, UUID id) {
        Player player = mock(Player.class);
        when(player.getName()).thenReturn(name);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getWorld()).thenReturn(world);
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(anyString())).thenAnswer(call -> granted.contains(call.<String>getArgument(0))
                || !((String) call.getArgument(0)).contains(".bypass.") && !((String) call.getArgument(0)).contains(".timer.move.")
                && !"allium.vanish.see".equals(call.getArgument(0)));
        when(player.canSee(any(Player.class))).thenReturn(true);
        when(player.getMetadata(anyString())).thenReturn(List.of());
        when(player.getLocation()).thenAnswer(call -> new Location(world, 1, 64, 2, 35, -10));
        when(player.teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN))).thenReturn(true);
        online.put(id, player);
        return player;
    }

    private void enable() {
        service = new TeleportService(plugin, repository, io, safety);
        service.enable();
        drainWorker();
        assertTrue(service.ready(mover.getUniqueId()));
        assertTrue(service.ready(target.getUniqueId()));
        assertTrue(service.ready(staff.getUniqueId()));
    }

    private void warmup() {
        config.set("teleport.warmup-seconds", 0.001);
    }

    private void tickAfterWarmup() throws InterruptedException {
        // Only the public warmup timer observes wall-clock time; storage retries are driven separately.
        Thread.sleep(10);
        assertTrue(tick.getAsBoolean());
    }

    private void drainWorker() {
        for (int i = 0; i < 50 && !worker.isEmpty(); i++) worker.removeFirst().run();
        assertTrue(worker.isEmpty(), "worker work must remain bounded");
    }

    private void join(Player player) {
        PlayerJoinEvent event = mock(PlayerJoinEvent.class);
        when(event.getPlayer()).thenReturn(player);
        service.join(event);
    }

    private Location destination() {
        return new Location(world, 100, 75, -30, -50, 15);
    }

    private SavedLocation snapshot(Location location) {
        return new SavedLocation(world.getUID(), world.getName(), location.getX(), location.getY(), location.getZ(),
                location.getYaw(), location.getPitch());
    }
}
