package codes.castled.allium.command;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.BurnCommand;
import codes.castled.allium.command.essentials.ExtCommand;
import codes.castled.allium.command.essentials.FeedCommand;
import codes.castled.allium.command.spec.CommandFamilyPolicy;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.portable.SilentActions;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.Invocation;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SilentCommandsTest {

    private PluginStart plugin;
    private MessageManager messages;
    private YamlConfiguration config;
    private CommandFamilyPolicy policy;
    private Command command;
    private Player alice;
    private Player bob;
    private ConsoleCommandSender console;

    @BeforeEach
    void setUp() {
        plugin = mock(PluginStart.class);
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        messages = mock(MessageManager.class);
        when(plugin.getMessageManager()).thenReturn(messages);
        config = new YamlConfiguration();
        when(plugin.getConfig()).thenReturn(config);
        policy = new CommandFamilyPolicy();
        policy.registerSpecs(List.of(CoreCommandSpecs.FEED, CoreCommandSpecs.EXT, CoreCommandSpecs.BURN));
        policy.initializeStartup(List.of());
        command = mock(Command.class);
        alice = player("Alice");
        bob = player("Bob");
        console = mock(ConsoleCommandSender.class);
        when(server.getPlayer("Bob")).thenReturn(bob);
        for (CommandSender staff : List.of(alice, console)) {
            for (String node : List.of("allium.feed", "allium.feed.others", "allium.ext", "allium.ext.others", "allium.burn")) {
                when(staff.hasPermission(node)).thenReturn(true);
            }
        }
    }

    private static Player player(String name) {
        Player player = mock(Player.class);
        when(player.getName()).thenReturn(name);
        when(player.getUniqueId()).thenReturn(UUID.nameUUIDFromBytes(name.getBytes()));
        when(player.isOnline()).thenReturn(true);
        return player;
    }

    private BukkitCommandRenderer feed() {
        return new BukkitCommandRenderer(plugin, policy, new FeedCommand(plugin));
    }

    /** Every MessageManager#send(recipient, Messages, String...) made to {@code recipient}. */
    private List<List<Object>> sentTo(CommandSender recipient) {
        return mockingDetails(messages).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("send") && i.getRawArguments()[0] == recipient
                        && i.getRawArguments()[1] instanceof Messages)
                .map(Invocation::getArguments)
                .map(Arrays::asList)
                .toList();
    }

    @Test
    void byDefaultTheTargetIsToldWithoutTheStaffName() {
        feed().onCommand(alice, command, "feed", new String[]{"Bob"});
        verify(bob).setFoodLevel(20);
        assertEquals(List.of(List.of(bob, Messages.FEED)), sentTo(bob));
    }

    @Test
    void verboseReceiveMessagesNamesTheStaffMember() {
        config.set(SilentActions.CONFIG_KEY, true);
        feed().onCommand(alice, command, "feed", new String[]{"Bob"});
        assertEquals(List.of(List.of(bob, Messages.FEED_BY, "{staff}", "Alice")), sentTo(bob));

        new BukkitCommandRenderer(plugin, policy, new ExtCommand(plugin)).onCommand(console, command, "ext", new String[]{"Bob"});
        verify(bob).setFireTicks(0);
        assertTrue(sentTo(bob).contains(List.of(bob, Messages.UTILITY_EXT_SELF_BY, "{staff}", "Console")));
    }

    @Test
    void silentTellsTheTargetNothingWhereverTheFlagIs() {
        config.set(SilentActions.CONFIG_KEY, true);
        when(alice.hasPermission(SilentActions.PERMISSION)).thenReturn(true);
        feed().onCommand(alice, command, "feed", new String[]{"-s", "Bob"});
        feed().onCommand(alice, command, "feed", new String[]{"Bob", "-S"});
        verify(bob, org.mockito.Mockito.times(2)).setFoodLevel(20);
        assertEquals(List.of(), sentTo(bob));
    }

    @Test
    void bypassStillSeesWhoActed() {
        when(alice.hasPermission(SilentActions.PERMISSION)).thenReturn(true);
        when(bob.hasPermission(SilentActions.BYPASS)).thenReturn(true);
        feed().onCommand(alice, command, "feed", new String[]{"Bob", "-s"});
        assertEquals(List.of(List.of(bob, Messages.FEED_BY, "{staff}", "Alice")), sentTo(bob));
    }

    @Test
    void theFlagNeedsItsPermission() {
        feed().onCommand(alice, command, "feed", new String[]{"Bob", "-s"});
        verify(bob, never()).setFoodLevel(20);
        assertEquals(List.of(List.of(alice, Messages.SILENT_NO_PERMISSION)), sentTo(alice));
    }

    @Test
    void acting_on_yourself_is_unchanged_by_the_flag() {
        when(alice.hasPermission(SilentActions.PERMISSION)).thenReturn(true);
        config.set(SilentActions.CONFIG_KEY, true);
        when(plugin.getServer().getPlayer("Alice")).thenReturn(alice);
        feed().onCommand(alice, command, "feed", new String[]{"Alice", "-s"});
        verify(alice).setFoodLevel(20);
    }

    @Test
    void tabCompletionOffersTheFlagOnlyWithPermission() {
        assertFalse(String.valueOf(feed().onTabComplete(alice, command, "feed", new String[]{"Bob", "-"})).contains("-s"));
        when(alice.hasPermission(SilentActions.PERMISSION)).thenReturn(true);
        assertEquals(List.of("-s"), feed().onTabComplete(alice, command, "feed", new String[]{"Bob", "-"}));
    }

    @Test
    void burnIsSilentOnlyWithPermissionAndNotifiesTargetsWhoBypassSilence() {
        var burn = new BukkitCommandRenderer(plugin, policy, new BurnCommand(plugin));
        burn.onCommand(alice, command, "burn", new String[]{"Bob", "7", "-s"});
        verify(bob, never()).setFireTicks(140);
        when(alice.hasPermission(SilentActions.PERMISSION)).thenReturn(true);
        burn.onCommand(alice, command, "burn", new String[]{"Bob", "7", "-s"});
        verify(bob).setFireTicks(140);
        assertEquals(List.of(), sentTo(bob));
        when(bob.hasPermission(SilentActions.BYPASS)).thenReturn(true);
        burn.onCommand(alice, command, "burn", new String[]{"Bob", "8", "-s"});
        assertEquals(List.of(List.of(bob, Messages.UTILITY_BURN_NOTICE_BY,
                "{seconds}", "8", "{staff}", "Alice")), sentTo(bob));
    }

    @Test
    void everyNamedMessageMatchesItsPlainMessagePlusTheStaffName() {
        Pattern placeholder = Pattern.compile("\\{[a-z]+}");
        int named = 0;
        for (Messages message : Messages.values()) {
            if (!message.getKey().endsWith(SilentActions.NAMED_SUFFIX)) continue;
            String baseKey = message.getKey().substring(0, message.getKey().length() - SilentActions.NAMED_SUFFIX.length());
            Messages base = Messages.fromKey(baseKey);
            assertNotNull(base, message.getKey());
            Set<String> expected = placeholders(placeholder, base.getDefault());
            expected.remove("{player}");
            expected.add("{staff}");
            assertEquals(expected, placeholders(placeholder, message.getDefault()), message.getKey());
            named++;
        }
        assertTrue(named >= 16, "named twins: " + named);
    }

    private static Set<String> placeholders(Pattern pattern, String text) {
        Set<String> found = new TreeSet<>();
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) found.add(matcher.group());
        return found;
    }
}
