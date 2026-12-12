package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Native /autorestart and /voterestart, driven by a fake clock. */
class NativeAutoRestartTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    NativeAutoRestart restart;
    final long[] now = {Instant.parse("2026-11-30T03:59:00Z").toEpochMilli()};
    TestPlatform.Player admin;
    TestPlatform.Player alex;

    @BeforeEach
    void register() throws Exception {
        platform = new TestPlatform(folder);
        platform.spawn = new Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0F, 0F);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        restart = new NativeAutoRestart(() -> now[0]);
        NativeAutoRestart.register(dispatcher, platform, restart);
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private void advance(long seconds) {
        for (long i = 0; i < seconds * 20; i++) {
            now[0] += 50;
            restart.tick(platform, platform.consoleSource());
        }
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void restartsAtTheConfiguredTimeAfterTheCountdownAndPreCommands() throws Exception {
        Files.writeString(folder.resolve("modules/autorestart.yml"), "enabled: true\ntimezone: UTC\ntimes: ['04:00', '12:00']\n"
                + "pre-commands: ['say bye']\ncommand-delay: 30\ncountdown-times: [60, 30, 10, 1]\n"
                + "save-before-restart: true\nsend-final-server-stopped-message: true\n");
        restart.tick(platform, platform.consoleSource());
        assertEquals(1, run(admin, "ar time"));
        assertTrue(last(admin).contains("Next restart in 1m 0s"), admin.text().toString());

        advance(29);
        assertFalse(platform.ran.stream().anyMatch(c -> c.endsWith(": say bye")), "pre-commands wait for command-delay");
        advance(2);
        assertTrue(platform.ran.stream().anyMatch(c -> c.endsWith(": say bye")), platform.ran.toString());
        assertTrue(platform.broadcasts.contains("[Allium] Server restarting in 30 seconds."), platform.broadcasts.toString());
        advance(30);
        assertTrue(platform.broadcasts.contains("[Allium] Server restarting in 1 second."), platform.broadcasts.toString());
        assertTrue(restart.stopping());
        assertTrue(platform.ran.get(platform.ran.size() - 2).endsWith(": save-all flush"), platform.ran.toString());
        assertTrue(platform.ran.get(platform.ran.size() - 1).endsWith(": stop"), platform.ran.toString());
        assertTrue(alex.kickedFor.contains("The server is restarting"), String.valueOf(alex.kickedFor));
    }

    @Test
    void offByDefaultAndManualRestartsCanBeCancelled() throws Exception {
        Files.writeString(folder.resolve("modules/autorestart.yml"), "enabled: false\ntimes: ['04:00']\ncountdown-times: [5]\n");
        assertEquals(0, run(admin, "ar time"));
        assertTrue(last(admin).contains("No restart is scheduled"), admin.text().toString());
        assertEquals(0, run(admin, "ar now soon"));
        assertTrue(last(admin).contains("Enter a delay such as 30s"), admin.text().toString());
        assertEquals(1, run(admin, "ar now 5m"));
        assertTrue(platform.broadcasts.contains("[Allium] Server restart scheduled in 5m 0s."), platform.broadcasts.toString());
        assertEquals(300, restart.secondsLeft());
        assertEquals(1, run(admin, "autorestart stop"));
        assertEquals(-1, restart.secondsLeft());
        assertTrue(platform.broadcasts.contains("[Allium] The scheduled restart was cancelled."), platform.broadcasts.toString());

        assertEquals(1, run(admin, "ar now 3s --dry-run"));
        advance(4);
        assertTrue(platform.broadcasts.contains("[Allium] Restart dry run complete."), platform.broadcasts.toString());
        assertFalse(restart.stopping());
        assertFalse(dispatcher.getRoot().getChild("ar").canUse(alex.source()), "/ar is for operators");
    }

    @Test
    void aPassedVoteRestartsWithinTwoMinutes() throws Exception {
        Files.writeString(folder.resolve("modules/autorestart.yml"), "enabled: false\n");
        assertEquals(0, run(alex, "voterestart yes"));
        assertTrue(last(alex).contains("No restart vote is active"), alex.text().toString());
        assertEquals(0, run(alex, "voterestart start"));
        assertEquals(1, run(admin, "voterestart"));
        assertEquals(1, run(alex, "voterestart yes"));
        assertTrue(last(alex).contains("Your vote was counted: yes"), alex.text().toString());
        assertEquals(0, run(alex, "voterestart no"));
        assertTrue(last(alex).contains("You already voted"), alex.text().toString());
        advance(61);
        assertTrue(platform.broadcasts.stream().anyMatch(b -> b.contains("Restart vote passed (1 yes, 0 no)")), platform.broadcasts.toString());
        assertEquals(119, restart.secondsLeft(), "two minutes from when the vote closed");
    }
}
