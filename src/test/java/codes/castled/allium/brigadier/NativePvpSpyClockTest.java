package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.TeleportRequests;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /pvp, /commandspy, /ptime and /pweather on the shared Fabric/NeoForge command layer. */
class NativePvpSpyClockTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin;
    TestPlatform.Player alex;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("say") // vanilla's
                .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<TestPlatform.Source, String>argument("message",
                        com.mojang.brigadier.arguments.StringArgumentType.greedyString()).executes(ctx -> 3)));
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
    }

    @AfterEach
    void forget() {
        NativePreferenceCommands.forget(admin.id);
        NativePreferenceCommands.forget(alex.id);
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void pvpOffRefusesHitsEitherWayAndWarnsOncePerSecond() throws Exception {
        assertFalse(NativePreferenceCommands.refusesPvp(platform, alex.source(), alex, admin), "PvP is on by default");
        assertEquals(1, run(alex, "pvp off"));
        assertTrue(last(alex).contains("PvP is now disabled for you"), alex.text().toString());
        assertTrue(NativePreferenceCommands.refusesPvp(platform, alex.source(), alex, admin));
        assertTrue(last(alex).contains("You have PvP disabled"), alex.text().toString());
        int lines = alex.text().size();
        assertTrue(NativePreferenceCommands.refusesPvp(platform, alex.source(), alex, admin));
        assertEquals(lines, alex.text().size(), "a flurry of blows sends one line");
        assertTrue(NativePreferenceCommands.refusesPvp(platform, admin.source(), admin, alex));
        assertTrue(last(admin).contains("Alex has PvP disabled"), admin.text().toString());
        assertFalse(NativePreferenceCommands.refusesPvp(platform, alex.source(), alex, alex), "hurting yourself is not PvP");

        assertEquals(1, run(alex, "pvp on"));
        assertFalse(NativePreferenceCommands.refusesPvp(platform, alex.source(), alex, admin));
        assertEquals(1, run(admin, "pvp off Alex"));
        assertTrue(last(admin).contains("PvP is now disabled for Alex"), admin.text().toString());
        assertTrue(last(alex).contains("PvP is now disabled for you"), alex.text().toString());
        assertFalse(dispatcher.getRoot().getChild("pvp").getChild("state").getChild("player").canUse(alex.source()),
                "only operators change others' PvP");
        assertEquals(1, run(alex, "toggle pvp on"));
        assertFalse(NativePreferenceCommands.refusesPvp(platform, alex.source(), alex, admin));
    }

    @Test
    void commandSpyShowsOtherPlayersCommandsButNotLogins() throws Exception {
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("login")
                .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<TestPlatform.Source, String>argument("password",
                        com.mojang.brigadier.arguments.StringArgumentType.word()).executes(ctx -> 1)));
        NativeCommandSpy spy = new NativeCommandSpy();
        spy.tick(platform, platform.consoleSource());
        assertFalse(dispatcher.getRoot().getChild("commandspy").canUse(alex.source()), "/commandspy is for operators");
        assertEquals(1, run(admin, "commandspy"));
        assertTrue(last(admin).contains("Command spy enabled"), admin.text().toString());

        run(alex, "say hello there");
        assertTrue(last(admin).contains("[CmdSpy] Alex: /say hello there"), admin.text().toString());
        int lines = admin.text().size();
        run(alex, "login secret");
        assertEquals(lines, admin.text().size(), "login commands are never shown");
        run(admin, "say mine");
        assertEquals(lines, admin.text().size(), "a spy's own commands are not echoed back");
        spy.tick(platform, platform.consoleSource());
        run(alex, "say hello there");
        assertEquals(lines + 1, admin.text().size(), "the same line again in a later tick shows again");

        boolean cardsKept = false;
        for (com.mojang.brigadier.tree.CommandNode<TestPlatform.Source> root : dispatcher.getRoot().getChildren()) {
            if (NativeCommandTree.isCard(root)) cardsKept = true;
        }
        assertTrue(cardsKept, "usage cards stay usage cards after the spy wraps the tree, so /help can tell them apart");
        assertEquals(1, run(admin, "cspy off"));
        run(alex, "say quiet");
        assertFalse(last(admin).contains("quiet"), admin.text().toString());
    }

    @Test
    void ptimeFreezesOrOffsetsAPlayersClock() throws Exception {
        assertEquals(1, run(admin, "ptime @noon"));
        assertArrayEquals(new long[]{6000L, 0L}, platform.ownTime.get(admin));
        assertTrue(last(admin).contains("Your time has been fixed at 6000 ticks (12:00)"), admin.text().toString());
        assertEquals(1, run(admin, "ptime"));
        assertTrue(last(admin).contains("Admin's time is fixed at 6000 ticks (12:00)"), admin.text().toString());

        platform.worldTime = 25000L; // day two, 1000 ticks in
        assertEquals(1, run(admin, "ptime night Alex"));
        assertArrayEquals(new long[]{12000L, 1L}, platform.ownTime.get(alex), "an offset from the world's time");
        assertTrue(last(admin).contains("Set Alex's time to 13000 ticks (19:00)"), admin.text().toString());
        assertTrue(last(alex).contains("Your time has been set to 13000 ticks (19:00)"), alex.text().toString());
        assertEquals(1, run(admin, "ptime list Alex"));
        assertTrue(last(admin).contains("Alex's time is set to 13000 ticks (19:00) (moving)"), admin.text().toString());

        assertEquals(2, run(admin, "ptime reset *"));
        assertTrue(platform.ownTime.isEmpty());
        assertTrue(last(admin).contains("for 2 player(s)"), admin.text().toString());
        assertEquals(0, run(admin, "ptime teatime"));
        assertTrue(last(admin).contains("Usage"), admin.text().toString());
        assertFalse(dispatcher.getRoot().getChild("ptime").canUse(alex.source()), "/ptime is for operators");
    }

    @Test
    void pweatherSetsAndResetsAPlayersWeather() throws Exception {
        assertEquals(1, run(admin, "pweather storm"));
        assertEquals(Boolean.TRUE, platform.ownWeather.get(admin));
        assertTrue(last(admin).contains("Your weather has been set to storm"), admin.text().toString());
        assertEquals(1, run(admin, "playerweather sun Alex"));
        assertEquals(Boolean.FALSE, platform.ownWeather.get(alex));
        assertTrue(last(alex).contains("Your weather has been set to clear"), alex.text().toString());
        assertEquals(2, run(admin, "pweather list"));
        assertEquals(1, run(admin, "pweather reset"));
        assertNull(platform.ownWeather.get(admin));
        assertEquals(1, run(admin, "pweather"));
        assertTrue(last(admin).contains("Admin's weather is synced with the world"), admin.text().toString());
        platform.fun = false;
        assertEquals(0, run(admin, "pweather storm"));
        assertTrue(last(admin).contains("not available on this server's Minecraft version"), admin.text().toString());
    }
}
