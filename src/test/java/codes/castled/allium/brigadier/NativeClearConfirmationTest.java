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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /clearinventory asks for the same command twice within 30 seconds, and the toggle that turns that off. */
class NativeClearConfirmationTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin, alex;
    final AtomicLong now = new AtomicLong(1_000_000);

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
        NativeClearConfirmation.reset();
        NativeClearConfirmation.clock = now::get;
    }

    @AfterEach
    void forget() {
        NativeClearConfirmation.reset();
    }

    private int run(TestPlatform.Source source, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, source);
    }

    private static String last(TestPlatform.Player player) {
        return player.text().get(player.text().size() - 1);
    }

    @Test
    void theSameClearTwiceWithinThirtySecondsGoesAhead() throws Exception {
        run(admin.source(), "ci");
        assertEquals(0, admin.clears);
        assertTrue(last(admin).contains("again within 30 seconds"), last(admin));
        now.addAndGet(29_000);
        run(admin.source(), "clearinventory");
        assertEquals(1, admin.clears);
        run(admin.source(), "ci");
        assertEquals(1, admin.clears, "a finished confirmation is not reused");
    }

    @Test
    void aLateOrDifferentRepeatAsksAgain() throws Exception {
        run(admin.source(), "ci");
        now.addAndGet(NativeClearConfirmation.MILLIS);
        run(admin.source(), "ci");
        assertEquals(0, admin.clears, "expired");
        run(admin.source(), "ci Alex");
        assertEquals(0, alex.clears, "another target is another command");
        run(admin.source(), "ci Alex -s");
        assertEquals(0, alex.clears, "the silent form is another command");
        run(admin.source(), "ci Alex -s");
        assertEquals(1, alex.clears);
    }

    @Test
    void theConsoleConfirmsToo() throws Exception {
        run(platform.consoleSource(), "ci Alex");
        assertEquals(0, alex.clears);
        run(platform.consoleSource(), "ci Alex");
        assertEquals(1, alex.clears);
    }

    @Test
    void togglesTurnConfirmationOffAndOn() throws Exception {
        run(admin.source(), "ci");
        assertEquals(1, run(admin.source(), "clearinventoryconfirmtoggle"));
        assertTrue(last(admin).contains("Inventory clear confirmation disabled"), last(admin));
        run(admin.source(), "ci");
        assertEquals(1, admin.clears, "cleared at once");
        run(admin.source(), "clearconfirm");
        assertTrue(last(admin).contains("enabled"), last(admin));
        run(admin.source(), "clearconfirmoff");
        run(admin.source(), "clearinventoryconfirmoff");
        assertTrue(last(admin).contains("disabled"), last(admin));
        run(admin.source(), "clearconfirmon");
        assertTrue(last(admin).contains("enabled"), last(admin));
        run(admin.source(), "ci");
        assertEquals(1, admin.clears, "asks again");
    }

    @Test
    void everyPlayerHasTheToggleButTheConsoleCannotUseIt() throws Exception {
        assertEquals(1, run(alex.source(), "clearconfirmoff"));
        assertEquals(0, run(platform.consoleSource(), "clearconfirmoff"));
        assertTrue(platform.console.get(platform.console.size() - 1).contains("players"), platform.console.toString());
    }
}
