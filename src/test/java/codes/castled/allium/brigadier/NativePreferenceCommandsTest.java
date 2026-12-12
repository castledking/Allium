package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeMessageSounds;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.TeleportRequests;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** /toggles, /toggle, /messagesounds and /socialspy on the shared Fabric/NeoForge command layer. */
class NativePreferenceCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    NativePlayerInfo.SessionState players;
    NativeTextPages.BroadcastState broadcasts;
    NativeModeration.SessionState moderation;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        players = new NativePlayerInfo.SessionState();
        broadcasts = new NativeTextPages.BroadcastState();
        moderation = new NativeModeration.SessionState();
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), players, broadcasts, moderation, new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void staffNicknameFuzzyMatchesOnlyTheFirstArgument() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player target = platform.join("ze_flash", false);
        NativePlayerInfo info = new NativePlayerInfo(folder);
        assertEquals(1, run(admin, "nick ze_flash ze"));
        assertEquals("ze", info.nicknameOf(target.id));
        assertEquals(1, run(admin, "nickname ze NewNickname"));
        assertEquals("NewNickname", info.nicknameOf(target.id));
        assertThrows(CommandSyntaxException.class, () -> run(target, "nick Admin Wrong"));
        assertEquals(1, run(target, "nick Self"));
        assertEquals("Self", info.nicknameOf(target.id));
        assertEquals(1, run(admin, "nick ze off"));
        assertNull(info.nicknameOf(target.id));
    }

    @Test
    void moneyUsesEcoPermissionsAndLoginKeepsAnExistingZeroBalance() throws Exception {
        Files.writeString(folder.resolve("config.yml"), "economy:\n  starting-balance: '123.45'\n");
        platform.config.reload();
        TestPlatform.Player alex = platform.join("Alex", false);
        TestPlatform.Player admin = platform.join("Admin", true);
        NativePlayerInfo info = new NativePlayerInfo(folder);
        info.recordPresence(alex.id, alex.name, alex.position, 1L);

        NativeChatCommands.handleJoin(platform, alex.source(), alex, players, moderation, null);
        assertEquals(1, run(alex, "bal"));
        assertTrue(last(alex).contains("$123.45"));
        assertThrows(CommandSyntaxException.class, () -> run(alex, "money set Alex 0"));
        assertEquals(1, run(admin, "money set Alex 0"));

        NativeChatCommands.handleJoin(platform, alex.source(), alex, players, moderation, null);
        assertEquals(1, run(alex, "balance"));
        assertTrue(last(alex).contains("$0.00"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void walkingClearsManualAfkWithOrWithoutAutomaticTimers(boolean infoEnabled) throws Exception {
        Files.writeString(folder.resolve("config.yml"), "modules:\n  info: " + infoEnabled + "\n");
        platform.config.reload();
        TestPlatform.Player member = platform.join("Member", false);
        AtomicLong now = new AtomicLong(1000L);
        NativePlayerInfo.SessionState sessions = new NativePlayerInfo.SessionState(now::get);
        sessions.touchSession(member.id);
        assertTrue(sessions.toggleAfk(member.id, ""));
        sessions.seedAfkPosition(member.id, member.position);
        NativeAfk.tick(platform, platform.consoleSource(), sessions, moderation);
        assertTrue(sessions.isAfk(member.id));

        member.position = new Homes.Position(member.position.world, 0.85, 64, 0.5, 0F, 0F);
        now.addAndGet(1000L);
        NativeAfk.tick(platform, platform.consoleSource(), sessions, moderation);
        assertFalse(sessions.isAfk(member.id));
        assertTrue(last(member).contains("You are no longer AFK."));
    }

    // -- /toggles, /toggle --

    @Test
    void togglesListsEachSettingWithASwitchThatFlipsIt() throws Exception {
        TestPlatform.Player alex = platform.join("Alex", false);
        new NativeSettings(folder).set(alex.id, NativeSettings.Toggle.MSG, false);

        assertEquals(1, run(alex, "settings"));
        List<String> rows = alex.text();
        assertEquals(List.of("Player settings", "Teleport requests [On]", "Private messages [Off]", "Incoming payments [On]", "PvP [On]",
                "Timed broadcasts [On]"), rows);
        NativeText msgRow = alex.lines.get(2);
        NativeText.Part button = msgRow.parts().get(1);
        assertEquals("/allium:toggle msg on", button.command);
        assertTrue(button.run, "clicking runs the switch");

        assertEquals(1, dispatcher.execute(button.command.substring(1), alex.source()));
        assertTrue(new NativeSettings(folder).get(alex.id, NativeSettings.Toggle.MSG));
    }

    @Test
    void toggleRunsTheSettingsOwnCommand() throws Exception {
        TestPlatform.Player alex = platform.join("Alex", false);

        assertEquals(1, run(alex, "toggle tpa off"));
        assertFalse(new NativeSettings(folder).get(alex.id, NativeSettings.Toggle.TPA));
        assertTrue(last(alex).contains("no longer accepts teleport requests"), alex.text().toString());

        assertEquals(1, run(alex, "toggle pay"));
        assertFalse(new NativeEconomy(folder).acceptsPayments(alex.id));

        assertEquals(0, run(alex, "toggle fly on"));
        assertTrue(last(alex).contains("/toggle <setting> [on|off]"), alex.text().toString());
    }

    @Test
    void timedBroadcastsSkipPlayersWhoTurnedThemOffUntilTheyTurnThemBackOn() throws Exception {
        Files.writeString(folder.resolve("config.yml"),
                "broadcasts:\n  enabled: true\n  interval-seconds: 10\n  minimum-players: 1\n", StandardCharsets.UTF_8);
        platform.config.reload();
        Files.createDirectories(folder.resolve("customtext"));
        Files.writeString(folder.resolve("customtext").resolve("broadcasts.txt"),
                "#tip\nTip for {player}\n", StandardCharsets.UTF_8);
        TestPlatform.Player alex = platform.join("Alex", false);
        TestPlatform.Player steve = platform.join("Steve", false);
        long second = 1_000_000_000L;

        assertEquals(1, run(alex, "toggle broadcast off"));
        assertTrue(last(alex).contains("Timed broadcasts disabled"), alex.text().toString());
        assertEquals(java.util.Optional.of(false),
                new NativeSettings(folder).broadcasts(true).orElseThrow().enabled(alex.id));
        assertEquals(1, run(alex, "toggles"));
        assertTrue(alex.text().contains("Timed broadcasts [Off]"), alex.text().toString());

        alex.lines.clear();
        steve.lines.clear();
        NativeTextCommands.tick(platform, platform.consoleSource(), broadcasts, players, moderation, 0L);
        NativeTextCommands.tick(platform, platform.consoleSource(), broadcasts, players, moderation, 10 * second);
        assertEquals(List.of("Tip for Steve"), steve.text());
        assertTrue(alex.text().isEmpty(), "Alex turned timed broadcasts off: " + alex.text());

        assertEquals(1, run(alex, "toggle broadcast"));
        assertTrue(last(alex).contains("Timed broadcasts enabled"), alex.text().toString());
        alex.lines.clear();
        NativeTextCommands.tick(platform, platform.consoleSource(), broadcasts, players, moderation, 20 * second);
        assertEquals(List.of("Tip for Alex"), alex.text());
    }

    @Test
    void namedAndNextBroadcastsMatchThePrimarySectionConditionAndReloadIt() throws Exception {
        Path config = folder.resolve("config.yml");
        Files.writeString(config, """
                broadcasts:
                  conditions:
                    TIP: 'world:minecraft:overworld && gamemode:creative && %player_name% =~ "^Alex$"'
                    broken: 'gamemode:hardcore'
                """);
        platform.config.reload();
        Files.createDirectories(folder.resolve("customtext"));
        Files.writeString(folder.resolve("customtext/broadcasts.txt"), "#tip,hint\nTip for {player}\n#broken\nHidden\n");
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        TestPlatform.Player steve = platform.join("Steve", false);
        alex.gameMode = "creative";
        steve.gameMode = "creative";
        assertEquals(1, run(alex, "toggle broadcast off"));
        alex.lines.clear();

        assertEquals(1, run(admin, "broadcasts send hint"));
        assertEquals(1, dispatcher.execute("broadcasts next", platform.consoleSource()));
        assertEquals(List.of("Tip for Alex", "Tip for Alex"), alex.text());
        assertFalse(admin.text().stream().anyMatch(line -> line.startsWith("Tip for")));
        assertTrue(steve.text().isEmpty());
        assertTrue(platform.console.contains("Tip for Console"));

        assertEquals(1, dispatcher.execute("broadcasts next", platform.consoleSource()));
        assertEquals(List.of("Tip for Alex", "Tip for Alex"), alex.text());
        assertFalse(admin.text().contains("Hidden"));
        assertTrue(steve.text().isEmpty());

        Files.writeString(config, Files.readString(config).replace("^Alex$", "^Steve$"));
        platform.config.reload();
        assertEquals(1, run(admin, "broadcasts send tip"));
        assertEquals(List.of("Tip for Steve"), steve.text());
        assertEquals(List.of("Tip for Alex", "Tip for Alex"), alex.text());
    }

    @Test
    void scheduledBroadcastsUseTheViewersLiveAfkVanishAndPermissionFacts() throws Exception {
        Files.writeString(folder.resolve("config.yml"), """
                broadcasts:
                  enabled: true
                  interval-seconds: 10
                  conditions:
                    staff: 'viewer:permission:allium.staff && %allium_afk% == yes && !vanished && %allium_ping% >= 0'
                """);
        platform.config.reload();
        Files.createDirectories(folder.resolve("customtext"));
        Files.writeString(folder.resolve("customtext/broadcasts.txt"), "#staff\nStaff message for {player}\n");
        TestPlatform.Player alex = platform.join("Alex", true);
        TestPlatform.Player steve = platform.join("Steve", false);
        players.toggleAfk(alex.id, "Away");
        players.toggleAfk(steve.id, "Away");
        moderation.setVanished(alex.id, true);

        NativeTextCommands.tick(platform, platform.consoleSource(), broadcasts, players, moderation, 0L);
        NativeTextCommands.tick(platform, platform.consoleSource(), broadcasts, players, moderation, 10_000_000_000L);
        assertTrue(alex.text().isEmpty());
        assertTrue(steve.text().isEmpty());

        moderation.setVanished(alex.id, false);
        NativeTextCommands.tick(platform, platform.consoleSource(), broadcasts, players, moderation, 20_000_000_000L);
        assertEquals(List.of("Staff message for Alex"), alex.text());
        assertTrue(steve.text().isEmpty());
    }

    // -- /messagesounds --

    @Test
    void mfxSetsMutesRestoresAndResetsTheVolume() throws Exception {
        TestPlatform.Player alex = platform.join("Alex", false);
        NativeMessageSounds sounds = new NativeMessageSounds(folder);

        assertEquals(1, run(alex, "mfx"));
        assertTrue(alex.text().get(0).contains("Message sound volume: 1 (the server default)"), alex.text().toString());

        assertEquals(1, run(alex, "mfx volume .35"));
        assertEquals(0.35, sounds.override(alex.id));
        assertTrue(last(alex).contains("set to 0.35"), alex.text().toString());

        assertEquals(1, run(alex, "msounds toggle"));
        assertEquals(0.0, sounds.override(alex.id));
        assertTrue(last(alex).contains("muted"), alex.text().toString());

        assertEquals(1, run(alex, "messagesounds"));
        assertTrue(alex.text().get(alex.text().size() - 2).contains("turns them back on at 0.35"), alex.text().toString());

        assertEquals(1, run(alex, "mfx toggle"));
        assertEquals(0.35, sounds.override(alex.id));
        assertTrue(last(alex).contains("back on at 0.35"), alex.text().toString());

        assertEquals(1, run(alex, "mfx reset"));
        assertNull(sounds.override(alex.id));
        assertNull(sounds.restore(alex.id));
        assertTrue(last(alex).contains("server's message sound volume, 1"), alex.text().toString());
    }

    @Test
    void mfxRefusesAnythingButAPlainVolume() throws Exception {
        TestPlatform.Player alex = platform.join("Alex", false);
        for (String bad : List.of("1.5", "-0.2", "NaN", "1e-1", "0x1", "loud")) {
            assertEquals(0, run(alex, "mfx volume " + bad), bad);
            assertTrue(last(alex).contains("is not a volume from 0 to 1"), bad + ": " + alex.text());
        }
        assertNull(new NativeMessageSounds(folder).override(alex.id));
    }

    @Test
    void togglingFromZeroWithNothingRememberedFollowsTheFallback() throws Exception {
        TestPlatform.Player alex = platform.join("Alex", false);
        assertEquals(1, run(alex, "mfx volume 0"));
        assertEquals(1, run(alex, "mfx toggle"));
        assertNull(new NativeMessageSounds(folder).override(alex.id), "back to the server default");
        assertTrue(last(alex).contains("back on at the server default, 1"), alex.text().toString());
    }

    @Test
    void aPlayersVolumeScalesTheSoundsTheyHearInsteadOfTheFallback() throws Exception {
        Files.writeString(folder.resolve("config.yml"), "sounds:\n  messages:\n    fallback-volume: 0\n", StandardCharsets.UTF_8);
        NativeConfig config = new NativeConfig(folder);
        Files.createDirectories(folder.resolve("lang"));
        Files.writeString(folder.resolve("lang/en_US.yml"),
                "ding:\n  - \"Ding\"\n  - \"[sound] block.note_block.bell 1.0 0.8\"\n", StandardCharsets.UTF_8);
        config.reload();
        NativeConfig.Message message = config.message("ding", "Ding");
        assertEquals("minecraft:block.note_block.bell", message.sound, "kept for players with their own volume");
        assertEquals(0F, message.volume, "silent at the fallback");
        assertEquals(0.8F, message.authoredVolume, 1e-6);

        NativeMessageSounds sounds = new NativeMessageSounds(folder);
        java.util.UUID alex = java.util.UUID.randomUUID();
        assertEquals(0F, sounds.played(alex, message, config.messageSoundFallback()));
        sounds.setVolume(alex, 0.5);
        assertEquals(0.4F, sounds.played(alex, message, config.messageSoundFallback()), 1e-6);
    }

    // -- /socialspy --

    @Test
    void socialSpyShowsOperatorsMessagesBetweenOtherPlayers() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player quiet = platform.join("Quiet", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        TestPlatform.Player sam = platform.join("Sam", false);

        assertFalse(dispatcher.getRoot().getChild("socialspy").canUse(alex.source()), "operators only");
        assertEquals(1, run(admin, "socialspy"));
        assertTrue(last(admin).contains("Social spy enabled"), admin.text().toString());

        assertEquals(1, run(alex, "msg Sam hello there"));
        assertTrue(last(admin).contains("[Spy] [Alex → Sam] hello there"), admin.text().toString());
        assertTrue(quiet.text().isEmpty(), "spy is opt-in");

        int before = admin.text().size();
        assertEquals(1, run(admin, "msg Alex hi"));
        assertTrue(admin.text().subList(before, admin.text().size()).stream().noneMatch(l -> l.contains("[Spy]")),
                "no copy of your own messages");

        assertEquals(1, run(admin, "socialspy off"));
        int after = admin.text().size();
        assertEquals(1, run(sam, "msg Alex later"));
        assertEquals(after, admin.text().size());
    }
}
