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
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /firework. */
class NativeFireworksTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin, alex;

    @BeforeEach
    void start() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
        admin.rocket = new ArrayList<>();
    }

    private int run(TestPlatform.Source source, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, source);
    }

    private static String last(TestPlatform.Player player) {
        return player.text().get(player.text().size() - 1);
    }

    @Test
    void metaAddsExplosionsAndEachColourStartsAnother() throws Exception {
        assertEquals(1, run(admin.source(), "allium:firework color:red,#00ff00 fade:blue shape:star effect:trail,twinkle"));
        assertEquals(1, admin.rocket.size());
        NativeFireworks.Explosion first = admin.rocket.get(0);
        assertArrayEquals(new int[]{0xB3312C, 0x00FF00}, first.colors);
        assertArrayEquals(new int[]{0x253192}, first.fades);
        assertEquals("star", first.shape);
        assertTrue(first.trail && first.twinkle);
        assertTrue(last(admin).contains("Added 1 effect(s) to the held firework (1 total)"), last(admin));
        assertEquals(1, run(admin.source(), "firework c:silver s:large c:grey"));
        assertEquals(3, admin.rocket.size());
        assertEquals("large_ball", admin.rocket.get(1).shape);
        assertEquals("small_ball", admin.rocket.get(2).shape);
        assertArrayEquals(new int[]{0x434343}, admin.rocket.get(2).colors);
        assertTrue(last(admin).contains("Added 2 effect(s)") && last(admin).contains("3 total"), last(admin));
    }

    @Test
    void badMetaIsRefusedBeforeAnythingChanges() throws Exception {
        assertEquals(0, run(admin.source(), "firework shape:star"));
        assertTrue(String.join("\n", admin.text()).contains("needs at least one colour"), admin.text().toString());
        assertEquals(0, run(admin.source(), "firework color:red shape:hexagon"));
        assertTrue(last(admin).contains("Invalid firework value hexagon for shape"), last(admin));
        assertEquals(0, run(admin.source(), "firework color:notacolour"));
        assertEquals(0, run(admin.source(), "firework color:red effect:sparkle"));
        assertEquals(0, run(admin.source(), "firework size:big"));
        assertEquals(0, admin.rocket.size(), "nothing added");
        for (int i = 0; i < 16; i++) admin.rocket.add(admin.rocket.isEmpty() ? null : admin.rocket.get(0));
        assertEquals(0, run(admin.source(), "firework color:red"));
        assertTrue(last(admin).contains("at most 16 effects"), last(admin));
    }

    @Test
    void powerClearAndHolding() throws Exception {
        assertEquals(1, run(admin.source(), "firework power 3"));
        assertEquals(3, admin.rocketPower);
        assertTrue(last(admin).contains("Set held firework power to 3"), last(admin));
        assertEquals(0, run(admin.source(), "firework p 5"));
        assertTrue(last(admin).contains("from 0 to 4"), last(admin));
        run(admin.source(), "firework color:red");
        assertEquals(1, run(admin.source(), "firework clear"));
        assertEquals(0, admin.rocket.size());
        assertTrue(last(admin).contains("Cleared all effects"), last(admin));
        admin.rocket = null;
        assertEquals(0, run(admin.source(), "firework power 1"));
        assertTrue(last(admin).contains("Hold a firework rocket"), last(admin));
        assertEquals(0, run(platform.consoleSource(), "firework clear"));
        assertThrows(CommandSyntaxException.class, () -> run(alex.source(), "firework clear"), "members lack it");
    }

    @Test
    void fireLaunchesCopiesUpToTheLimitOrOneAimed() throws Exception {
        assertEquals(1, run(admin.source(), "firework fire"));
        assertEquals(1, run(admin.source(), "firework f 20"));
        assertTrue(String.join("\n", admin.text()).contains("Clamped firework launch count to the limit of 10"), admin.text().toString());
        assertTrue(last(admin).contains("Launched 10 firework(s)"), last(admin));
        assertEquals(1, run(admin.source(), "firework fire aim"));
        assertEquals(Arrays.asList("1", "10", "1 aimed"), admin.launches);
        assertEquals(0, run(admin.source(), "firework fire 0"));
        assertEquals(0, run(admin.source(), "firework fire 1 2"));
        platform.fireworks = false;
        assertEquals(0, run(admin.source(), "firework fire"));
        assertTrue(last(admin).contains("not supported"), last(admin));
    }

    @Test
    void parsingAndSuggestions() {
        assertEquals(Integer.valueOf(0xABABAB), NativeFireworks.colour("light-grey"));
        assertEquals(Integer.valueOf(0x123456), NativeFireworks.colour("#123456"));
        assertNull(NativeFireworks.colour("#12345"));
        assertNull(NativeFireworks.colors("red,,blue"));
        assertEquals("burst", NativeFireworks.shape("BURST"));
        assertNull(NativeFireworks.shape("ring"));
        assertTrue(NativeFireworks.suggestions("", true, true).contains("fire"));
        assertFalse(NativeFireworks.suggestions("", true, false).contains("fire"));
        assertTrue(NativeFireworks.suggestions("color:red,bl", true, true).contains("color:red,blue"));
        assertTrue(NativeFireworks.suggestions("color:red s:", false, true).contains("s:creeper"));
        assertEquals(Arrays.asList("0", "1", "2", "3", "4"), NativeFireworks.suggestions("power ", false, true));
    }
}
