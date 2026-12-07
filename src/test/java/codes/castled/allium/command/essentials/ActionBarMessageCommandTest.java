package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.text.TextAnimator;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** {@code /actionbarmsg}: who it reaches, for how long, and whether colours stay. */
class ActionBarMessageCommandTest {

    private PluginStart plugin;
    private Server server;
    private TextAnimator animator;
    private MessageManager messages;
    private CommandSender console;
    private Player steve;
    private Player alex;
    private ActionBarMessageCommand command;

    @BeforeEach
    void setUp() {
        plugin = mock(PluginStart.class);
        server = mock(Server.class);
        animator = mock(TextAnimator.class);
        messages = mock(MessageManager.class);
        console = mock(CommandSender.class);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getTextAnimator()).thenReturn(animator);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(messages.resolve(eq(Messages.ACTIONBAR_EVERYONE), any(String[].class))).thenReturn("everyone");
        when(messages.resolve(eq(Messages.ACTIONBAR_FOR), any(String[].class))).thenAnswer(inv -> " &afor &f" + inv.getArgument(2));
        when(animator.now()).thenReturn(1_000L);
        steve = player("Steve");
        alex = player("Alex");
        doReturn(List.of(steve, alex)).when(server).getOnlinePlayers();
        when(server.getPlayer("Steve")).thenReturn(steve);
        when(server.getPlayer("Alex")).thenReturn(alex);
        command = new ActionBarMessageCommand(plugin);
    }

    private static Player player(String name) {
        Player player = mock(Player.class);
        when(player.getName()).thenReturn(name);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isOnline()).thenReturn(true);
        return player;
    }

    private void run(CommandSender sender, String... args) {
        command.execute(new BukkitCommandContext(plugin, ActionBarMessageCommand.SPEC, sender, "actionbarmsg", args));
    }

    @Test
    void argumentsAreTargetsAnOptionalTimeAndTheMessage() {
        var request = ActionBarMessageCommand.parse(new String[]{"Steve", "-t:1m", "Server", "restarts", "soon"});
        assertEquals(new ActionBarMessageCommand.Request("Steve", 60_000L, "Server restarts soon", false), request);
        assertEquals(ActionBarMessageCommand.DEFAULT_MILLIS, ActionBarMessageCommand.parse(new String[]{"all", "Hi"}).millis());
        assertTrue(ActionBarMessageCommand.parse(new String[]{"all", "-clear"}).clear());
        assertFalse(ActionBarMessageCommand.parse(new String[]{"all", "-clear", "now"}).clear(), "-clear with words after it is a message");
        assertNull(ActionBarMessageCommand.parse(new String[]{"all"}));
        assertNull(ActionBarMessageCommand.parse(new String[]{"all", "-t:10"}), "a time needs a message");
        assertNull(ActionBarMessageCommand.parse(new String[]{"all", "-t:soon", "Hi"}));
    }

    @Test
    void aTimeIsSecondsOrADurationUpToADay() {
        assertEquals(OptionalLong.of(10_000L), ActionBarMessageCommand.duration("10"));
        assertEquals(OptionalLong.of(90_000L), ActionBarMessageCommand.duration("1m30s"));
        assertEquals(OptionalLong.empty(), ActionBarMessageCommand.duration("0"));
        assertEquals(OptionalLong.empty(), ActionBarMessageCommand.duration("2d"));
    }

    @Test
    void withoutTheColourPermissionTheMessageIsPlainButKeepsPlaceholders() {
        assertEquals("Hello {player}", ActionBarMessageCommand.template("&aHello <bold>{player}</bold>", false));
        assertEquals("&aHello {player}", ActionBarMessageCommand.template("&aHello {player}", true));
    }

    @Test
    void everyoneGetsItAndSoDoPlayersWhoJoinWhileItLasts() {
        run(console, "all", "-t:10", "&aRestart", "in", "{animation:dots}");
        verify(animator).showOverlay(steve, "actionbarmsg", "Restart in {animation:dots}", 11_000L);
        verify(animator).showOverlay(alex, "actionbarmsg", "Restart in {animation:dots}", 11_000L);
        verify(messages).send(console, Messages.ACTIONBAR_SHOWN, "{targets}", "everyone", "{duration}", " &afor &f10s");

        Player sam = player("Sam");
        command.joined(new PlayerJoinEvent(sam, "joined"));
        verify(animator).showOverlay(sam, "actionbarmsg", "Restart in {animation:dots}", 11_000L);

        when(animator.now()).thenReturn(11_000L);
        Player late = player("Late");
        command.joined(new PlayerJoinEvent(late, "joined"));
        verify(animator, never()).showOverlay(eq(late), anyString(), anyString(), anyLong());
        assertNull(command.broadcast(), "an ended message is forgotten");
    }

    @Test
    void namedPlayersAndClearing() {
        when(console.hasPermission(ActionBarMessageCommand.COLOR)).thenReturn(true);
        run(console, "Steve,Alex", "&bHi");
        verify(animator).showOverlay(steve, "actionbarmsg", "&bHi", 4_000L);
        verify(animator).showOverlay(alex, "actionbarmsg", "&bHi", 4_000L);
        assertNull(command.broadcast(), "named players do not reach later joiners");

        run(console, "Steve", "-clear");
        verify(animator).clearOverlay(steve, "actionbarmsg");
        verify(animator, never()).clearOverlay(eq(alex), anyString());
        verify(messages).send(console, Messages.ACTIONBAR_CLEARED, "{targets}", "Steve");

        run(console, "all", "Hi");
        run(console, "@a", "-clear");
        assertNull(command.broadcast());
    }

    @Test
    void unknownPlayersAndSelectorsAreReported() {
        run(console, "Nobody", "Hi");
        verify(messages).send(console, Messages.PLAYER_NOT_FOUND, "{player}", "Nobody");
        run(console, "Nobody,Else", "Hi");
        verify(messages).send(console, Messages.ACTIONBAR_NO_TARGETS);
        verify(animator, never()).showOverlay(any(), anyString(), anyString(), anyLong());

        run(console, "@s", "Hi");
        run(console, "@x", "Hi");
        verify(animator, never()).showOverlay(any(), anyString(), anyString(), anyLong());

        run(steve, "@s", "Hi");
        verify(animator).showOverlay(steve, "actionbarmsg", "Hi", 4_000L);
    }
}
