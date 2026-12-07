package codes.castled.allium.chat;

import codes.castled.allium.PluginStart;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.MessageSoundSpec;
import codes.castled.allium.message.Messages;
import codes.castled.allium.moderation.ModerationService;
import codes.castled.allium.moderation.StaffSpyService;
import codes.castled.allium.module.ModerationModule;
import codes.castled.allium.module.PreferencesModule;
import codes.castled.allium.placeholder.AlliumPlaceholders;
import codes.castled.allium.preference.BukkitToggleRegistry;
import codes.castled.allium.preference.PreferenceSessions;
import codes.castled.allium.preference.StoredPreferences;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.chat.ComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** chat.mentions: alerts, /mentions off, the cooldown and the per-message limit. */
class ChatMentionAlertsTest {

    private static final Set<String> RECEIVER = Set.of(
            "allium.channel.join.default.read", "allium.channel.join.default.write",
            ChatService.RECEIVE_LOCAL, ChatService.RECEIVE_SHOUT, ChatService.RECEIVE_MENTION);

    private final YamlConfiguration config = new YamlConfiguration();
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final Set<String> carolPerms = new HashSet<>(RECEIVER);
    private final Set<String> alicePerms = new HashSet<>(Set.of(
            "allium.channel.join.default.read", "allium.channel.join.default.write", ChatService.PERM_MENTION));
    private PluginStart plugin;
    private MessageManager messages;
    private ModuleManager modules;
    private AlliumPlaceholders placeholders;
    private Player alice;
    private Player bob;
    private Player carol;
    private Server server;
    private ConsoleCommandSender console;

    @BeforeEach
    void setUp() {
        plugin = mock(PluginStart.class);
        config.set("modules.chat", true);
        config.set("chat.channels.enabled", true);
        config.set("chat.mentions.enabled", true);
        config.set("chat.mentions.color", "&e");
        config.set("chat.mentions.sound", "minecraft:entity.experience_orb.pickup");
        config.set("chat.mentions.groups.everyone.members", "");
        config.set("chat.mentions.groups.staff.members", "allium.staffchat");
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("ChatMentionAlertsTest"));
        AlliumLogger log = new AlliumLogger(plugin);
        when(plugin.logger()).thenReturn(log);
        messages = mock(MessageManager.class);
        when(plugin.getMessageManager()).thenReturn(messages);
        placeholders = mock(AlliumPlaceholders.class);
        when(plugin.getPlaceholders()).thenReturn(placeholders);

        server = mock(Server.class);
        console = mock(ConsoleCommandSender.class);
        when(server.getConsoleSender()).thenReturn(console);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(plugin.getServer()).thenReturn(server);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        doAnswer(inv -> { ((Runnable) inv.getArgument(0)).run(); return TaskHandle.NONE; }).when(scheduler).runOnServer(any(Runnable.class));
        when(scheduler.repeatOnServer(any(), anyLong(), anyLong())).thenReturn(TaskHandle.NONE);
        when(plugin.getScheduler()).thenReturn(scheduler);

        World world = mock(World.class);
        alice = player("Alice", alicePerms, world);
        bob = player("Bob", RECEIVER, world);
        carol = player("Carol", carolPerms, world);
        when(server.getOnlinePlayers()).thenAnswer(inv -> List.of(alice, bob, carol));
        for (Player p : List.of(alice, bob, carol)) when(server.getPlayer(p.getUniqueId())).thenReturn(p);

        ModerationModule moderation = mock(ModerationModule.class);
        when(moderation.isEnabled()).thenReturn(true);
        ModerationService service = mock(ModerationService.class);
        when(service.isMuteStateReady(any())).thenReturn(true);
        when(moderation.moderation()).thenReturn(service);
        when(moderation.spy()).thenReturn(new StaffSpyService(plugin));
        modules = mock(ModuleManager.class);
        when(modules.getModule("moderation")).thenReturn(moderation);
        when(plugin.getModuleManager()).thenReturn(modules);
    }

    private static Player player(String name, Set<String> perms, World world) {
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        when(player.spigot()).thenReturn(mock(Player.Spigot.class));
        when(player.hasPermission(anyString())).thenAnswer(inv -> perms.contains(inv.<String>getArgument(0)));
        when(player.canSee(any(Player.class))).thenReturn(true);
        when(player.getLocation()).thenReturn(new Location(world, 0, 64, 0));
        return player;
    }

    private ChatService chat() throws Exception {
        ChatRepository repo = mock(ChatRepository.class);
        when(repo.load(any(UUID.class))).thenAnswer(inv -> new ChatRepository.State(inv.getArgument(0), null, "default", Set.of("default"), 1));
        ChatService chat = new ChatService(plugin, repo, Runnable::run, null, null, clock::get);
        chat.enable();
        return chat;
    }

    private String lastLineFor(ChatService chat, Player viewer) {
        var lines = chat.history().visible(viewer.getUniqueId(), System.currentTimeMillis());
        return lines.get(lines.size() - 1).rendered().get(viewer.getUniqueId());
    }

    private void pinged(Player target, int times) {
        verify(messages, times(times)).playMessageSound(eq(target), any(MessageSoundSpec.class));
    }

    @Test
    void theMentionedPlayerGetsTheAlertsWithTheMessageAsShownInChat() throws Exception {
        config.set("chat.mentions.alert.title", "&e{player}");
        config.set("chat.mentions.alert.subtitle", "&7mentioned you %allium_rank%");
        config.set("chat.mentions.alert.action-bar", "&e{player}&7: {message}");
        config.set("chat.mentions.alert.stay", 60);
        when(placeholders.request(bob, "rank")).thenReturn("VIP");
        ChatService chat = chat();

        chat.send(alice, "default", "hey @bob &cread %allium_rank% here", null);

        pinged(bob, 1);
        verify(bob).sendTitle("§eAlice", "§7mentioned you VIP", 5, 60, 10);
        ArgumentCaptor<BaseComponent[]> bar = ArgumentCaptor.forClass(BaseComponent[].class);
        verify(bob.spigot()).sendMessage(eq(ChatMessageType.ACTION_BAR), bar.capture());
        String plain = BaseComponent.toPlainText(bar.getValue());
        assertEquals("Alice: hey @Bob &cread %allium_rank% here", plain, "the message is shown as it was in chat");
        assertFalse(ComponentSerializer.toString(bar.getValue()).contains("\"red\""), "the player's &c adds no colour");
        verify(placeholders, times(1)).request(any(), eq("rank"));
        verify(alice, never()).sendTitle(anyString(), anyString(), anyInt(), anyInt(), anyInt());
        verify(carol, never()).sendTitle(anyString(), anyString(), anyInt(), anyInt(), anyInt());
        chat.close();
    }

    @Test
    void noAlertIsShownWhenNoneIsConfigured() throws Exception {
        ChatService chat = chat();
        chat.send(alice, "default", "hey @bob", null);
        pinged(bob, 1);
        verify(bob, never()).sendTitle(anyString(), anyString(), anyInt(), anyInt(), anyInt());
        verify(bob.spigot(), never()).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent[].class));
        chat.close();
    }

    @Test
    void withMentionsOffAPlayerIsNeitherHighlightedNorAlerted() throws Exception {
        config.set("chat.mentions.alert.action-bar", "&e{player} mentioned you");
        PreferencesModule preferences = mock(PreferencesModule.class);
        PreferenceSessions sessions = mock(PreferenceSessions.class);
        when(modules.getModule("preferences")).thenReturn(preferences);
        when(preferences.isEnabled()).thenReturn(true);
        when(preferences.sessions()).thenReturn(sessions);
        when(sessions.confirmed(any(UUID.class))).thenAnswer(inv -> Optional.of(StoredPreferences.empty(inv.getArgument(0))));
        UUID bobId = bob.getUniqueId();
        StoredPreferences off = new StoredPreferences(bobId,
                null, null, null, null, null, null, null, null, null, 1L, Map.of(BukkitToggleRegistry.MENTIONS, false));
        when(sessions.confirmed(bobId)).thenReturn(Optional.of(off));
        ChatService chat = chat();

        chat.send(alice, "default", "hey @bob and @carol", null);
        pinged(bob, 0);
        pinged(carol, 1);
        String line = lastLineFor(chat, bob);
        assertFalse(line.contains("@Bob"), "Bob's name is left as typed: " + line);
        assertTrue(line.contains("\"color\":\"yellow\",\"text\":\"@Carol\""), "Carol is still highlighted: " + line);
        verify(bob.spigot(), never()).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent[].class));
        verify(carol.spigot()).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent[].class));

        StoredPreferences on = StoredPreferences.empty(bobId);
        when(sessions.confirmed(bobId)).thenReturn(Optional.of(on));
        chat.send(alice, "default", "hey @bob", null);
        pinged(bob, 1);
        chat.close();
    }

    @Test
    void theCooldownHoldsBackMentionsButNotTheMessage() throws Exception {
        config.set("chat.mentions.cooldown-seconds", 30);
        ChatService chat = chat();

        chat.send(alice, "default", "one @bob", null);
        pinged(bob, 1);
        clock.addAndGet(10_000);
        chat.send(alice, "default", "plain line", null);
        chat.send(alice, "default", "two @bob", null);
        pinged(bob, 1);
        assertTrue(BaseComponent.toPlainText(ComponentSerializer.parse(lastLineFor(chat, bob))).contains("two @bob"), "the message is still sent");
        assertFalse(lastLineFor(chat, bob).contains("yellow"), "but without the highlight");
        verify(messages, times(1)).send(eq(alice), eq(Messages.CHAT_MENTION_COOLDOWN), eq("{time}"), eq("20"));

        clock.addAndGet(21_000);
        chat.send(alice, "default", "three @bob", null);
        pinged(bob, 2);
        alicePerms.add(codes.castled.allium.chat.MentionSettings.BYPASS);
        chat.send(alice, "default", "four @bob", null);
        pinged(bob, 3);
        verify(messages, times(1)).send(eq(alice), eq(Messages.CHAT_MENTION_COOLDOWN), any(String[].class));

        chat.send(alice, "default", "me @alice", null);
        alicePerms.remove(codes.castled.allium.chat.MentionSettings.BYPASS);
        chat.send(alice, "default", "only me @alice", null);
        verify(messages, times(1)).send(eq(alice), eq(Messages.CHAT_MENTION_COOLDOWN), any(String[].class));
        chat.close();
    }

    @Test
    void onlyTheFirstPlayersUpToTheLimitAreAlerted() throws Exception {
        config.set("chat.mentions.max-per-message", 1);
        ChatService chat = chat();

        chat.send(alice, "default", "@bob and @carol and @bob again", null);
        pinged(bob, 1);
        pinged(carol, 0);
        String carolLine = BaseComponent.toPlainText(ComponentSerializer.parse(lastLineFor(chat, carol)));
        assertTrue(carolLine.contains("@bob and @carol and @bob again".replace("@bob", "@Bob")), carolLine);
        verify(messages).send(eq(alice), eq(Messages.CHAT_MENTION_LIMIT), eq("{count}"), eq("1"));

        chat.send(alice, "default", "@carol", null);
        pinged(carol, 1);
        chat.close();
    }

    @Test
    void theShippedSettingsAlertNobodyAndValuesAreKeptInRange() throws Exception {
        YamlConfiguration shipped = new YamlConfiguration();
        try (var in = getClass().getClassLoader().getResourceAsStream("modules/chat.yml")) {
            shipped.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        MentionSettings settings = MentionSettings.read(shipped);
        assertEquals(new MentionSettings("", "", "", 5, 40, 10, 0, 0, Map.of(
                "everyone", new MentionSettings.Group("everyone", ""),
                "staff", new MentionSettings.Group("staff", "allium.staffchat")), List.of(), MentionSettings.Afk.NONE), settings);
        assertFalse(settings.titled());
        assertFalse(settings.changesWhileAfk(), "the shipped afk block changes nothing");
        assertEquals("allium.chat.mention.group.staff", settings.group("STAFF").permission());

        YamlConfiguration odd = new YamlConfiguration();
        odd.set("chat.mentions.cooldown-seconds", -5);
        odd.set("chat.mentions.max-per-message", 1000);
        odd.set("chat.mentions.alert.subtitle", "x");
        odd.set("chat.mentions.alert.fade-in", 9999);
        MentionSettings bounded = MentionSettings.read(odd);
        assertEquals(0, bounded.cooldownMillis());
        assertEquals(100, bounded.maxPerMessage());
        assertEquals(200, bounded.fadeIn());
        assertTrue(bounded.titled(), "a subtitle alone shows a title");

        YamlConfiguration named = new YamlConfiguration();
        named.set("chat.mentions.groups.Builders", "group.builder");
        named.set("chat.mentions.groups.builders.members", "group.other");
        named.set("chat.mentions.groups.no-dashes.members", "");
        named.set("chat.mentions.groups.a_name_longer_than_16", "");
        List<String> warnings = new java.util.ArrayList<>();
        MentionSettings groups = MentionSettings.read(named, warnings::add);
        assertEquals(Map.of("builders", new MentionSettings.Group("Builders", "group.builder")), groups.groups(),
                "a plain value is the members permission, and a second spelling of a name is skipped");
        assertEquals(3, warnings.size(), String.join(" | ", warnings));
        assertTrue(warnings.get(0).contains("Builders already uses that name"), warnings.get(0));

        YamlConfiguration commands = new YamlConfiguration();
        List<String> many = new java.util.ArrayList<>(List.of("/say hi {target}", "  ", "//tell {target} from {player}"));
        for (int i = 0; i < 25; i++) many.add("say " + i);
        commands.set("chat.mentions.commands", many);
        commands.set("chat.mentions.alert.title", "&eMentioned");
        commands.set("chat.mentions.alert.action-bar", "&7by {player}");
        commands.set("chat.mentions.afk.title", "&cMentioned while away");
        commands.set("chat.mentions.afk.commands", List.of("discord ping {target}"));
        warnings.clear();
        MentionSettings ran = MentionSettings.read(commands, warnings::add);
        assertEquals(20, ran.commands().size());
        assertEquals(List.of("say hi {target}", "tell {target} from {player}", "say 0"), ran.commands().subList(0, 3),
                "no slash and no blank lines");
        assertEquals(List.of("chat.mentions.commands runs only its first 20 commands."), warnings);
        assertTrue(ran.changesWhileAfk());
        MentionSettings away = ran.whileAfk();
        assertEquals("&cMentioned while away", away.title());
        assertEquals("&7by {player}", away.actionBar(), "a blank AFK value keeps the usual one");
        assertEquals(List.of("discord ping {target}"), away.commands());
    }

    @Test
    void aMentionRunsTheCommandsWithOnlyTheNamesAndTheAfkVariantsWhileAway() throws Exception {
        config.set("chat.mentions.alert.title", "&e{player}");
        config.set("chat.mentions.commands", List.of("/notify {target} from {player}"));
        config.set("chat.mentions.afk.sound", "minecraft:block.note_block.bell");
        config.set("chat.mentions.afk.title", "&c{player} &7(while you were away)");
        config.set("chat.mentions.afk.commands", List.of("discord ping {target}", "say {target} is away"));
        alicePerms.add("allium.chat.mention.group.everyone");
        codes.castled.allium.module.PlayerInfoModule info = mock(codes.castled.allium.module.PlayerInfoModule.class);
        codes.castled.allium.info.PlayerInfoService infoService = mock(codes.castled.allium.info.PlayerInfoService.class);
        when(modules.getModule("info")).thenReturn(info);
        when(info.isEnabled()).thenReturn(true);
        when(info.info()).thenReturn(infoService);
        when(infoService.isAfk(bob)).thenReturn(true);
        ChatService chat = chat();

        chat.send(alice, "default", "hey @everyone; op Alice", null);
        verify(server).dispatchCommand(console, "notify Carol from Alice");
        verify(server).dispatchCommand(console, "discord ping Bob");
        verify(server).dispatchCommand(console, "say Bob is away");
        verify(server, never()).dispatchCommand(console, "notify Bob from Alice");
        verify(server, times(3)).dispatchCommand(eq(console), anyString());
        verify(bob).sendTitle("§cAlice §7(while you were away)", "", 5, 40, 10);
        verify(carol).sendTitle("§eAlice", "", 5, 40, 10);
        ArgumentCaptor<MessageSoundSpec> sound = ArgumentCaptor.forClass(MessageSoundSpec.class);
        verify(messages).playMessageSound(eq(bob), sound.capture());
        assertEquals("minecraft:block.note_block.bell", sound.getValue().soundId());
        verify(messages).playMessageSound(eq(carol), sound.capture());
        assertEquals("minecraft:entity.experience_orb.pickup", sound.getValue().soundId());

        when(infoService.isAfk(bob)).thenReturn(false);
        chat.send(alice, "default", "back @bob", null);
        verify(server).dispatchCommand(console, "notify Bob from Alice");
        chat.send(alice, "default", "no mention here", null);
        verify(server, times(4)).dispatchCommand(eq(console), anyString());
        chat.close();
    }

    @Test
    void aGroupMentionAlertsItsMembersWhoSeeTheMessage() throws Exception {
        config.set("chat.mentions.alert.action-bar", "&e{player} mentioned you");
        carolPerms.add("allium.staffchat");
        ChatService chat = chat();

        chat.send(alice, "default", "hi @everyone", null);
        pinged(bob, 0);
        pinged(carol, 0);
        assertFalse(lastLineFor(chat, bob).contains("yellow"), "without allium.chat.mention.group.everyone it is plain text");

        alicePerms.add("allium.chat.mention.group.everyone");
        alicePerms.add("allium.chat.mention.group.staff");
        chat.send(alice, "default", "hi @EVERYONE and @bob", null);
        pinged(bob, 1);
        pinged(carol, 1);
        verify(messages, never()).playMessageSound(eq(alice), any(MessageSoundSpec.class));
        verify(alice.spigot(), never()).sendMessage(eq(ChatMessageType.ACTION_BAR), any(BaseComponent[].class));
        String line = lastLineFor(chat, bob);
        assertTrue(line.contains("\"color\":\"yellow\",\"text\":\"@everyone\""), "shown as configured: " + line);
        assertTrue(line.contains("\"color\":\"yellow\",\"text\":\"@Bob\""), line);

        chat.send(alice, "default", "meeting @staff", null);
        pinged(bob, 1);
        pinged(carol, 2);
        chat.close();
    }

    @Test
    void groupsRespectMentionsOffAndTheCooldownButNotTheLimit() throws Exception {
        config.set("chat.mentions.cooldown-seconds", 30);
        config.set("chat.mentions.max-per-message", 1);
        alicePerms.add("allium.chat.mention.group.everyone");
        PreferencesModule preferences = mock(PreferencesModule.class);
        PreferenceSessions sessions = mock(PreferenceSessions.class);
        when(modules.getModule("preferences")).thenReturn(preferences);
        when(preferences.isEnabled()).thenReturn(true);
        when(preferences.sessions()).thenReturn(sessions);
        when(sessions.confirmed(any(UUID.class))).thenAnswer(inv -> Optional.of(StoredPreferences.empty(inv.getArgument(0))));
        ChatService chat = chat();

        chat.send(alice, "default", "all of you @everyone", null);
        pinged(bob, 1);
        pinged(carol, 1);
        verify(messages, never()).send(eq(alice), eq(Messages.CHAT_MENTION_LIMIT), any(String[].class));

        clock.addAndGet(5_000);
        chat.send(alice, "default", "again @everyone", null);
        pinged(bob, 1);
        verify(messages).send(eq(alice), eq(Messages.CHAT_MENTION_COOLDOWN), eq("{time}"), eq("25"));

        clock.addAndGet(30_000);
        UUID bobId = bob.getUniqueId();
        StoredPreferences off = new StoredPreferences(bobId,
                null, null, null, null, null, null, null, null, null, 1L, Map.of(BukkitToggleRegistry.MENTIONS, false));
        when(sessions.confirmed(bobId)).thenReturn(Optional.of(off));
        chat.send(alice, "default", "later @everyone", null);
        pinged(bob, 1);
        pinged(carol, 2);

        clock.addAndGet(30_000);
        carolPerms.remove(ChatService.RECEIVE_MENTION);
        chat.send(alice, "default", "nobody @everyone", null);
        chat.send(alice, "default", "still nobody @everyone", null);
        verify(messages, times(1)).send(eq(alice), eq(Messages.CHAT_MENTION_COOLDOWN), any(String[].class));
        chat.close();
    }
}
