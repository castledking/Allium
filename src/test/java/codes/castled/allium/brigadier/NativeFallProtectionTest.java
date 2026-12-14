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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /toggleslowfall and the slow falling given when /fly is turned off in mid-air. */
class NativeFallProtectionTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin;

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
        NativeFallProtection.reset();
    }

    @AfterEach
    void forget() {
        NativeFallProtection.reset();
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private void ticks(int count) {
        for (int i = 0; i < count; i++) NativeFallProtection.tick(platform, platform.consoleSource());
    }

    private String last() {
        return admin.text().get(admin.text().size() - 1);
    }

    @Test
    void losingFlightInMidAirGivesSlowFallingUntilLanding() throws Exception {
        admin.airborne = true;
        run(admin, "fly");
        assertEquals(1, admin.slowFalls);
        assertTrue(NativeFallProtection.protecting(admin.id));
        ticks(NativeFallProtection.CHECK_TICKS);
        assertEquals(2, admin.slowFalls);
        admin.airborne = false;
        ticks(NativeFallProtection.CHECK_TICKS);
        assertEquals(2, admin.slowFalls);
        assertFalse(NativeFallProtection.protecting(admin.id));
    }

    @Test
    void onTheGroundNothingIsGiven() throws Exception {
        run(admin, "fly");
        assertEquals(0, admin.slowFalls);
    }

    @Test
    void toggleSlowFallTurnsProtectionOffAndStopsARenewal() throws Exception {
        admin.airborne = true;
        run(admin, "fly");
        assertEquals(1, run(admin, "toggleslowfall"));
        assertTrue(last().contains("Slow fall protection disabled"), admin.text().toString());
        assertFalse(NativeFallProtection.protecting(admin.id));
        ticks(NativeFallProtection.CHECK_TICKS);
        run(admin, "fly");
        assertEquals(1, admin.slowFalls);

        assertEquals(1, run(admin, "tsf status"));
        assertTrue(last().contains("disabled"), last());
        assertEquals(1, run(admin, "slowfalltoggle on"));
        assertTrue(last().contains("enabled"), last());
        run(admin, "fly");
        assertEquals(2, admin.slowFalls);
    }

    @Test
    void creativeAndSpectatorAreNotProtected() throws Exception {
        admin.airborne = true;
        admin.gameMode = "creative";
        run(admin, "fly");
        assertEquals(0, admin.slowFalls);
    }

    @Test
    void badInputShowsUsageAndMembersCannotUseIt() throws Exception {
        assertEquals(0, run(admin, "toggleslowfall maybe"));
        assertTrue(last().contains("/toggleslowfall [on|off|status]"), last());
        TestPlatform.Player alex = platform.join("Alex", false);
        assertThrows(CommandSyntaxException.class, () -> run(alex, "toggleslowfall"));
    }
}
