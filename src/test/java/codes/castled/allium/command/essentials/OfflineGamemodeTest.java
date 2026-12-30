package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandRenderer;
import codes.castled.allium.command.spec.CommandFamilyPolicy;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.naming.NameCache;
import codes.castled.allium.naming.PlayerNameService;
import codes.castled.allium.player.PendingGamemodes;
import codes.castled.allium.scheduler.BoundedPools;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OfflineGamemodeTest {
    private final PluginStart plugin = mock(PluginStart.class);
    private final Server server = mock(Server.class);
    private final PlayerNameService names = mock(PlayerNameService.class);
    private final MessageManager messages = mock(MessageManager.class);
    private final ConsoleCommandSender staff = mock(ConsoleCommandSender.class);
    private final Command command = mock(Command.class);
    private final NameCache.Entry alex = new NameCache.Entry(UUID.randomUUID(), "Alex", 1L);
    private final Player player = mock(Player.class);
    private final LinkedBlockingQueue<Runnable> ticks = new LinkedBlockingQueue<>();
    private PendingGamemodes pending;
    private BukkitCommandRenderer renderer;
    private GameMode current = GameMode.SURVIVAL;

    @BeforeEach
    void setUp(@TempDir Path dir) {
        TaskScheduler scheduler = mock(TaskScheduler.class);
        when(scheduler.boundedPool(anyString(), anyInt(), anyInt()))
                .thenAnswer(call -> BoundedPools.create("Test-Gamemodes", 1, 16));
        when(scheduler.runOnServer(any())).thenAnswer(call -> {
            ticks.add(call.getArgument(0));
            return mock(TaskHandle.class);
        });
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getPlayerNames()).thenReturn(names);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(staff.hasPermission(anyString())).thenReturn(true);
        when(names.resolve("Alex")).thenReturn(CompletableFuture.completedFuture(Optional.of(alex)));
        when(player.getUniqueId()).thenReturn(alex.uuid());
        when(player.getName()).thenReturn("Alex");
        when(player.isOnline()).thenReturn(true);
        when(player.getGameMode()).thenAnswer(call -> current);
        doAnswer(call -> { current = call.getArgument(0); return null; }).when(player).setGameMode(any());
        var policy = new CommandFamilyPolicy();
        policy.registerSpecs(List.of(CoreCommandSpecs.GAMEMODE));
        policy.initializeStartup(List.of());
        pending = PendingGamemodes.start(plugin);
        renderer = new BukkitCommandRenderer(plugin, policy, new GamemodeCommand(plugin, pending));
    }

    @AfterEach
    void tearDown() {
        if (pending != null) pending.close();
    }

    private void tick() throws InterruptedException {
        Runnable task = ticks.poll(3, TimeUnit.SECONDS);
        assertNotNull(task, "expected the next owner-thread callback");
        task.run();
    }

    @Test
    void queuedAliasSurvivesRestartAndIsConsumedOnlyOnceByUuid() throws Exception {
        Player similar = mock(Player.class);
        when(server.getPlayer("Alex")).thenReturn(similar);
        renderer.onCommand(staff, command, "gmc", new String[]{"Alex", "-s"});
        tick();
        tick();
        verify(similar, never()).setGameMode(any());
        verify(messages).send(staff, Messages.GAMEMODE_QUEUED, "{player}", "Alex", "{mode}", "Creative");
        pending.close();
        pending = PendingGamemodes.start(plugin);
        when(player.getName()).thenReturn("Renamed");
        assertTrue(pending.has(alex.uuid()));
        pending.onJoin(new PlayerJoinEvent(player, ""));
        assertEquals(GameMode.CREATIVE, current);
        verify(messages, never()).send(eq(player), any(Messages.class), any(String[].class));
        pending.close();
        pending = PendingGamemodes.start(plugin);
        assertFalse(pending.has(alex.uuid()));
        current = GameMode.SURVIVAL;
        pending.onJoin(new PlayerJoinEvent(player, ""));
        assertEquals(GameMode.SURVIVAL, current);
    }

    @ParameterizedTest
    @ValueSource(strings = {"allium.gamemode", "allium.gamemode.others", "allium.gamemode.offline",
            "allium.gamemode.spectator", "allium.silent"})
    void checksPermissionsBeforeLookingUpNames(String denied) {
        when(staff.hasPermission(denied)).thenReturn(false);
        renderer.onCommand(staff, command, "gmsp", new String[]{"Alex", "-s"});
        verify(names, never()).resolve(anyString());
        assertFalse(pending.has(alex.uuid()));
    }

    @Test
    void onlyOfflineStaffSeeKnownNamesInCompletions() {
        when(names.complete(staff, "al", PlayerNameService.COMPLETION_LIMIT)).thenReturn(List.of("Alex"));
        assertEquals(List.of("Alex"), renderer.onTabComplete(staff, command, "gms", new String[]{"al"}));
        when(staff.hasPermission("allium.gamemode.offline")).thenReturn(false);
        assertEquals(List.of(), renderer.onTabComplete(staff, command, "gm", new String[]{"survival", "al"}));
    }

    @Test
    void delayedLookupCannotOverwriteNewerModeAndBypassSeesWhoActed() throws Exception {
        var older = new CompletableFuture<Optional<NameCache.Entry>>();
        when(names.resolve("alex")).thenReturn(older);
        renderer.onCommand(staff, command, "gamemode", new String[]{"creative", "alex"});
        renderer.onCommand(staff, command, "gm", new String[]{"2", "Alex", "-s"});
        tick();
        tick();
        older.complete(Optional.of(alex));
        tick();
        when(player.hasPermission("allium.silent.bypass")).thenReturn(true);
        pending.onJoin(new PlayerJoinEvent(player, ""));
        assertEquals(GameMode.ADVENTURE, current);
        verify(messages).send(player, Messages.GAMEMODE_SELF_BY, "{mode}", "Adventure", "{staff}", "Console");
    }

    @Test
    void checksPermissionsAgainAfterLookupAndRejectsUnknownNames() throws Exception {
        renderer.onCommand(staff, command, "gmsp", new String[]{"Alex"});
        when(staff.hasPermission("allium.gamemode.others")).thenReturn(false);
        tick();
        assertFalse(pending.has(alex.uuid()));
        when(staff.hasPermission("allium.gamemode.others")).thenReturn(true);
        when(names.resolve("Unknown")).thenReturn(CompletableFuture.completedFuture(Optional.empty()));
        renderer.onCommand(staff, command, "gmsp", new String[]{"Unknown"});
        tick();
        verify(messages).sendByKey(staff, "error.player-not-found", "{player}", "Unknown");
        assertTrue(ticks.isEmpty());
    }

    @Test
    void aLiveNameReusedByAnotherAccountIsNeverTargeted() throws Exception {
        renderer.onCommand(staff, command, "gmc", new String[]{"Alex"});
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(server.getPlayerExact("Alex")).thenReturn(player);
        tick();
        verify(player, never()).setGameMode(any());
        assertFalse(pending.has(alex.uuid()));
    }

    @Test
    void hiddenPlayerIsNotAnOfflineFallback() {
        Player viewer = mock(Player.class);
        when(viewer.hasPermission(anyString())).thenReturn(true);
        when(viewer.hasPermission("allium.vanish.see")).thenReturn(false);
        var vanished = mock(org.bukkit.metadata.MetadataValue.class);
        when(vanished.asBoolean()).thenReturn(true);
        doReturn(List.of(vanished)).when(player).getMetadata("vanished");
        when(server.getPlayerExact("Alex")).thenReturn(player);
        renderer.onCommand(viewer, command, "gmc", new String[]{"Alex"});
        verify(names, never()).resolve(anyString());
        verify(player, never()).setGameMode(any());
        verify(messages).sendByKey(viewer, "error.player-not-found", "{player}", "Alex");
    }

    @Test
    void playerJoiningDuringLookupReceivesModeImmediatelyAndClearsEarlierPendingEntry() throws Exception {
        pending.queueIfOffline(alex.uuid(), "Alex", GameMode.CREATIVE, "Other", false).join();
        renderer.onCommand(staff, command, "allium:gmsp", new String[]{"Alex"});
        when(server.getPlayerExact("Alex")).thenReturn(player);
        when(server.getPlayer(alex.uuid())).thenReturn(player);
        tick();
        assertEquals(GameMode.SPECTATOR, current);
        assertFalse(pending.has(alex.uuid()));
        verify(messages).sendByKey(staff, "player.gamemode-other", "{player}", "Alex", "{mode}", "Spectator");
    }

    @Test
    void failedWriteDoesNotClaimSuccessOrApplyOnNextJoin() throws Exception {
        Files.createDirectory(plugin.getDataFolder().toPath().resolve("pending-gamemodes.yml"));
        renderer.onCommand(staff, command, "gmc", new String[]{"Alex"});
        tick();
        tick();
        assertFalse(pending.has(alex.uuid()));
        verify(messages).send(staff, Messages.GAMEMODE_QUEUE_FAILED, "{player}", "Alex");
        pending.onJoin(new PlayerJoinEvent(player, ""));
        verify(player, never()).setGameMode(any());
    }
}
