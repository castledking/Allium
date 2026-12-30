package codes.castled.allium.hide;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.CommandMapBridge;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BoundedPools;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.ServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.cacheddata.CachedDataManager;
import net.luckperms.api.cacheddata.CachedPermissionData;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.group.GroupManager;
import net.luckperms.api.model.user.User;
import net.luckperms.api.platform.PlayerAdapter;
import net.luckperms.api.query.QueryOptions;
import net.luckperms.api.util.Tristate;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Spliterator;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HideFoliaTest {

    private record Harness(
            HideService service,
            PluginStart plugin,
            Server server,
            TaskScheduler scheduler,
            MessageManager messages,
            Player actor,
            Player target,
            ServerThread actorOwner,
            ServerThread targetOwner
    ) {}

    private static Harness harness(Path dir) throws Exception {
        PluginStart plugin = mock(PluginStart.class);
        Server server = mock(Server.class);
        PluginManager pm = mock(PluginManager.class);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        MessageManager messages = mock(MessageManager.class);

        when(plugin.getName()).thenReturn("Allium");
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(pm);
        when(pm.getPermissions()).thenReturn(Set.of());
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getMessageManager()).thenReturn(messages);
        when(scheduler.boundedPool(anyString(), anyInt(), anyInt()))
                .thenAnswer(inv -> BoundedPools.create("Hide-Test", 1, 8));
        when(scheduler.runOn(any(), any(), any(), anyLong())).thenReturn(mock(TaskHandle.class));

        Player actor = player("Admin", UUID.randomUUID(), server);
        Player target = player("Target", UUID.randomUUID(), server);
        when(server.getPlayerExact("Target")).thenReturn(target);
        when(server.getPlayer(actor.getUniqueId())).thenReturn(actor);
        when(server.getPlayer(target.getUniqueId())).thenReturn(target);
        doReturn(List.of(actor, target)).when(server).getOnlinePlayers();

        Command guarded = mock(Command.class);
        when(guarded.getName()).thenReturn("guarded");
        when(guarded.getPermission()).thenReturn("secret.node");

        YamlConfiguration config = new YamlConfiguration();
        config.set("settings.enabled", true);
        config.set("settings.use-allium-permission-resolver", true);
        config.set("groups.default.commands", List.of("guarded"));
        config.set("groups.default.tabcompletes", List.of("guarded"));
        Files.writeString(dir.resolve("hide.yml"), config.saveToString());

        HideService service = new HideService(plugin);
        HideHelpTest.set(service, "settings", HideSettings.read(config, Map.of()));
        HideHelpTest.set(service, "commands", Map.of("guarded", guarded));

        ServerThread actorOwner = mock(ServerThread.class);
        ServerThread targetOwner = mock(ServerThread.class);
        when(actorOwner.isServerThread()).thenReturn(true);
        when(targetOwner.isServerThread()).thenReturn(false);

        return new Harness(service, plugin, server, scheduler, messages, actor, target, actorOwner, targetOwner);
    }

    private static Player player(String name, UUID id, Server server) {
        Player p = mock(Player.class);
        when(p.getName()).thenReturn(name);
        when(p.getUniqueId()).thenReturn(id);
        when(p.isOnline()).thenReturn(true);
        when(p.getServer()).thenReturn(server);
        when(p.getEffectivePermissions()).thenReturn(Set.of());
        when(p.hasPermission(anyString())).thenReturn(false);
        return p;
    }

    @Test
    void orphanedPaperCommandDoesNotInterruptPublishingOrFiltering(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        try (HideService service = h.service()) {
            Map<String, Command> valid = new LinkedHashMap<>();
            valid.put("orphan", mock(Command.class));
            Command allowed = mock(Command.class);
            when(allowed.getName()).thenReturn("guarded");
            when(allowed.getPermission()).thenReturn("secret.node");
            when(allowed.testPermissionSilent(h.target())).thenReturn(true);
            valid.put("guarded", allowed);
            Map<String, Command> forwarding = new AbstractMap<>() {
                @Override public Set<String> keySet() {
                    return new AbstractSet<>() {
                        @Override public int size() { return valid.size(); }
                        @Override public Iterator<String> iterator() { throw orphanedOwner(); }
                        @Override public Spliterator<String> spliterator() { return valid.keySet().spliterator(); }
                    };
                }
                @Override public Set<Entry<String, Command>> entrySet() { throw orphanedOwner(); }
                @Override public Command get(Object key) {
                    if ("orphan".equals(key)) throw orphanedOwner();
                    return valid.get(key);
                }

                private NullPointerException orphanedOwner() {
                    NullPointerException failure = new NullPointerException();
                    failure.setStackTrace(new StackTraceElement[]{new StackTraceElement(
                            "io.papermc.paper.command.brigadier.APICommandMeta", "plugin", "APICommandMeta.java", 25)});
                    return failure;
                }
            };
            List<String> warnings = new ArrayList<>();
            HideHelpTest.set(service, "commands", CommandMapBridge.readableCommands(forwarding, warnings::add));
            service.prepareReload().publish();

            List<String> offered = new ArrayList<>(List.of("orphan", "guarded"));
            service.roots(new PlayerCommandSendEvent(h.target(), offered));
            assertEquals(List.of("guarded"), offered);
            assertEquals(List.of("guarded"), service.helpEntries(h.target()).stream().map(HideService.HelpEntry::path).toList());
            assertEquals(1, warnings.size());
            assertTrue(warnings.get(0).contains("/orphan"));
        }
    }

    @Test
    void packetFilteringKeepsFawePositionAliasesBehindTheirNativePermission(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        try (HideService service = h.service()) {
            var fawe = mock(Plugin.class);
            when(fawe.getName()).thenReturn("FastAsyncWorldEdit");
            var position = mock(Command.class, withSettings().extraInterfaces(PluginIdentifiableCommand.class));
            when(((PluginIdentifiableCommand) position).getPlugin()).thenReturn(fawe);
            when(position.getName()).thenReturn("/pos1");
            when(position.getPermission()).thenReturn("worldedit.selection.pos");
            when(position.testPermissionSilent(h.target())).thenAnswer(invocation ->
                    h.target().hasPermission("worldedit.selection.pos"));
            List<String> labels = List.of("/pos1", "/1", "fastasyncworldedit:/pos1");
            HideHelpTest.set(service, "commands", Map.of(labels.get(0), position, labels.get(1), position,
                    labels.get(2), position));
            var hide = new YamlConfiguration();
            hide.set("settings.enabled", true);
            hide.set("settings.allow-namespaced-suggestions", List.of("fastasyncworldedit:*"));
            hide.set("groups.default.commands", List.of("*"));
            hide.set("groups.default.tabcompletes", List.of("^"));
            hide.save(dir.resolve("hide.yml").toFile());
            service.prepareReload().publish();

            var roots = new ArrayList<>(labels);
            service.roots(new PlayerCommandSendEvent(h.target(), roots));
            assertTrue(roots.isEmpty());
            var viewer = service.viewer(h.target().getUniqueId());
            for (String label : labels) assertFalse(HideService.packetVisible(viewer, label), label);
            assertFalse(HideService.unmatchedSuggestionVisible(viewer, "//pos1"));
            assertFalse(HideService.unmatchedSuggestionVisible(viewer, "/pos1"));
            assertTrue(HideService.unmatchedSuggestionVisible(viewer, "pos1"));

            when(h.target().hasPermission("worldedit.selection.pos")).thenReturn(true);
            roots.addAll(labels);
            service.roots(new PlayerCommandSendEvent(h.target(), roots));
            assertEquals(labels, roots);
            var builder = service.viewer(h.target().getUniqueId());
            for (String label : labels) assertTrue(HideService.packetVisible(builder, label), label);
            assertTrue(HideService.unmatchedSuggestionVisible(builder, "//pos1"));
        }
    }

    @Test
    void altWhitelistPreservesGodAndHealGrantedByRank(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        try (HideService service = h.service()) {
            var commands = new java.util.LinkedHashMap<String, Command>();
            for (String label : List.of("god", "heal")) {
                Command command = mock(Command.class);
                when(command.getName()).thenReturn(label);
                when(command.getPermission()).thenReturn("allium." + label);
                when(command.testPermissionSilent(h.target())).thenReturn(true);
                commands.put(label, command);
            }
            HideHelpTest.set(service, "commands", commands);
            when(h.target().hasPermission("group.vip")).thenReturn(true);
            when(h.target().hasPermission("group.secondary")).thenReturn(true);
            configureAltGroups(h, dir, true, List.of("pay"));

            for (String label : commands.keySet()) {
                var command = new PlayerCommandPreprocessEvent(h.target(), "/" + label);
                service.command(command);
                assertFalse(command.isCancelled(), label + " should still be allowed by the rank");
            }
            var roots = new ArrayList<>(commands.keySet());
            service.roots(new PlayerCommandSendEvent(h.target(), roots));
            assertEquals(List.of("god", "heal"), roots);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void emptyAltCompletionsKeepListedDeniedRootsAndRankCommandsVisible(boolean whitelist,@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        try (HideService service = h.service()) {
            Command god = mock(Command.class);
            Command pay = mock(Command.class);
            when(god.getName()).thenReturn("god");
            when(pay.getName()).thenReturn("pay");
            when(pay.getPermission()).thenReturn("allium.pay");
            HideHelpTest.set(service, "commands", Map.of("god", god, "pay", pay));
            when(h.target().hasPermission("group.vip")).thenReturn(true);
            when(h.target().hasPermission("group.secondary")).thenReturn(true);
            configureAltGroups(h, dir, whitelist, List.of("pay", "unregistered"), List.of());

            var roots = new ArrayList<>(List.of("god", "pay"));
            service.roots(new PlayerCommandSendEvent(h.target(), roots));
            assertEquals(List.of("god", "pay"), roots);
            var viewer = service.viewer(h.target().getUniqueId());
            assertTrue(HideService.packetVisible(viewer, "pay"));
            assertFalse(HideService.packetVisible(viewer, "pay player"));
            assertEquals(Set.of("pay"), viewer.feedbackRoots());
            assertEquals(List.of("god"), service.helpEntries(h.target()).stream().map(HideService.HelpEntry::path).toList());

            var blocked = new PlayerCommandPreprocessEvent(h.target(), "/pay player 5");
            service.command(blocked);
            assertTrue(blocked.isCancelled());
            verify(h.messages()).send(h.target(), Messages.HIDE_NO_PERMISSION, "{cmd}", "pay");
        }
    }

    @Test
    void altBlacklistBlocksOnlyListedCommandsAndReportsKnownDenials(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        try (HideService service = h.service()) {
            Command help = mock(Command.class);
            Command pay = mock(Command.class);
            when(help.getName()).thenReturn("help");
            when(pay.getName()).thenReturn("pay");
            HideHelpTest.set(service, "commands", Map.of("help", help, "pay", pay));
            when(h.target().hasPermission("group.vip")).thenReturn(true);
            when(h.target().hasPermission("group.secondary")).thenReturn(true);
            when(h.target().hasPermission(HideService.BYPASS)).thenReturn(true);
            configureAltGroups(h, dir, false, List.of("pay"));

            var roots = new ArrayList<>(List.of("help", "pay"));
            service.roots(new PlayerCommandSendEvent(h.target(), roots));
            assertEquals(List.of("help"), roots);
            var viewer = service.viewer(h.target().getUniqueId());
            assertFalse(HideService.packetVisible(viewer, "pay"));
            assertTrue(HideService.packetVisible(viewer, "help"));
            assertEquals(List.of("help"), service.helpEntries(h.target()).stream().map(HideService.HelpEntry::path).toList());

            var allowed = new PlayerCommandPreprocessEvent(h.target(), "/help");
            service.command(allowed);
            assertFalse(allowed.isCancelled());

            var blocked = new PlayerCommandPreprocessEvent(h.target(), "/pay player 5");
            service.command(blocked);
            assertTrue(blocked.isCancelled());
            verify(h.messages()).send(h.target(), Messages.HIDE_NO_PERMISSION, "{cmd}", "pay");

            var unknown = new PlayerCommandPreprocessEvent(h.target(), "/unregistered");
            service.command(unknown);
            assertTrue(unknown.isCancelled());
            verify(h.messages()).send(h.target(), Messages.HIDE_UNKNOWN, "{cmd}", "unregistered", "{suggestion}", "");

            when(h.target().hasPermission("group.secondary")).thenReturn(false);
            var promoted = new PlayerCommandPreprocessEvent(h.target(), "/pay player 5");
            service.command(promoted);
            assertFalse(promoted.isCancelled());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void altGroupsPermissionDenialWinsOverEffectiveRankGrant(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        try (HideService service = h.service(); var provider = mockStatic(LuckPermsProvider.class)) {
            var lp = mock(LuckPerms.class);
            provider.when(LuckPermsProvider::get).thenReturn(lp);
            var lpPlugin = mock(Plugin.class);
            when(h.server().getPluginManager().getPlugin("LuckPerms")).thenReturn(lpPlugin);
            when(lpPlugin.isEnabled()).thenReturn(true);
            var adapter = (PlayerAdapter<Player>) mock(PlayerAdapter.class);
            when(lp.getPlayerAdapter(Player.class)).thenReturn(adapter);
            var user = mock(User.class);
            when(adapter.getUser(h.target())).thenReturn(user);
            var context = mock(QueryOptions.class);
            when(adapter.getQueryOptions(h.target())).thenReturn(context);
            var group = mock(Group.class);
            when(group.getName()).thenReturn("secondary");
            when(user.getInheritedGroups(context)).thenReturn(List.of(group));
            var groupManager = mock(GroupManager.class);
            when(lp.getGroupManager()).thenReturn(groupManager);
            when(groupManager.getGroup("secondary")).thenReturn(group);
            var cached = mock(CachedDataManager.class);
            when(group.getCachedData()).thenReturn(cached);
            var data = mock(CachedPermissionData.class);
            when(cached.getPermissionData(context)).thenReturn(data);
            when(data.checkPermission("allium.pay")).thenReturn(Tristate.FALSE);

            Command pay = mock(Command.class);
            when(pay.getPermission()).thenReturn("allium.pay");
            when(pay.testPermissionSilent(h.target())).thenReturn(true);
            when(h.target().hasPermission("group.secondary")).thenReturn(true);
            when(h.target().hasPermission("group.vip")).thenReturn(true);
            HideHelpTest.set(service, "commands", Map.of("pay", pay));
            configureAltGroups(h, dir, true, List.of("pay"));

            var event = new PlayerCommandPreprocessEvent(h.target(), "/pay player 5");
            service.command(event);
            assertTrue(event.isCancelled());
            verify(h.messages()).send(h.target(), Messages.HIDE_NO_PERMISSION, "{cmd}", "pay");

            var roots = new ArrayList<>(List.of("pay"));
            service.roots(new PlayerCommandSendEvent(h.target(), roots));
            assertTrue(roots.isEmpty());
            assertTrue(service.helpEntries(h.target()).isEmpty());

            // A wildcard group permission is not membership when LuckPerms knows the player's parents.
            when(user.getInheritedGroups(context)).thenReturn(List.of());
            var nonAlt = new PlayerCommandPreprocessEvent(h.target(), "/pay player 5");
            service.command(nonAlt);
            assertFalse(nonAlt.isCancelled());
        }
    }

    private static void configureAltGroups(Harness h, Path dir, boolean whitelist, List<String> altCommands) throws Exception {
        configureAltGroups(h, dir, whitelist, altCommands, List.of("^"));
    }

    private static void configureAltGroups(Harness h, Path dir, boolean whitelist, List<String> altCommands,
                                           List<String> altCompletions) throws Exception {
        var root = new YamlConfiguration();
        root.set("modules.alts", true);
        root.set("alts.group", "Secondary");
        when(h.plugin().getConfig()).thenReturn(root);
        var hide = new YamlConfiguration();
        hide.set("settings.enabled", true);
        hide.set("groups.secondary.whitelist", whitelist);
        hide.set("groups.secondary.commands", altCommands);
        hide.set("groups.secondary.tabcompletes", altCompletions);
        hide.set("groups.vip.commands", List.of("*"));
        hide.set("groups.vip.tabcompletes", List.of("^"));
        hide.save(dir.resolve("hide.yml").toFile());
        h.service().prepareReload().publish();
    }

    @Test
    void tickRoutesRefreshAndUpdateCommandsToPlayerEntityRegion(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS)) {
            platform.when(BukkitServerThread::isFolia).thenReturn(true);
            platform.when(() -> BukkitServerThread.entity(h.plugin(), h.target())).thenReturn(h.targetOwner());

            // Join happens on target's region: caches viewer and queues command-tree update.
            when(h.targetOwner().isServerThread()).thenReturn(true);
            h.service().joined(new PlayerJoinEvent(h.target(), "joined"));
            assertNotNull(h.service().viewer(h.target().getUniqueId()));

            // Global tick must NOT call target.updateCommands() directly; it routes to targetOwner.
            when(h.targetOwner().isServerThread()).thenReturn(false);
            var updateTask = ArgumentCaptor.forClass(Runnable.class);
            h.service().tick();

            verify(h.target(), never()).updateCommands();
            verify(h.scheduler()).runOn(eq(h.targetOwner()), updateTask.capture(), any(), eq(0L));

            when(h.targetOwner().isServerThread()).thenReturn(true);
            updateTask.getValue().run();
            verify(h.target()).updateCommands();

            // Force a stale snapshot and verify two ticks coalesce into one in-flight regional refresh.
            var stale = new HideService.Viewer(h.service().settings(), List.of(), false, Map.of(), 0L, null, Set.of(), Set.of(), true);
            var viewersField = HideService.class.getDeclaredField("viewers");
            viewersField.setAccessible(true);
            @SuppressWarnings("unchecked")
            var viewers = (java.util.concurrent.ConcurrentHashMap<UUID, HideService.Viewer>) viewersField.get(h.service());
            viewers.put(h.target().getUniqueId(), stale);

            when(h.targetOwner().isServerThread()).thenReturn(false);
            var refreshTask = ArgumentCaptor.forClass(Runnable.class);
            h.service().tick();
            h.service().tick();
            verify(h.scheduler(), times(2)).runOn(eq(h.targetOwner()), refreshTask.capture(), any(), eq(0L));

            // If a replacement connection takes over, the stale task must not update the old player.
            Player replacement = player("Target", h.target().getUniqueId(), h.server());
            when(h.server().getPlayer(h.target().getUniqueId())).thenReturn(replacement);
            refreshTask.getValue().run();
            verify(h.target(), times(1)).updateCommands();
            verify(replacement, never()).updateCommands();
        } finally {
            h.service().close();
        }
    }

    @Test
    void aCommandAfterDemotionRefreshesPreviouslyVisibleWorldEditRoots(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        var config = YamlConfiguration.loadConfiguration(dir.resolve("hide.yml").toFile());
        config.set("settings.use-allium-permission-resolver", false);
        config.set("groups.builder.commands", List.of("//pos1", "//pos2"));
        config.set("groups.builder.tabcompletes", List.of("^"));
        HideHelpTest.set(h.service(), "settings", HideSettings.read(config, Map.of()));
        var sent = new ArrayList<List<String>>();
        doAnswer(invocation -> {
            var roots = new ArrayList<>(List.of("guarded", "/pos1", "/pos2"));
            h.service().roots(new PlayerCommandSendEvent(h.target(), roots));
            sent.add(List.copyOf(roots));
            return null;
        }).when(h.target()).updateCommands();

        try {
            when(h.target().hasPermission("group.builder")).thenReturn(true);
            h.service().joined(new PlayerJoinEvent(h.target(), "joined"));
            h.service().tick();
            assertEquals(List.of(List.of("/pos1", "/pos2")), sent);

            when(h.target().hasPermission("group.builder")).thenReturn(false);
            var command = new PlayerCommandPreprocessEvent(h.target(), "//pos1");
            h.service().command(command);
            assertTrue(command.isCancelled());
            h.service().tick();

            assertEquals(List.of(List.of("/pos1", "/pos2"), List.of("guarded")), sent);
        } finally {
            h.service().close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"resolve", "user"})
    void adminLookupRunsOnTargetRegionAndRepliesOnActorRegion(String action, @TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        when(h.actor().hasPermission(HideService.ADMIN)).thenReturn(true);
        boolean info = action.equals("user");
        Messages response = info ? Messages.HIDE_USER_INFO : Messages.HIDE_PERMISSION;

        try (var platform = mockStatic(BukkitServerThread.class, CALLS_REAL_METHODS)) {
            platform.when(BukkitServerThread::isFolia).thenReturn(true);
            platform.when(() -> BukkitServerThread.entity(h.plugin(), h.actor())).thenReturn(h.actorOwner());
            platform.when(() -> BukkitServerThread.entity(h.plugin(), h.target())).thenReturn(h.targetOwner());

            var targetTask = ArgumentCaptor.forClass(Runnable.class);
            h.service().admin(h.actor(), new String[]{action, "Target", info ? "info" : "/guarded"});

            verify(h.scheduler()).runOn(eq(h.targetOwner()), targetTask.capture(), any(), eq(0L));
            verify(h.messages(), never()).send(eq(h.actor()), eq(response), any(String[].class));

            when(h.actorOwner().isServerThread()).thenReturn(false);
            when(h.targetOwner().isServerThread()).thenReturn(true);
            var actorReply = ArgumentCaptor.forClass(Runnable.class);
            targetTask.getValue().run();

            verify(h.scheduler()).runOn(eq(h.actorOwner()), actorReply.capture(), any(), eq(0L));
            when(h.actorOwner().isServerThread()).thenReturn(true);
            actorReply.getValue().run();

            verify(h.messages()).send(eq(h.actor()), eq(response), any(String[].class));
        } finally {
            h.service().close();
        }
    }

    @Test
    void groupListAndEditsUseDirectRulesAndPreserveSlashAndWordBoundaries(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        Path file = dir.resolve("hide.yml");
        var config = YamlConfiguration.loadConfiguration(file.toFile());
        config.set("groups.Builder.commands", List.of("/Help", "Team   Join", "//wand", "wand"));
        config.set("groups.Builder.tabcompletes", List.of("^", "team leave"));
        config.set("groups.Builder.inherits.commands", List.of("default"));
        config.save(file.toFile());
        String before = Files.readString(file);
        var serverTasks = new LinkedBlockingQueue<Runnable>();
        when(h.scheduler().runOnServer(any())).thenAnswer(call -> {
            serverTasks.add(call.getArgument(0));
            return TaskHandle.NONE;
        });
        when(h.messages().resolve(Messages.INFO_NONE)).thenReturn("none");
        try (HideService service = h.service()) {
            service.prepareReload().publish();
            assertEquals(List.of(), service.complete(h.actor(), "group builder remove ".split(" ", -1)));
            when(h.actor().hasPermission(HideService.ADMIN)).thenReturn(true);
            assertEquals(List.of("list"), service.complete(h.actor(), "group Builder li".split(" ")));
            service.admin(h.actor(), "group BUILDER list".split(" "));
            verify(h.messages()).send(h.actor(), Messages.HIDE_GROUP_LIST, "{group}", "builder", "{mode}", "whitelist");
            verify(h.messages()).send(h.actor(), Messages.HIDE_GROUP_PARENTS, "{commands}", "default", "{tabs}", "none");
            verify(h.messages()).send(h.actor(), Messages.HIDE_COMMAND_RULES, "{count}", "4", "{rules}", "help, team join, //wand, wand");
            verify(h.messages()).send(h.actor(), Messages.HIDE_TAB_RULES, "{count}", "2", "{rules}", "^, team leave");
            var rules = service.complete(h.actor(), "group Builder remove ".split(" ", -1));
            assertTrue(rules.containsAll(List.of("-c", "-t", "-tc", "help", "//wand", "team join", "team leave")));
            assertFalse(rules.contains("guarded"), "inherited rules cannot be removed from the child");
            for (String action : List.of("add", "remove")) {
                String base = "group Builder " + action + " ";
                assertEquals(List.of("join"), service.complete(h.actor(), (base + "-c team J").split(" ")));
                assertEquals(List.of("leave"), service.complete(h.actor(), (base + "-t team ").split(" ", -1)));
                assertEquals(List.of("help,//wand"), service.complete(h.actor(), (base + "-tc help,//w").split(" ")));
                assertEquals(List.of("/help"), service.complete(h.actor(), (base + "/he").split(" ")));
                assertEquals(List.of(), service.complete(h.actor(), (base + "help,he").split(" ")));
            }
            assertEquals(before, Files.readString(file));
            service.admin(h.actor(), "group Builder remove -c help,team join,//wand".split(" "));
            applyEdit(serverTasks);
            assertEquals(List.of("wand"), YamlConfiguration.loadConfiguration(file.toFile()).getStringList("groups.Builder.commands"));
            assertEquals(List.of("wand"), service.complete(h.actor(), "group Builder remove -c ".split(" ", -1)));
        }
    }

    @Test
    void userInfoUsesPlayerExecutionRulesNativePermissionsAndVisibleNames(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        when(h.messages().resolve(Messages.INFO_YES)).thenReturn("yes");
        when(h.messages().resolve(Messages.INFO_NO)).thenReturn("no");
        when(h.messages().resolve(Messages.INFO_NONE)).thenReturn("none");
        var config = new YamlConfiguration();
        config.set("settings.enabled", true);
        config.set("groups.default.commands", List.of("help", "guarded", "team join"));
        config.set("groups.default.tabcompletes", List.of("tabonly"));
        config.set("groups.builder.commands", List.of("build", "market:*"));
        config.set("groups.builder.inherits.commands", List.of("default"));
        config.set("groups.restricted.whitelist", false);
        config.set("groups.restricted.commands", List.of("help"));
        Command allowed = mock(Command.class);
        when(allowed.getPermission()).thenReturn("example.allowed");
        when(allowed.testPermissionSilent(h.target())).thenReturn(true);
        Command denied = mock(Command.class);
        when(denied.getPermission()).thenReturn("example.guarded");
        try (HideService service = h.service()) {
            HideHelpTest.set(service, "settings", HideSettings.read(config, Map.of()));
            HideHelpTest.set(service, "commands", Map.of("help", allowed, "team", allowed, "guarded", denied,
                    "tabonly", allowed, "build", allowed, "other:help", allowed, "market:trade", allowed));
            String[] query = {"user", "Target", "info"};
            service.admin(h.actor(), query);
            verify(h.messages()).send(h.actor(), Messages.NO_PERMISSION);
            assertTrue(service.complete(h.actor(), new String[]{"user", "T"}).isEmpty());
            when(h.actor().hasPermission(HideService.ADMIN)).thenReturn(true);
            assertEquals(List.of("Target"), service.complete(h.actor(), new String[]{"user", "ta"}));
            assertEquals(List.of("info"), service.complete(h.actor(), new String[]{"user", "Target", "i"}));
            service.admin(h.actor(), query);
            verify(h.messages()).send(h.actor(), Messages.HIDE_USER_INFO, "{player}", "Target", "{groups}", "default",
                    "{enabled}", "yes", "{bypass}", "no");
            verify(h.messages()).send(h.actor(), Messages.HIDE_USER_COMMANDS, "{count}", "2", "{rules}", "/help, /team join");
            when(h.target().hasPermission("group.builder")).thenReturn(true);
            when(h.target().hasPermission("group.restricted")).thenReturn(true);
            service.admin(h.actor(), query);
            verify(h.messages()).send(h.actor(), Messages.HIDE_USER_INFO, "{player}", "Target", "{groups}", "builder, restricted",
                    "{enabled}", "yes", "{bypass}", "no");
            verify(h.messages()).send(h.actor(), Messages.HIDE_USER_COMMANDS, "{count}", "3", "{rules}", "/build, /market:trade, /team join");
            when(h.target().hasPermission(HideService.BYPASS)).thenReturn(true);
            service.admin(h.actor(), query);
            verify(h.messages()).send(h.actor(), Messages.HIDE_USER_INFO, "{player}", "Target", "{groups}", "builder, restricted",
                    "{enabled}", "yes", "{bypass}", "yes");
            var vanished = mock(org.bukkit.metadata.MetadataValue.class);
            when(vanished.asBoolean()).thenReturn(true);
            when(h.target().getMetadata("vanished")).thenReturn(List.of(vanished));
            assertTrue(service.complete(h.actor(), new String[]{"user", "ta"}).isEmpty());
            service.admin(h.actor(), query);
            service.admin(h.actor(), new String[]{"user", "Offline", "info"});
            verify(h.messages(), times(2)).send(h.actor(), Messages.CHAT_PLAYER_NOT_FOUND);
        }
    }

    @Test
    void fixSuppliesThePermissionForAnUnnamedBrigadierRequirement(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        when(h.actor().hasPermission(HideService.ADMIN)).thenReturn(true);
        var serverTasks = new LinkedBlockingQueue<Runnable>();
        when(h.scheduler().runOnServer(any())).thenAnswer(call -> {
            serverTasks.add(call.getArgument(0));
            return TaskHandle.NONE;
        });
        try (HideService service = h.service()) {
            HideHelpTest.set(service, "commands", Map.of("guarded", new UnnamedBrigadierCommand()));
            when(h.messages().resolve(Messages.INFO_NO)).thenReturn("no");
            service.admin(h.actor(), new String[]{"fix", "/guarded", "example.guarded"});
            applyEdit(serverTasks);
            service.admin(h.actor(), new String[]{"resolve", "Target", "/guarded"});
            verify(h.messages()).send(h.actor(), Messages.HIDE_PERMISSION, "{player}", "Target", "{command}", "/guarded",
                    "{source}", "override", "{permission}", "example.guarded", "{allowed}", "no");
            var denied = new PlayerCommandPreprocessEvent(h.target(), "/guarded");
            service.command(denied);
            assertTrue(denied.isCancelled());
            when(h.target().hasPermission("example.guarded")).thenReturn(true);
            var allowed = new PlayerCommandPreprocessEvent(h.target(), "/guarded");
            service.command(allowed);
            assertFalse(allowed.isCancelled());
        }
    }

    public static final class UnnamedBrigadierCommand extends Command {
        private final com.mojang.brigadier.tree.CommandNode<org.bukkit.command.CommandSender> node =
                com.mojang.brigadier.builder.LiteralArgumentBuilder.<org.bukkit.command.CommandSender>literal("guarded").build();

        UnnamedBrigadierCommand() { super("guarded"); }

        public static org.bukkit.command.CommandSender getListener(org.bukkit.command.CommandSender sender) { return sender; }

        @Override
        public boolean execute(org.bukkit.command.CommandSender sender, String label, String[] args) {
            throw new AssertionError("Hide must not execute the command when resolving it");
        }
    }

    @Test
    void inheritParentAddsBothScopesAndKeepsExistingParents(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        when(h.actor().hasPermission(HideService.ADMIN)).thenReturn(true);
        var serverTasks = new LinkedBlockingQueue<Runnable>();
        when(h.scheduler().runOnServer(any())).thenAnswer(call -> {
            serverTasks.add(call.getArgument(0));
            return TaskHandle.NONE;
        });
        Path file = dir.resolve("hide.yml");
        var config = YamlConfiguration.loadConfiguration(file.toFile());
        config.set("groups.Builders.commands", List.of("build"));
        config.set("groups.Builders.tabcompletes", List.of("build"));
        config.set("groups.Existing.commands", List.of("help"));
        config.set("groups.default.inherits.commands", List.of("Existing"));
        config.save(file.toFile());
        try (HideService service = h.service()) {
            service.prepareReload().publish();
            assertEquals(List.of("builders"), service.complete(h.actor(), new String[]{"group", "default", "inherit", "BU"}));
            service.admin(h.actor(), new String[]{"group", "default", "inherit", "BUILDERS"});
            applyEdit(serverTasks);
            var saved = YamlConfiguration.loadConfiguration(file.toFile());
            assertEquals(List.of("Existing", "builders"), saved.getStringList("groups.default.inherits.commands"));
            assertEquals(List.of("builders"), saved.getStringList("groups.default.inherits.tabcompletes"));
            var group = service.settings().policy().select(List.of("default")).get(0);
            assertTrue(group.allowsNormalized("help", false));
            assertTrue(group.allowsNormalized("build", false));
            assertTrue(group.allowsNormalized("build", true));
        }
    }

    @Test
    void hideGroupShortcutsSaveAndApplyEdits(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        Path file = dir.resolve("hide.yml");
        when(h.actor().hasPermission(HideService.ADMIN)).thenReturn(true);
        var serverTasks = new LinkedBlockingQueue<Runnable>();
        when(h.scheduler().runOnServer(any())).thenAnswer(call -> {
            serverTasks.add(call.getArgument(0));
            return TaskHandle.NONE;
        });

        try (HideService service = h.service()) {
            assertEquals(List.of("blacklist", "whitelist"), service.complete(h.actor(), new String[]{"creategroup", "Builders", ""}));
            service.admin(h.actor(), new String[]{"creategroup", "Builders", "blacklist"});
            applyEdit(serverTasks);
            assertFalse(service.settings().policy().select(List.of("builders")).get(0).whitelist());
            assertEquals(List.of("builders"), service.complete(h.actor(), new String[]{"removegroup", "BU"}));

            var config = YamlConfiguration.loadConfiguration(file.toFile());
            config.set("groups.default.inherits.commands", List.of("Builders", "other"));
            config.set("groups.default.inherits.tabcompletes", List.of("BUILDERS"));
            config.set("groups.other.commands", List.of("help"));
            config.save(file.toFile());
            String beforeRemoval = Files.readString(file);

            service.admin(h.actor(), new String[]{"removegroup", "BUILDERS"});
            applyEdit(serverTasks);
            assertEquals(Set.of("default", "other"), service.settings().policy().groupNames());
            var saved = YamlConfiguration.loadConfiguration(file.toFile());
            assertEquals(List.of("other"), saved.getStringList("groups.default.inherits.commands"));
            assertEquals(List.of(), saved.getStringList("groups.default.inherits.tabcompletes"));
            assertEquals(beforeRemoval, Files.readString(dir.resolve("hide.yml.before-edit")));
        }
    }

    private static void applyEdit(LinkedBlockingQueue<Runnable> serverTasks) throws InterruptedException {
        Runnable validate = serverTasks.poll(5, TimeUnit.SECONDS);
        assertNotNull(validate, "Hide edit did not reach validation");
        validate.run();
        Runnable publish = serverTasks.poll(5, TimeUnit.SECONDS);
        assertNotNull(publish, "Hide edit did not reach publication");
        publish.run();
    }

    @Test
    void implicitAddUsesTheCommandsListWhenTabCompletionFollowsIt(@TempDir Path dir) throws Exception {
        Harness h = harness(dir);
        Path file = dir.resolve("hide.yml");
        when(h.actor().hasPermission(HideService.ADMIN)).thenReturn(true);
        var config = YamlConfiguration.loadConfiguration(file.toFile());
        config.set("groups.default.tabcompletes", List.of("^", "tab-only"));
        config.set("groups.other.commands", List.of("guarded"));
        config.set("groups.other.tabcompletes", List.of("guarded"));
        config.save(file.toFile());
        var serverTasks = new LinkedBlockingQueue<Runnable>();
        when(h.scheduler().runOnServer(any())).thenAnswer(call -> {
            serverTasks.add(call.getArgument(0));
            return TaskHandle.NONE;
        });

        try (HideService service = h.service()) {
            service.prepareReload().publish();
            service.admin(h.actor(), new String[]{"group", "default", "add", "help"});
            applyEdit(serverTasks);
            var saved = YamlConfiguration.loadConfiguration(file.toFile());
            assertEquals(List.of("guarded", "help"), saved.getStringList("groups.default.commands"));
            assertEquals(List.of("^", "tab-only"), saved.getStringList("groups.default.tabcompletes"));
            assertTrue(service.settings().policy().select(List.of("default")).get(0).allowsNormalized("help", true));
            verify(h.messages()).send(h.actor(), Messages.HIDE_ADDED_FOLLOWING_COMMANDS);

            service.admin(h.actor(), new String[]{"group", "default", "add", "-tc", "home"});
            applyEdit(serverTasks);
            service.admin(h.actor(), new String[]{"group", "other", "add", "help"});
            applyEdit(serverTasks);
            saved = YamlConfiguration.loadConfiguration(file.toFile());
            assertEquals(List.of("^", "tab-only", "home"), saved.getStringList("groups.default.tabcompletes"));
            assertEquals(List.of("guarded", "help"), saved.getStringList("groups.other.tabcompletes"));
            verify(h.messages(), times(2)).send(h.actor(), Messages.HIDE_UPDATED);
        }
    }
}
