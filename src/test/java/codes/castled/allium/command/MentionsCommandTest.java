package codes.castled.allium.command;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.PlayerToggles.Outcome;
import codes.castled.allium.api.PlayerToggles.Result;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.preference.BukkitToggleRegistry;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MentionsCommandTest {

    private PluginStart plugin;
    private MessageManager messages;
    private BukkitToggleRegistry toggles;
    private Player player;

    @BeforeEach
    void setUp() {
        plugin = mock(PluginStart.class);
        messages = mock(MessageManager.class);
        toggles = mock(BukkitToggleRegistry.class);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return TaskHandle.NONE; }).when(scheduler).runOnServer(any(Runnable.class));
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getMessageManager()).thenReturn(messages);
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        player = mock(Player.class);
        when(player.getName()).thenReturn("Steve");
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(anyString())).thenReturn(true);
        when(toggles.label(player, "mentions")).thenReturn(Optional.of("Mentions"));
    }

    private void run(CommandSender sender, String... args) {
        new MentionsCommand(plugin, toggles).execute(new BukkitCommandContext(plugin, CoreCommandSpecs.MENTIONS, sender, "mentions", args));
    }

    private void answers(Boolean requested, Result result) {
        when(toggles.set(eq(player), eq("mentions"), requested == null ? isNull() : eq(requested)))
                .thenReturn(CompletableFuture.completedFuture(result));
    }

    @Test
    void itFlipsOrSetsTheMentionsToggleAndSaysWhereItLanded() {
        answers(null, new Result(Outcome.APPLIED, false));
        run(player);
        verify(messages).send(player, Messages.TOGGLE_OFF, "{setting}", "Mentions");

        answers(true, new Result(Outcome.APPLIED, true));
        run(player, "ON");
        verify(messages).send(player, Messages.TOGGLE_ON, "{setting}", "Mentions");

        answers(false, new Result(Outcome.DENIED, null));
        run(player, "off");
        verify(messages).send(player, Messages.NO_PERMISSION, "{cmd}", "mentions");
    }

    @Test
    void anythingButOnOrOffShowsTheUsageAndTheConsoleIsTurnedAway() {
        run(player, "maybe");
        run(player, "on", "now");
        verify(toggles, never()).set(any(), anyString(), any());

        CommandSender console = mock(CommandSender.class);
        run(console);
        verify(messages).send(console, Messages.PLAYER_ONLY);

        var command = new MentionsCommand(plugin, toggles);
        assertEquals(Optional.of(List.of("on", "off")), command.customCompletions(player, "mentions", new String[]{""}));
        assertEquals(Optional.of(List.of("off")), command.customCompletions(player, "mentions", new String[]{"of"}));
        assertEquals(Optional.of(List.of()), command.customCompletions(player, "mentions", new String[]{"on", ""}));
    }
}
