package codes.castled.allium.economy;

import codes.castled.allium.PluginStart;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.mail.PlayerDataFiles;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.ServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChequeFoliaTest {

    @TempDir Path tempDir;

    private final ArrayDeque<Runnable> workers = new ArrayDeque<>();
    private final ArrayDeque<Runnable> adminTasks = new ArrayDeque<>();
    private final ArrayDeque<Runnable> targetTasks = new ArrayDeque<>();
    private final ArrayDeque<Runnable> targetRetires = new ArrayDeque<>();

    private PluginStart plugin;
    private Server server;
    private TaskScheduler scheduler;
    private MessageManager messages;
    private EconomyRuntime runtime;
    private ChequeRepository repository;
    private Player admin;
    private Player target;
    private ServerThread adminOwner;
    private ServerThread targetOwner;

    @BeforeEach
    void setUp() {
        plugin = mock(PluginStart.class);
        server = mock(Server.class);
        scheduler = mock(TaskScheduler.class);
        messages = mock(MessageManager.class);
        runtime = mock(EconomyRuntime.class);
        repository = mock(ChequeRepository.class);

        when(plugin.getName()).thenReturn("Allium");
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(plugin.getModuleManager()).thenReturn(mock(ModuleManager.class));
        when(runtime.ready()).thenReturn(true);
        when(runtime.display()).thenReturn(EconomyDisplay.read(new org.bukkit.configuration.file.YamlConfiguration()));

        UUID adminId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        admin = mock(Player.class);
        target = mock(Player.class);
        PlayerInventory targetInv = mock(PlayerInventory.class);
        when(admin.getUniqueId()).thenReturn(adminId);
        when(admin.getName()).thenReturn("Admin");
        when(admin.isOnline()).thenReturn(true);
        when(admin.hasPermission(anyString())).thenReturn(true);
        when(admin.canSee(target)).thenReturn(true);

        when(target.getUniqueId()).thenReturn(targetId);
        when(target.getName()).thenReturn("Bob");
        when(target.isOnline()).thenReturn(true);
        when(target.getInventory()).thenReturn(targetInv);
        when(targetInv.firstEmpty()).thenReturn(0);
        when(targetInv.addItem(any(ItemStack.class))).thenReturn(new HashMap<>());

        when(server.getPlayer(adminId)).thenReturn(admin);
        when(server.getPlayer(targetId)).thenReturn(target);
        when(server.getPlayer("Bob")).thenReturn(target);

        adminOwner = mock(ServerThread.class);
        targetOwner = mock(ServerThread.class);
        when(adminOwner.isServerThread()).thenReturn(true);
        when(targetOwner.isServerThread()).thenReturn(false);

        when(scheduler.runOn(eq(adminOwner), any(Runnable.class), any(Runnable.class), anyLong())).thenAnswer(c -> {
            adminTasks.add(c.getArgument(1));
            return mock(TaskHandle.class);
        });
        when(scheduler.runOn(eq(targetOwner), any(Runnable.class), any(Runnable.class), anyLong())).thenAnswer(c -> {
            targetTasks.add(c.getArgument(1));
            targetRetires.add(c.getArgument(2));
            return mock(TaskHandle.class);
        });
    }

    private ChequeService tokenShop(MockedStatic<BukkitServerThread> platform, ItemStack note) {
        platform.when(BukkitServerThread::isFolia).thenReturn(true);
        platform.when(() -> BukkitServerThread.entity(plugin, target)).thenReturn(targetOwner);
        when(targetOwner.isServerThread()).thenReturn(true);
        try (var files = mockStatic(PlayerDataFiles.class)) {
            files.when(() -> PlayerDataFiles.directory(server)).thenReturn(tempDir);
            ChequeService service = spy(new ChequeService(plugin, runtime, repository, workers::add));
            doReturn(note).when(service).createChequeItem(any(), any(), anyString(), any());
            return service;
        }
    }

    @Test
    void tokenShopRefusesInvalidRequestsBeforeIssuingAnything() {
        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS)) {
            var service = tokenShop(platform, mock(ItemStack.class));
            Runnable failed = mock(Runnable.class);
            when(targetOwner.isServerThread()).thenReturn(false);
            assertFalse(service.prepareTokenCheque(target, 1, note -> fail(), failed));
            verify(target, never()).getInventory();
            when(targetOwner.isServerThread()).thenReturn(true);
            for (int tokens : new int[]{-1, 0, 2305}) {
                assertFalse(service.prepareTokenCheque(target, tokens, note -> fail(), failed));
            }
            when(target.getInventory().firstEmpty()).thenReturn(-1);
            assertFalse(service.prepareTokenCheque(target, 1, note -> fail(), failed));
            assertFalse(service.busy(target));
            assertTrue(workers.isEmpty());
            verifyNoInteractions(repository, failed);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shopSettlesExactlyOnceOnTheBuyerOwnerAndVoidsIfDebitFails(boolean accepted) throws Exception {
        when(repository.insertAdminIssued(any())).thenReturn(true);
        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS)) {
            ItemStack note = mock(ItemStack.class);
            var service = tokenShop(platform, note);
            var deliveries = new ArrayList<ItemStack>();
            Runnable failed = mock(Runnable.class);
            assertTrue(service.prepareTokenCheque(target, 3, item -> {
                assertTrue(targetOwner.isServerThread());
                deliveries.add(item);
                return accepted;
            }, failed));
            assertTrue(service.busy(target));
            assertFalse(service.prepareTokenCheque(target, 1, item -> fail(), failed));
            verifyNoInteractions(repository);
            assertEquals(1, workers.size());
            when(targetOwner.isServerThread()).thenReturn(false);
            workers.remove().run();
            var issued = ArgumentCaptor.forClass(ChequeRecord.class);
            verify(repository).insertAdminIssued(issued.capture());
            ChequeRecord record = issued.getValue();
            assertEquals(750_000L, record.amount().minor());
            assertEquals("Token Shop", record.issuerName());
            assertTrue(record.adminIssued());
            verify(service).createChequeItem(eq(record.chequeId()), eq(record.amount()), eq("Token Shop"), any());
            assertTrue(deliveries.isEmpty());
            assertEquals(1, targetTasks.size());

            when(targetOwner.isServerThread()).thenReturn(true);
            targetTasks.remove().run();
            targetRetires.remove().run(); // A late retirement must not undo the delivery.
            assertEquals(List.of(note), deliveries);
            assertFalse(service.busy(target));
            verifyNoInteractions(failed);
            if (accepted) {
                verify(target).saveData();
                verify(repository, never()).markVoided(any());
            } else {
                verify(target, never()).saveData();
                workers.remove().run();
                verify(repository).markVoided(record.chequeId());
            }
            assertTrue(workers.isEmpty());
        }
    }

    private enum InterruptedIssue { DISCONNECT, REJOIN, RETIRED, INSERT_REFUSED, SQL_ERROR }

    @ParameterizedTest
    @EnumSource(InterruptedIssue.class)
    void interruptedTokenIssueFailsOnceAndVoidsOnlyAnIssuedNote(InterruptedIssue reason) throws Exception {
        boolean inserted = reason != InterruptedIssue.INSERT_REFUSED && reason != InterruptedIssue.SQL_ERROR;
        if (reason == InterruptedIssue.SQL_ERROR) {
            when(repository.insertAdminIssued(any())).thenThrow(new SQLException("test insert failed"));
        } else {
            when(repository.insertAdminIssued(any())).thenReturn(inserted);
        }
        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS)) {
            var service = tokenShop(platform, mock(ItemStack.class));
            Runnable failed = mock(Runnable.class);
            assertTrue(service.prepareTokenCheque(target, 1, note -> fail("must not settle"), failed));
            workers.remove().run();
            var issued = ArgumentCaptor.forClass(ChequeRecord.class);
            verify(repository).insertAdminIssued(issued.capture());
            if (reason == InterruptedIssue.DISCONNECT) when(target.isOnline()).thenReturn(false);
            if (reason == InterruptedIssue.REJOIN) {
                Player replacement = mock(Player.class);
                UUID account = target.getUniqueId();
                when(replacement.getUniqueId()).thenReturn(account);
                when(replacement.isOnline()).thenReturn(true);
                when(server.getPlayer(target.getUniqueId())).thenReturn(replacement);
            }
            Runnable retire = targetRetires.remove();
            if (reason == InterruptedIssue.RETIRED) retire.run();
            targetTasks.remove().run();
            retire.run();
            verify(failed).run();
            assertFalse(service.busy(target));
            verify(target, never()).saveData();
            if (inserted) {
                workers.remove().run();
                verify(repository).markVoided(issued.getValue().chequeId());
            } else {
                verify(repository, never()).markVoided(any());
            }
            assertTrue(workers.isEmpty());
        }
    }

    @Test
    void crossRegionAdminChequeRoutesInventoryToTargetRegionAndFeedbackToAdminRegion() throws Exception {
        when(repository.insertAdminIssued(any())).thenReturn(true);

        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS);
             var files = mockStatic(PlayerDataFiles.class)) {
            platform.when(BukkitServerThread::isFolia).thenReturn(true);
            platform.when(() -> BukkitServerThread.entity(plugin, admin)).thenReturn(adminOwner);
            platform.when(() -> BukkitServerThread.entity(plugin, target)).thenReturn(targetOwner);
            files.when(() -> PlayerDataFiles.directory(server)).thenReturn(tempDir);

            ChequeService cheques = spy(new ChequeService(plugin, runtime, repository, workers::add));
            doReturn(mock(ItemStack.class)).when(cheques).createChequeItem(any(), any(), anyString(), any());

            // Admin in region A issues cheque to Bob in region B
            cheques.dispatch(admin, new String[]{"250", "Bob"});
            assertEquals(1, targetTasks.size(), "admin cheque must inspect target inventory on target's region");
            assertTrue(workers.isEmpty());

            // Target region validates inventory and queues SQL insert
            when(adminOwner.isServerThread()).thenReturn(false);
            when(targetOwner.isServerThread()).thenReturn(true);
            targetTasks.remove().run();
            assertEquals(1, workers.size());
            workers.remove().run();
            assertEquals(1, targetTasks.size());

            // Target region delivers cheque and notifies Bob; Admin feedback hops to admin's region
            targetTasks.remove().run();
            verify(messages).send(eq(target), eq(Messages.ECO_CHEQUE_RECEIVED), eq("{amount}"), anyString(), eq("{signer}"), eq("Admin"));
            verify(messages, never()).send(eq(admin), eq(Messages.ECO_CHEQUE_GIVEN), any(String[].class));
            assertEquals(1, adminTasks.size());

            when(adminOwner.isServerThread()).thenReturn(true);
            when(targetOwner.isServerThread()).thenReturn(false);
            adminTasks.remove().run();
            verify(messages).send(eq(admin), eq(Messages.ECO_CHEQUE_GIVEN), eq("{amount}"), anyString(), eq("{player}"), eq("Bob"),
                    eq("{signer}"), eq("Admin"));
            assertFalse(cheques.busy(target));
            verify(scheduler, never()).runOnServer(any());
        }
    }

    @Test
    void aTrailingSignerWithSpacesSignsTheNoteAndBothMessages() throws Exception {
        when(repository.insertAdminIssued(any())).thenReturn(true);

        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS);
             var files = mockStatic(PlayerDataFiles.class)) {
            platform.when(BukkitServerThread::isFolia).thenReturn(true);
            platform.when(() -> BukkitServerThread.entity(plugin, admin)).thenReturn(adminOwner);
            platform.when(() -> BukkitServerThread.entity(plugin, target)).thenReturn(targetOwner);
            files.when(() -> PlayerDataFiles.directory(server)).thenReturn(tempDir);

            ChequeService cheques = spy(new ChequeService(plugin, runtime, repository, workers::add));
            doReturn(mock(ItemStack.class)).when(cheques).createChequeItem(any(), any(), anyString(), any());

            // Player first, as /cheque <player> <amount> <signer...>
            cheques.dispatch(admin, new String[]{"Bob", "250", "Token", "Shop"});
            when(adminOwner.isServerThread()).thenReturn(false);
            when(targetOwner.isServerThread()).thenReturn(true);
            targetTasks.remove().run();
            workers.remove().run();
            var record = org.mockito.ArgumentCaptor.forClass(ChequeRecord.class);
            verify(repository).insertAdminIssued(record.capture());
            assertEquals("Token Shop", record.getValue().issuerName(), "redemption says signed by the stored issuer name");
            assertEquals(25000L, record.getValue().amount().minor());
            targetTasks.remove().run();
            verify(cheques).createChequeItem(any(), any(), eq("Token Shop"), any());
            verify(messages).send(eq(target), eq(Messages.ECO_CHEQUE_RECEIVED), eq("{amount}"), anyString(), eq("{signer}"), eq("Token Shop"));

            when(adminOwner.isServerThread()).thenReturn(true);
            when(targetOwner.isServerThread()).thenReturn(false);
            adminTasks.remove().run();
            verify(messages).send(eq(admin), eq(Messages.ECO_CHEQUE_GIVEN), eq("{amount}"), anyString(), eq("{player}"), eq("Bob"),
                    eq("{signer}"), eq("Token Shop"));
        }
    }

    @Test
    void aCustomSignerNeedsItsOwnPermission() {
        when(admin.hasPermission("allium.cheque.signer")).thenReturn(false);
        try (var files = mockStatic(PlayerDataFiles.class)) {
            files.when(() -> PlayerDataFiles.directory(server)).thenReturn(tempDir);
            ChequeService cheques = new ChequeService(plugin, runtime, repository, workers::add);

            cheques.dispatch(admin, new String[]{"Bob", "250", "Token", "Shop"});

            verify(messages).send(admin, Messages.NO_PERMISSION);
            assertTrue(workers.isEmpty());
            assertTrue(targetTasks.isEmpty());
        }
    }

    @Test
    void theSignerIsEverythingAfterThePlayerAndAmount() {
        assertNull(ChequeService.signer(new String[]{"Bob", "250"}));
        assertEquals("Token Shop", ChequeService.signer(new String[]{"Bob", "250", "Token", "Shop"}));
        assertEquals("&6Token Shop", ChequeService.signer(new String[]{"250", "Bob", "&6Token", "Shop"}));
    }

    @Test
    void crossRegionAdminChequeVoidsNoteWhenTargetRetiresBeforeDelivery() throws Exception {
        when(repository.insertAdminIssued(any())).thenReturn(true);

        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS);
             var files = mockStatic(PlayerDataFiles.class)) {
            platform.when(BukkitServerThread::isFolia).thenReturn(true);
            platform.when(() -> BukkitServerThread.entity(plugin, admin)).thenReturn(adminOwner);
            platform.when(() -> BukkitServerThread.entity(plugin, target)).thenReturn(targetOwner);
            files.when(() -> PlayerDataFiles.directory(server)).thenReturn(tempDir);

            ChequeService cheques = spy(new ChequeService(plugin, runtime, repository, workers::add));
            doReturn(mock(ItemStack.class)).when(cheques).createChequeItem(any(), any(), anyString(), any());
            cheques.dispatch(admin, new String[]{"100", "Bob"});

            when(adminOwner.isServerThread()).thenReturn(false);
            when(targetOwner.isServerThread()).thenReturn(true);
            targetTasks.remove().run();
            workers.remove().run();

            // Target retires before delivery runs
            targetTasks.clear();
            targetRetires.removeLast().run();
            assertFalse(cheques.busy(target));
            assertEquals(1, workers.size(), "retired target must void issued admin cheque");
            workers.remove().run();
            verify(repository).markVoided(any(UUID.class));

            when(adminOwner.isServerThread()).thenReturn(true);
            adminTasks.remove().run();
            verify(messages).send(eq(admin), eq(Messages.PLAYER_NOT_FOUND), eq("{player}"), eq("Bob"));
            verify(scheduler, never()).runOnServer(any());
        }
    }
}
