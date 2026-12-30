package codes.castled.allium.brigadier;

import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.chatshare.ChatShares;
import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeChatChannels;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.TeleportRequests;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.suggestion.Suggestion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeChatShowTest {
    @TempDir Path folder;
    private TestPlatform platform;
    private TestPlatform.Player alex, sam;
    private final CommandDispatcher<TestPlatform.Source> dispatcher = new CommandDispatcher<>();
    private final NativeModeration.SessionState moderation = new NativeModeration.SessionState();
    private long now = 1000;
    private final NativePlayerInfo.SessionState sessions = new NativePlayerInfo.SessionState(() -> now);
    private final NativeDiscordRelay discord = mock(NativeDiscordRelay.class);
    private final List<String> messages = new ArrayList<>();
    private final List<ChatShare> previews = new ArrayList<>();
    private boolean accepting = true;
    private AutoCloseable relay;

    @BeforeEach
    void setup() {
        platform = new TestPlatform(folder);
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), sessions, new NativeTextPages.BroadcastState(), moderation, discord);
        alex = platform.join("Alex", false);
        sam = platform.join("Sam", true);
        alex.ping = 42;
        platform.shareItems.put("item", List.of(new ChatShare.Item(0, "minecraft:diamond_sword", "BlAdE [inv]", 1, 3, 10, true)));
        platform.shareItems.put("offhand", List.of(new ChatShare.Item(40, "minecraft:ender_pearl", "", 8, 0, 0, false)));
        relay = ChatShares.connect((channel, player, text, shares) -> {
            messages.add(channel + "/" + player + "/" + text);
            previews.addAll(shares);
            return accepting;
        });
    }

    @AfterEach
    void disconnect() throws Exception {
        if (relay != null) relay.close();
    }

    private boolean chat(TestPlatform.Player from, String line) {
        return NativeChatCommands.handleChat(platform, from.source(), from, line, sessions, moderation, discord);
    }

    private List<String> complete(String input, TestPlatform.Player player) {
        return dispatcher.getCompletionSuggestions(dispatcher.parse(input, player.source())).join().getList()
                .stream().map(Suggestion::getText).toList();
    }

    private void config(String text) throws Exception {
        Files.writeString(folder.resolve("modules/chat.yml"), text);
        platform.config.reload();
    }

    @Test
    void customNamesTakePrecedenceOverInventoryAliasesEvenWhenPermissionIsMissing() throws Exception {
        config("""
                chat:
                  inventory:
                    inventory-tokens: ['[bag]', '[status]']
                  tokens:
                    status:
                      match: ['[bag]', '[status]']
                      text: Online
                """);
        assertEquals(1, dispatcher.execute("showchat status", sam.source()));
        assertEquals(List.of("global/Sam/Online"), messages);
        assertFalse(complete("chatshow stat", alex).contains("status"));
        assertEquals(0, dispatcher.execute("viewchat status", alex.source()));
        assertTrue(platform.captures.isEmpty());
        assertTrue(previews.isEmpty());
    }

    @Test
    void publicChatCapturesOnceInOrderAndTheAddonReplacesOnlyThePublicWebhook() {
        assertTrue(chat(alex, "hi [HAND] [i] [ping] [off]"));
        assertEquals(List.of("item", "offhand"), platform.captures);
        assertEquals(List.of("global/Alex/hi [BlAdE [inv]] [i] [42ms] [Ender Pearl x8]"), messages);
        assertEquals(List.of("item", "offhand"), previews.stream().map(p -> p.type).toList());
        assertTrue(sam.text().get(0).endsWith("hi [BlAdE [inv]] [i] [42ms] [Ender Pearl x8]"));
        assertTrue(sam.lines.get(0).parts().stream().anyMatch(part ->
                part.hover != null && part.hover.contains("7/10") && part.hover.contains("minecraft:diamond_sword")));
        verifyNoInteractions(discord);
        accepting = false;
        assertTrue(chat(alex, "backup [ping]"));
        verify(discord).postChat(platform.config, "global", alex.id, "Alex", "Alex", "backup [42ms]");
    }

    @Test
    void commandAliasesUseTheSamePreviewsAndTabCompletesTheirTypes() throws Exception {
        assertTrue(complete("chatshow ", alex).containsAll(List.of("item", "i", "hand", "inv", "inventory", "e",
                "ec", "ender", "enderchest", "armor", "armour", "off", "offhand", "ping", "loc", "pos", "money",
                "m", "bal", "playtime", "gametime", "time")));
        assertEquals(List.of("armor", "armour"), complete("viewchat ar", alex));
        assertEquals(1, dispatcher.execute("chatshow inventory", alex.source()));
        assertEquals(1, dispatcher.execute("viewchat E", alex.source()));
        assertEquals(1, dispatcher.execute("showchat armour", alex.source()));
        assertEquals(1, dispatcher.execute("allium:chatshow off", alex.source()));
        assertEquals(List.of("inv", "ender", "armor", "offhand"), platform.captures);
        assertTrue(sam.text().get(0).contains("[Alex's Inventory]"));
        assertTrue(sam.text().get(1).contains("[Alex's Ender Chest]"));
        assertTrue(sam.text().get(2).contains("[Alex's Armor]"));
        assertEquals(0, dispatcher.execute("chatshow unknown", alex.source()));
        assertEquals(0, dispatcher.execute("chatshow item", platform.consoleSource()));
        assertEquals(4, messages.size());
    }

    @Test
    void permissionsAndModerationAreCheckedBeforeCapturingOrRelaying() throws Exception {
        try (var permissions = mockStatic(NativePermissions.class, CALLS_REAL_METHODS)) {
            permissions.when(() -> NativePermissions.has(alex.id, "allium.chat.inventory", true)).thenReturn(false);
            assertFalse(complete("chatshow ", alex).contains("inv"));
            assertEquals(0, dispatcher.execute("chatshow inv", alex.source()));
            assertTrue(chat(alex, "[inventory]"));
            assertEquals(List.of("global/Alex/[inventory]"), messages);
            assertNull(NativeChatCommands.discordSnapshot(platform, alex.source(), "inv", moderation));
        }
        assertTrue(new NativeModeration(folder).mute(alex.id, alex.name, "staff", 0, "Quiet", now));
        assertTrue(chat(alex, "[item]"));
        assertEquals(0, dispatcher.execute("chatshow hand", alex.source()));
        assertNull(NativeChatCommands.discordSnapshot(platform, alex.source(), "item", moderation));
        assertTrue(platform.captures.isEmpty());
        assertEquals(1, messages.size());
        assertEquals(1, sam.lines.size());
    }

    @Test
    void activeChannelsActionsIgnoresAndVanishNeverPublishPrivatePreviews() throws Exception {
        var channels = new NativeChatChannels(folder);
        assertTrue(channels.setActiveChannel(alex.id, NativeChatChannels.Channel.LOCAL));
        sam.position = new Homes.Position("minecraft:overworld", 3000, 65, 0, 0F, 0F);
        assertEquals(1, dispatcher.execute("chatshow inv", alex.source()));
        assertTrue(sam.lines.isEmpty());
        assertTrue(channels.setActiveChannel(sam.id, NativeChatChannels.Channel.STAFF));
        int beforeStaff = alex.lines.size();
        assertEquals(1, dispatcher.execute("chatshow e", sam.source()));
        assertTrue(chat(sam, "# [hand]"));
        assertEquals(beforeStaff, alex.lines.size());
        assertTrue(new NativeSettings(folder).ignore(sam.id, alex.id, alex.name));
        assertEquals(1, dispatcher.execute("me opens [inv]", alex.source()));
        assertEquals(2, sam.lines.size());
        assertTrue(alex.text().get(beforeStaff).contains("opens [Alex's Inventory]"));
        moderation.setVanished(alex.id, true);
        clearInvocations(discord);
        assertEquals(1, dispatcher.execute("g [item]", alex.source()));
        assertTrue(chat(alex, "> [hand]"));
        assertNull(NativeChatCommands.discordSnapshot(platform, alex.source(), "item", moderation));
        verifyNoInteractions(discord);
        assertTrue(messages.isEmpty());
        assertTrue(previews.isEmpty());
        assertEquals(2, sam.lines.size());
    }

    @Test
    void customRulesReloadAndClockTokensAreSeparate() throws Exception {
        platform.worldTime = 18000;
        assertTrue(chat(alex, "[gametime] [time] [loc]"));
        assertTrue(messages.get(0).matches("global/Alex/\\[00:00\\] \\[\\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2}:\\d{2} .+\\] \\[0, 64, 0\\]"),
                messages::toString);
        config("""
                chat:
                  item:
                    enabled: false
                  inventory:
                    armor-tokens: []
                  tokens:
                    coords:
                      match: ['[position]']
                      text: '&a%player_name% @ %allium_x%'
                      hover: ['World', '%allium_world%']
                """);
        assertFalse(complete("chatshow ", alex).contains("coords"));
        assertTrue(complete("chatshow ", sam).containsAll(List.of("coords", "position")));
        assertEquals(0, dispatcher.execute("chatshow coords", alex.source()));
        assertEquals(1, dispatcher.execute("chatshow position", sam.source()));
        assertEquals("global/Sam/Sam @ 0", messages.get(1));
        assertTrue(alex.lines.stream().flatMap(line -> line.parts().stream())
                .anyMatch(p -> "World\nminecraft:overworld".equals(p.hover)));
        assertTrue(chat(alex, "[hand] [armor] [position]"));
        assertEquals("global/Alex/[hand] [armor] [position]", messages.get(2));
        assertNull(NativeChatCommands.discordSnapshot(platform, alex.source(), "armor", moderation));
        assertTrue(platform.captures.isEmpty());
        config("chat:\n  channels:\n    list:\n      default:\n        exclude-from-discord: true\n");
        assertTrue(chat(alex, "[inv]"));
        assertNull(NativeChatCommands.discordSnapshot(platform, alex.source(), "inv", moderation));
        assertEquals(3, messages.size());
        verifyNoInteractions(discord);
    }

    @Test
    void fullInventoryHasReadablePagesButOnlyOnePublicLabel() throws Exception {
        List<ChatShare.Item> contents = new ArrayList<>();
        for (int i = 0; i <= 40; ++i) contents.add(new ChatShare.Item(i, "minecraft:stone", "", 64, 0, 0, false));
        platform.shareItems.put("inv", contents);
        assertEquals(1, dispatcher.execute("chatshow inv", alex.source()));
        contents.clear();
        assertEquals(41, previews.get(0).items.size());
        assertEquals(List.of("global/Alex/[Alex's Inventory]"), messages);
        var parts = sam.lines.get(0).parts().stream().filter(part -> part.hover != null).toList();
        assertEquals(5, parts.size());
        assertTrue(parts.get(4).hover.contains("Offhand"));
        assertTrue(parts.stream().noneMatch(part -> part.command != null));
    }

    @Test
    void disabledChannelsKeepPlainChatVanillaAndOnlyReplaceRecognizedTokens() throws Exception {
        config("""
                chat:
                  channels:
                    enabled: false
                  tokens:
                    unavailable:
                      text: '%allium_unknown%'
                """);
        assertFalse(chat(sam, "vanilla [unavailable]"));
        assertTrue(alex.lines.isEmpty());
        assertTrue(chat(sam, "[inv]"));
        assertTrue(chat(sam, "# [item]"));
        assertEquals(1, alex.lines.size());
        assertEquals(List.of("global/Sam/vanilla [unavailable]", "global/Sam/[Sam's Inventory]"), messages);
        assertEquals(1, previews.size());
    }

    @Test
    void sharedCooldownSuppressesDirectBroadcastAndEmptyHandsNeverSendACommandArgument() throws Exception {
        config("chat:\n  item:\n    cooldown-seconds: 3\n");
        assertTrue(chat(alex, "[item] [offhand]"));
        assertEquals(List.of("item", "offhand"), previews.stream().map(p -> p.type).toList());
        assertEquals(0, dispatcher.execute("showchat off", alex.source()));
        assertEquals(1, messages.size());
        now += 3000;
        assertEquals(1, dispatcher.execute("showchat off", alex.source()));
        platform.shareItems.clear();
        assertEquals(0, dispatcher.execute("chatshow item", alex.source()));
        assertEquals(2, messages.size());
        assertNull(NativeChatCommands.discordSnapshot(platform, alex.source(), "item", moderation));
        assertNotNull(NativeChatCommands.discordSnapshot(platform, alex.source(), "inv", moderation));
    }
}
