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

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /ice, /rest and /scale. */
class NativeStatusCommandsTest {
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
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
    }

    private int run(TestPlatform.Source source, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, source);
    }

    @Test
    void iceAndRestWorkOnYourselfAndOthers() throws Exception {
        assertEquals(1, run(admin.source(), "ice"));
        assertTrue(admin.frozen);
        assertTrue(admin.text().get(0).contains("You feel a sudden chill."), admin.text().toString());

        assertEquals(1, run(admin.source(), "rest Alex"));
        assertTrue(alex.rested);
        assertTrue(admin.text().get(1).contains("Reset the time since rest for Alex."), admin.text().toString());
        assertTrue(alex.text().get(0).contains("You feel rested."), alex.text().toString());

        assertEquals(1, run(platform.consoleSource(), "ice Alex"));
        assertTrue(alex.frozen);
        assertTrue(platform.console.stream().anyMatch(line -> line.contains("Applied frost to Alex")), platform.console.toString());
    }

    @Test
    void theTargetIsNamedWhenVerboseAndToldNothingWithS() throws Exception {
        Path config = folder.resolve("config.yml");
        Files.writeString(config, Files.readString(config).replace("verbose-receive-messages: false", "verbose-receive-messages: true"));
        platform.config.reload();
        assertEquals(1, run(admin.source(), "ice Alex"));
        assertTrue(alex.text().get(0).contains("You feel a sudden chill, sent by Admin."), alex.text().toString());
        assertEquals(1, run(admin.source(), "rest Alex -s"));
        assertTrue(alex.rested);
        assertEquals(1, alex.text().size(), alex.text().toString());
    }

    @Test
    void membersCannotUseThemWithoutAPermission() {
        assertThrows(CommandSyntaxException.class, () -> run(alex.source(), "ice"));
        assertThrows(CommandSyntaxException.class, () -> run(alex.source(), "rest"));
        assertThrows(CommandSyntaxException.class, () -> run(alex.source(), "scale 2"));
        assertFalse(alex.frozen);
        assertFalse(alex.rested);
        NativeCommandTree<TestPlatform.Source> tree = NativeCommandTree.of(dispatcher);
        // Named nodes defaulting to operators, so /checkperm and /checkcommand can name them.
        assertEquals(Boolean.FALSE, tree.defaultOf("allium.ice"));
        assertEquals(Boolean.FALSE, tree.defaultOf("allium.rest"));
        assertEquals(Boolean.FALSE, tree.defaultOf("allium.scale"));
    }

    @Test
    void scaleSetsTheBaseValueInPapersRange() throws Exception {
        assertEquals(1, run(admin.source(), "scale 2.50"));
        assertEquals(2.5, admin.scale);
        assertTrue(admin.text().get(0).contains("Set Admin scale to 2.5."), admin.text().toString());

        assertEquals(1, run(admin.source(), "scale 0 Alex"));
        assertEquals(0.1, alex.scale);

        assertEquals(0, run(admin.source(), "scale 17"));
        assertEquals(0, run(admin.source(), "scale big"));
        assertEquals(0.1, alex.scale);
        assertTrue(admin.text().get(admin.text().size() - 1).contains("/scale <0..16> [player]"), admin.text().toString());

        platform.scaleAttribute = false;
        assertEquals(0, run(admin.source(), "scale 1 Alex"));
        assertTrue(admin.text().get(admin.text().size() - 1).contains("scale attribute is unavailable"), admin.text().toString());
        assertEquals(0.1, alex.scale);
    }

    @Test
    void scaleParsesLikePaper() {
        assertEquals(0.1, NativeStatusCommands.parseScale("0"));
        assertEquals(16.0, NativeStatusCommands.parseScale("16"));
        assertNull(NativeStatusCommands.parseScale("-1"));
        assertNull(NativeStatusCommands.parseScale("16.01"));
        assertNull(NativeStatusCommands.parseScale("NaN"));
        assertNull(NativeStatusCommands.parseScale("Infinity"));
    }
}
