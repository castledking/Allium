package codes.castled.allium.economy;

import codes.castled.allium.PluginStart;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.module.EconomyModule;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.storage.ConnectionSource;
import codes.castled.allium.storage.SqlDialect;
import codes.castled.allium.util.AlliumLogger;
import codes.castled.allium.command.BukkitCommandRenderer;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaidCommandServiceTest {

    @TempDir Path temp;

    private final UUID account = UUID.randomUUID();
    private final ArrayDeque<Runnable> worker = new ArrayDeque<>();
    private final ArrayDeque<Runnable> main = new ArrayDeque<>();
    private final AtomicLong clock = new AtomicLong(10_000L);
    private final Set<String> grants = new HashSet<>();

    private EconomyEngine engine;
    private CommandCooldownRepository cooldowns;
    private PluginStart plugin;
    private MessageManager messages;
    private Player player;
    private PaidCommandService service;

    @BeforeEach
    void setUp() throws Exception {
        ConnectionSource ecoSource = () -> DriverManager.getConnection("jdbc:sqlite:" + temp.resolve("eco.db"));
        engine = new EconomyEngine(ecoSource, EconomySettings.defaults(), (c, a, b) -> true);
        assertInstanceOf(EconomyResult.Committed.class, engine.execute(engine.request(
                UUID.randomUUID(), "test", "open", EconomyRequest.Kind.OPEN, "test",
                account, null, new Money(10_000))));

        ConnectionSource cdSource = () -> DriverManager.getConnection("jdbc:sqlite:" + temp.resolve("cd.db"));
        cooldowns = new CommandCooldownRepository(cdSource, SqlDialect.SQLITE, clock::get);
        cooldowns.migrate();

        plugin = mock(PluginStart.class);
        Server server = mock(Server.class);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        ModuleManager modules = mock(ModuleManager.class);
        EconomyModule ecoModule = mock(EconomyModule.class);
        EconomyRuntime runtime = mock(EconomyRuntime.class);
        messages = mock(MessageManager.class);
        AlliumLogger logger = mock(AlliumLogger.class);

        when(plugin.getServer()).thenReturn(server);
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getModuleManager()).thenReturn(modules);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(plugin.logger()).thenReturn(logger);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(server.getOnlinePlayers()).thenReturn(List.of());
        when(modules.getModule("economy")).thenReturn(ecoModule);
        when(ecoModule.isEnabled()).thenReturn(true);
        when(ecoModule.runtime()).thenReturn(runtime);
        when(runtime.ready()).thenReturn(true);
        when(runtime.reservations()).thenReturn(engine.reservations());
        when(runtime.display()).thenReturn(EconomyDisplay.DEFAULT);
        when(scheduler.runOnServer(any(Runnable.class))).thenAnswer(call -> {
            main.add(call.getArgument(0));
            return TaskHandle.NONE;
        });

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(account);
        when(player.getName()).thenReturn("Alice");
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(anyString())).thenAnswer(call -> grants.contains(call.<String>getArgument(0)));
        when(server.getPlayer(account)).thenReturn(player);

        CommandActionPolicy policy = new CommandActionPolicy(Map.of(
                "repair", new CommandActionPolicy.Rule(new Money(250), 60_000L),
                "heal", new CommandActionPolicy.Rule(new Money(500), 30_000L)
        ));
        service = new PaidCommandService(plugin, new PaidActionService(plugin, worker::add, temp),
                cooldowns, worker::add, clock::get, policy);
        service.enable();
        service.onJoin(new PlayerJoinEvent(player, ""));
        drain();
    }

    @Test
    void chargesAndPersistsCooldownOnlyOnDeliveredOutcomeAndSurvivesReconnect() throws Exception {
        // Precheck refusal (e.g., undamaged item) never touches money or cooldowns
        AtomicInteger delivered = new AtomicInteger();
        service.execute(player, "repair", () -> false, () -> { delivered.incrementAndGet(); return true; });
        drain();
        assertEquals(0, delivered.get());
        assertBalance(10_000L, 0L);
        assertEquals(0L, service.remainingCooldownMillis(account, "repair"));

        // Post-reserve delivery refusal (e.g., player swapped item away) releases the hold with zero cooldown
        service.execute(player, "repair", () -> true, () -> false);
        drain();
        assertBalance(10_000L, 0L);
        assertEquals(0L, service.remainingCooldownMillis(account, "repair"));

        // Delivered action captures 250 minor units ($2.50) and starts a 60s persistent cooldown
        service.execute(player, "repair", () -> true, () -> { delivered.incrementAndGet(); return true; });
        drain();
        assertEquals(1, delivered.get());
        assertBalance(9_750L, 0L);
        verify(messages).send(player, Messages.COMMAND_POLICY_CHARGED, "{command}", "/repair", "{price}", "$2.5");
        assertEquals(60_000L, service.remainingCooldownMillis(account, "repair"));

        // Immediate retry is blocked by cooldown without charging
        service.execute(player, "repair", () -> true, () -> { delivered.incrementAndGet(); return true; });
        drain();
        assertEquals(1, delivered.get());
        assertBalance(9_750L, 0L);
        verify(messages).send(player, Messages.COMMAND_POLICY_COOLDOWN, "{command}", "/repair", "{time}", "1m");

        // Quit + reconnect reloads the persisted cooldown from SQLite so reconnecting cannot bypass it
        clock.addAndGet(15_000L);
        service.onQuit(new PlayerQuitEvent(player, ""));
        service.onJoin(new PlayerJoinEvent(player, ""));
        drain();
        assertEquals(45_000L, service.remainingCooldownMillis(account, "repair"));
        service.execute(player, "repair", () -> true, () -> { delivered.incrementAndGet(); return true; });
        assertEquals(1, delivered.get());

        // After cooldown expires, player can use /repair again
        clock.addAndGet(46_000L);
        service.execute(player, "repair", () -> true, () -> { delivered.incrementAndGet(); return true; });
        drain();
        assertEquals(2, delivered.get());
        assertBalance(9_500L, 0L);
    }

    @Test
    void insufficientFundsAndGranularBypassPermissionsAndConfigValidationWork() throws Exception {
        // Price exceeds balance -> INSUFFICIENT_FUNDS, delivery never runs, no cooldown
        service.setPolicy(new CommandActionPolicy(Map.of(
                "heal", new CommandActionPolicy.Rule(new Money(99_999), 30_000L)
        )));
        AtomicInteger delivered = new AtomicInteger();
        service.execute(player, "heal", () -> true, () -> { delivered.incrementAndGet(); return true; });
        drain();
        assertEquals(0, delivered.get());
        assertEquals(0L, service.remainingCooldownMillis(account, "heal"));
        verify(messages).send(player, Messages.COMMAND_POLICY_INSUFFICIENT_FUNDS, "{command}", "/heal", "{price}", "$999.99");

        // Cost bypass allows running /heal for free while still applying the cooldown
        grants.add("allium.command.bypass.cost.heal");
        service.execute(player, "heal", () -> true, () -> { delivered.incrementAndGet(); return true; });
        drain();
        assertEquals(1, delivered.get());
        assertBalance(10_000L, 0L);
        assertEquals(30_000L, service.remainingCooldownMillis(account, "heal"));

        // Cooldown bypass allows immediate reuse
        grants.add("allium.command.bypass.cooldown.heal");
        service.execute(player, "heal", () -> true, () -> { delivered.incrementAndGet(); return true; });
        drain();
        assertEquals(2, delivered.get());

        // Config parser validates command-policy.actions cleanly and rejects bad entries
        YamlConfiguration valid = new YamlConfiguration();
        valid.set("command-policy.actions.repair.cost", "12.50");
        valid.set("command-policy.actions.repair.cooldown-seconds", 45);
        CommandActionPolicy parsed = PaidCommandService.readPolicy(valid);
        assertEquals(1250L, parsed.ruleFor("repair").cost().minor());
        assertEquals(45_000L, parsed.ruleFor("repair").cooldownMillis());

        YamlConfiguration badAction = new YamlConfiguration();
        badAction.set("command-policy.actions.unknowncmd.cost", "5.00");
        assertThrows(IllegalArgumentException.class, () -> PaidCommandService.readPolicy(badAction));

        YamlConfiguration badCost = new YamlConfiguration();
        badCost.set("command-policy.actions.repair.cost", "-5.00");
        assertThrows(IllegalArgumentException.class, () -> PaidCommandService.readPolicy(badCost));
    }

    /** Another plugin's command: Allium can read only whether its executor reported success. */
    private PluginCommand foreign(String name, List<String> aliases, AtomicInteger runs, boolean[] succeeds) {
        PluginCommand command = mock(PluginCommand.class);
        when(command.getName()).thenReturn(name);
        when(command.getAliases()).thenReturn(aliases);
        when(command.getPlugin()).thenReturn(mock(Plugin.class));
        when(command.testPermissionSilent(player)).thenAnswer(call -> !grants.contains("deny." + name));
        when(command.execute(eq(player), anyString(), any(String[].class))).thenAnswer(call -> {
            runs.incrementAndGet();
            return succeeds[0];
        });
        return command;
    }

    private PlayerCommandPreprocessEvent type(String line) {
        PlayerCommandPreprocessEvent event = new PlayerCommandPreprocessEvent(player, line, new HashSet<>(List.of(player)));
        service.onCommand(event);
        drain();
        return event;
    }

    private static CommandCostRules rules(String key, long costMinor, long cooldownMillis) {
        return CommandCostRules.of(Map.of(key, new CommandActionPolicy.Rule(new Money(costMinor), cooldownMillis)));
    }

    @Test
    void anyCommandIsChargedAndCooledDownOnlyWhenItReportsSuccess() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        boolean[] succeeds = {true};
        PluginCommand kit = foreign("kit", List.of("kits"), runs, succeeds);
        Map<String, Command> map = new HashMap<>(Map.of("kit", kit, "kits", kit, "essentials:kit", kit));
        service.commandLookup(map::get);
        Map<String, CommandActionPolicy.Rule> config = new LinkedHashMap<>();
        config.put("kit starter", new CommandActionPolicy.Rule(new Money(500), 60_000L));
        service.setCommandRules(CommandCostRules.of(config));

        // No entry for /kit tools: the server runs it as usual and nothing is held.
        PlayerCommandPreprocessEvent untouched = type("/kit tools");
        assertFalse(untouched.isCancelled());
        assertEquals(0, runs.get());

        // A usage reply (the executor returned false) releases the hold and starts no cooldown.
        succeeds[0] = false;
        PlayerCommandPreprocessEvent refused = type("/kits Starter");
        assertTrue(refused.isCancelled(), "Allium runs a priced command itself");
        assertEquals(1, runs.get());
        assertBalance(10_000L, 0L);
        assertEquals(0L, service.remainingCooldownMillis(account, "/kit starter"));

        // Success through a namespaced label: charged once, cooldown started and kept across a reconnect.
        succeeds[0] = true;
        type("/essentials:kit starter");
        assertEquals(2, runs.get());
        assertBalance(9_500L, 0L);
        verify(messages).send(player, Messages.COMMAND_POLICY_CHARGED, "{command}", "/kit starter", "{price}", "$5");
        verify(kit).execute(player, "essentials:kit", new String[]{"starter"});
        service.onQuit(new PlayerQuitEvent(player, ""));
        service.onJoin(new PlayerJoinEvent(player, ""));
        drain();
        assertEquals(60_000L, service.remainingCooldownMillis(account, "/kit starter"));

        PlayerCommandPreprocessEvent cooling = type("/kit starter");
        assertTrue(cooling.isCancelled());
        assertEquals(2, runs.get());
        verify(messages).send(player, Messages.COMMAND_POLICY_COOLDOWN, "{command}", "/kit starter", "{time}", "1m");

        // A command the player may not use is left to the server's own refusal, free.
        grants.add("deny.kit");
        clock.addAndGet(61_000L);
        assertFalse(type("/kit starter").isCancelled());
        grants.remove("deny.kit");

        // Bypassing the cost still applies the cooldown; bypassing both lets the server run it untouched.
        grants.add("allium.command.bypass.cost.kit.starter");
        type("/kit starter");
        assertEquals(3, runs.get());
        assertBalance(9_500L, 0L);
        assertEquals(60_000L, service.remainingCooldownMillis(account, "/kit starter"));
        grants.add("allium.command.bypass.cooldown.kit.starter");
        assertFalse(type("/kit starter").isCancelled());

        // Not enough money: the command never runs.
        grants.clear();
        clock.addAndGet(61_000L);
        service.setCommandRules(rules("kit starter", 99_999, 0L));
        assertTrue(type("/kit starter").isCancelled());
        assertEquals(3, runs.get());
        verify(messages).send(player, Messages.COMMAND_POLICY_INSUFFICIENT_FUNDS, "{command}", "/kit starter", "{price}", "$999.99");
    }

    @Test
    void alliumCommandsArePricedOnlyWhenTheyCanReportTheirResult() {
        AlliumLogger logger = plugin.logger();
        Plugin host = mock(Plugin.class);
        Map<String, Command> map = new HashMap<>();
        service.commandLookup(map::get);

        // /kit finishes later, so it is never priced here: the server runs it and the console says why.
        BukkitCommandRenderer kitRenderer = mock(BukkitCommandRenderer.class);
        when(kitRenderer.spec()).thenReturn(CoreCommandSpecs.KIT);
        when(kitRenderer.confirmsOutcome()).thenReturn(false);
        PluginCommand kit = mock(PluginCommand.class);
        when(kit.getName()).thenReturn("kit");
        when(kit.getExecutor()).thenReturn(kitRenderer);
        when(kit.getPlugin()).thenReturn(host);
        map.put("kit", kit);
        service.setCommandRules(rules("kit", 100, 0L));
        assertFalse(type("/kit").isCancelled());
        assertFalse(type("/kit").isCancelled());
        verify(logger, times(1)).warning(contains("command-policy.commands.kit: Allium's /kit does not report whether it worked"));

        // /heal has its own entry under actions; a commands entry would charge twice, so it is ignored.
        BukkitCommandRenderer healRenderer = mock(BukkitCommandRenderer.class);
        when(healRenderer.spec()).thenReturn(CoreCommandSpecs.HEAL);
        when(healRenderer.confirmsOutcome()).thenReturn(true);
        PluginCommand heal = mock(PluginCommand.class);
        when(heal.getName()).thenReturn("heal");
        when(heal.getExecutor()).thenReturn(healRenderer);
        when(heal.getPlugin()).thenReturn(host);
        map.put("heal", heal);
        service.setCommandRules(rules("heal", 100, 0L));
        assertFalse(type("/heal").isCancelled());
        verify(logger).warning(contains("has its own entry under command-policy.actions"));

        // /rules reports its result: charged when it shows the page, free when it does not.
        BukkitCommandRenderer rulesRenderer = mock(BukkitCommandRenderer.class);
        when(rulesRenderer.spec()).thenReturn(CoreCommandSpecs.RULES);
        when(rulesRenderer.confirmsOutcome()).thenReturn(true);
        boolean[] shown = {false};
        doAnswer(call -> {
            call.<Consumer<Boolean>>getArgument(3).accept(shown[0]);
            return null;
        }).when(rulesRenderer).runConfirmed(eq(player), eq("rules"), any(String[].class), any());
        PluginCommand rulesCommand = mock(PluginCommand.class);
        when(rulesCommand.getName()).thenReturn("rules");
        when(rulesCommand.getExecutor()).thenReturn(rulesRenderer);
        when(rulesCommand.getPlugin()).thenReturn(host);
        when(rulesCommand.testPermissionSilent(player)).thenReturn(true);
        map.put("rules", rulesCommand);
        service.setCommandRules(rules("rules", 100, 0L));
        assertTrue(type("/rules").isCancelled());
        assertBalance(10_000L, 0L);
        shown[0] = true;
        type("/rules");
        assertBalance(9_900L, 0L);
        verify(rulesCommand, never()).execute(any(), anyString(), any(String[].class));
    }

    @Test
    void anAliasPaperCopiedIsStillTheSameCommand() {
        Object pluginsCode = new Object();
        Command plugins = new codes.castled.allium.command.FakeBrigadier.Wrapper("plugins", pluginsCode);
        Command pl = new codes.castled.allium.command.FakeBrigadier.Wrapper("pl", pluginsCode);
        Command version = new codes.castled.allium.command.FakeBrigadier.Wrapper("version", new Object());
        Map<String, Command> map = Map.of("plugins", plugins, "pl", pl, "version", version);
        service.commandLookup(map::get);
        when(player.performCommand(anyString())).thenReturn(true);
        service.setCommandRules(rules("plugins", 0, 60_000L));

        assertTrue(type("/plugins").isCancelled());
        verify(player).performCommand("plugins");
        assertEquals(60_000L, service.remainingCooldownMillis(account, "/plugins"));
        assertTrue(type("/pl").isCancelled());
        verify(player, never()).performCommand("pl");
        verify(messages).send(player, Messages.COMMAND_POLICY_COOLDOWN, "{command}", "/plugins", "{time}", "1m");
        assertFalse(type("/version").isCancelled(), "another command that is not the same code is untouched");
    }

    @Test
    void commandEntriesAreReadStrictly() {
        YamlConfiguration valid = new YamlConfiguration();
        valid.set("command-policy.commands.kit starter.cost", "2.50");
        valid.set("command-policy.commands.kit starter.cooldown-seconds", 30);
        valid.set("command-policy.commands.suicide.cooldown-seconds", 300);
        CommandCostRules parsed = PaidCommandService.readCommandRules(valid);
        assertEquals(2, parsed.size());
        assertEquals(250L, parsed.match(List.of("kit"), new String[]{"starter"}).orElseThrow().rule().cost().minor());

        YamlConfiguration none = new YamlConfiguration();
        none.createSection("command-policy.actions");
        assertSame(CommandCostRules.EMPTY, PaidCommandService.readCommandRules(none));

        YamlConfiguration bare = new YamlConfiguration();
        bare.set("command-policy.commands.kit", 5);
        assertThrows(IllegalArgumentException.class, () -> PaidCommandService.readCommandRules(bare));

        YamlConfiguration badCooldown = new YamlConfiguration();
        badCooldown.set("command-policy.commands.kit.cooldown-seconds", "soon");
        assertThrows(IllegalArgumentException.class, () -> PaidCommandService.readCommandRules(badCooldown));
    }

    private void assertBalance(long book, long reserved) {
        var found = assertInstanceOf(EconomyResult.Found.class, engine.balance(account));
        assertEquals(book, found.book().minor());
        assertEquals(reserved, found.reserved().minor());
    }

    private void drain() {
        for (int i = 0; i < 40 && (!worker.isEmpty() || !main.isEmpty()); i++) {
            while (!worker.isEmpty()) worker.removeFirst().run();
            while (!main.isEmpty()) main.removeFirst().run();
        }
        assertTrue(worker.isEmpty(), "worker queue drained");
        assertTrue(main.isEmpty(), "main queue drained");
    }
}
