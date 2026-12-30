package codes.castled.allium.discord.bridge;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageType;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Pure message construction and simulated events. No credentials, gateway or REST requests. */
class DiscordBotTest {
    @TempDir Path folder;
    private final DiscordService service = mock(DiscordService.class);

    private DiscordBot bot(boolean inbound, boolean commands, boolean links) {
        DiscordSettings settings = new DiscordSettings(folder, """
                bot:
                  guild-id: '101'
                  channel-id: '202'
                  discord-to-game: %s
                  commands: %s
                  linking: %s
                """.formatted(inbound, commands, links), key -> null);
        return new DiscordBot(settings, service, message -> {});
    }

    @Test
    void offlineBotStaysIdleAndLimitsCommandsPerUser() {
        try (var bot = bot(false, true, false)) {
            bot.start();
            assertFalse(bot.send(new DiscordPayload("test", "hello", 1, List.of(), false)));
            assertTrue(bot.admit("one", 0));
            assertFalse(bot.admit("one", 1));
            assertTrue(bot.admit("two", 2));
            assertTrue(bot.admit("one", TimeUnit.SECONDS.toNanos(4)));
        }
        verifyNoInteractions(service);
    }

    @Test
    void slashOptionsAreScopedToTheIntendedCommands() {
        var base = DiscordBot.commands(false);
        assertEquals(List.of("playerlist", "playerinfo", "resourcepack", "item", "inv", "ender", "armor", "offhand"),
                base.stream().map(SlashCommandData::getName).toList());
        assertEquals(1, base.stream().mapToInt(c -> c.getOptions().size()).sum());
        assertFalse(base.get(1).getOptions().get(0).isRequired());
        var linking = DiscordBot.commands(true);
        assertEquals(10, linking.size());
        assertEquals("unlink", linking.get(9).getName());
        var options = linking.get(8).getOptions();
        assertEquals(List.of("player", "code"), options.stream().map(OptionData::getName).toList());
        assertTrue(options.get(0).isRequired());
        assertFalse(options.get(1).isRequired());
    }

    @Test
    void embedsAreInlineWithoutRepeatedBodyOrMentions() {
        var image = new DiscordPayload.Image("inventory.png", new byte[]{1, 2}, "Player");
        var payload = new DiscordPayload("Player", "@everyone <@123>", 0x563dda, List.of(image, image), false);
        try (var data = DiscordBot.message(payload)) {
            assertTrue(data.getContent() == null || data.getContent().isBlank());
            assertTrue(data.getAllowedMentions().isEmpty());
            assertFalse(data.isMentionRepliedUser());
            assertEquals(2, data.getAttachments().size());
            assertEquals(2, data.getEmbeds().size());
            assertEquals(payload.text(), data.getEmbeds().get(0).getDescription());
            assertNull(data.getEmbeds().get(0).getFooter());
            assertNull(data.getEmbeds().get(1).getDescription());
            assertNotEquals(data.getAttachments().get(0).getName(), data.getAttachments().get(1).getName());
            for (int i = 0; i < 2; i++) {
                assertEquals("attachment://" + data.getAttachments().get(i).getName(),
                        data.getEmbeds().get(i).getImage().getUrl());
            }
        }
    }

    @Test
    void inboundOnlyAcceptsHumanTextInTheConfiguredChannelAndGuild() {
        var event = mock(MessageReceivedEvent.class);
        var guild = mock(Guild.class);
        var channel = mock(MessageChannelUnion.class);
        var author = mock(User.class);
        var message = mock(Message.class);
        when(event.isFromGuild()).thenReturn(true);
        when(event.getGuild()).thenReturn(guild);
        when(event.getChannel()).thenReturn(channel);
        when(event.getAuthor()).thenReturn(author);
        when(author.getEffectiveName()).thenReturn("Alex");
        when(event.getMessage()).thenReturn(message);
        when(message.getType()).thenReturn(MessageType.DEFAULT);
        when(message.getContentDisplay()).thenReturn("Hello");
        when(guild.getId()).thenReturn("101");
        when(channel.getId()).thenReturn("202");
        bot(false, true, true).onMessageReceived(event);
        try (var bot = bot(true, true, true)) {
            when(guild.getId()).thenReturn("999");
            bot.onMessageReceived(event);
            when(guild.getId()).thenReturn("101");
            when(channel.getId()).thenReturn("999");
            bot.onMessageReceived(event);
            when(channel.getId()).thenReturn("202");
            when(event.isWebhookMessage()).thenReturn(true);
            bot.onMessageReceived(event);
            when(event.isWebhookMessage()).thenReturn(false);
            when(author.isBot()).thenReturn(true);
            bot.onMessageReceived(event);
            when(author.isBot()).thenReturn(false);
            verifyNoInteractions(service);
            bot.onMessageReceived(event);
            verify(service).incoming("Alex", "Hello");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void linkAlwaysDefersPrivatelyAndNeverPublishesEvenAnUnmarkedReply() {
        var event = mock(SlashCommandInteractionEvent.class);
        var guild = mock(Guild.class);
        var user = mock(User.class);
        var callback = mock(ReplyCallbackAction.class);
        var hook = mock(InteractionHook.class);
        WebhookMessageEditAction<Message> edit = mock(WebhookMessageEditAction.class, RETURNS_SELF);
        when(event.isGuildCommand()).thenReturn(true);
        when(event.getGuild()).thenReturn(guild);
        when(guild.getId()).thenReturn("101");
        when(event.getChannelId()).thenReturn("202");
        when(event.getUser()).thenReturn(user);
        when(user.getId()).thenReturn("303");
        when(event.getName()).thenReturn("link");
        when(event.getOption(eq("player"), eq(""), any(Function.class))).thenReturn("Alex");
        when(event.getOption(eq("code"), eq(""), any(Function.class))).thenReturn("0012");
        when(event.deferReply(true)).thenReturn(callback);
        doAnswer(call -> {
            call.<Consumer<InteractionHook>>getArgument(0).accept(hook);
            return null;
        }).when(callback).queue(any(), any());
        when(hook.editOriginal(any(MessageEditData.class))).thenReturn(edit);
        when(service.command("303", "link", "Alex", "0012")).thenReturn(CompletableFuture.completedFuture(
                new DiscordPayload("Account", "Linked", 1, List.of(), false)));
        bot(false, false, true).onSlashCommandInteraction(event);
        bot(false, true, false).onSlashCommandInteraction(event);
        verifyNoInteractions(service);
        verify(event, never()).deferReply(anyBoolean());
        bot(false, true, true).onSlashCommandInteraction(event);
        verify(event).deferReply(true);
        var data = ArgumentCaptor.forClass(MessageEditData.class);
        verify(hook).editOriginal(data.capture());
        assertEquals("Linked", data.getValue().getEmbeds().get(0).getDescription());
        verify(hook, never()).deleteOriginal();
    }
}
