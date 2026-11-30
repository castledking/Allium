package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.Homes;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /togglejail and /there on the shared Fabric/NeoForge command layer. */
class NativeToggleJailTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    NativeModeration moderation;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
        moderation = new NativeModeration(folder);
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    private static Homes.Position at(double x, double z) {
        return new Homes.Position("minecraft:overworld", x, 64, z, 0F, 0F);
    }

    @Test
    void togglejailJailsInTheOnlyJailThenReleases() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        alex.position = at(300, 300);
        assertEquals(0, run(admin, "tjail Alex"));
        assertTrue(last(admin).contains("No jails are defined"), admin.text().toString());

        moderation.setJail("cells", at(10, 10));
        assertEquals(1, run(admin, "togglejail Alex"));
        assertNotNull(moderation.activeJail(alex.id, System.currentTimeMillis()));
        assertEquals(10, alex.position.x);

        assertEquals(1, run(admin, "togglejail Alex"));
        assertNull(moderation.activeJail(alex.id, System.currentTimeMillis()));
        assertEquals(300, alex.position.x, "back where they were");
    }

    @Test
    void togglejailAsksWhichJailAndMovesBetweenJails() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        alex.position = at(300, 300);
        moderation.setJail("cells", at(10, 10));
        moderation.setJail("pit", at(-20, -20));

        assertEquals(0, run(admin, "togglejail Alex"));
        assertTrue(last(admin).contains("Name a jail: cells, pit") || last(admin).contains("Name a jail: pit, cells"), admin.text().toString());

        assertEquals(1, run(admin, "togglejail Alex cells 10m"));
        NativeModeration.JailRecord record = moderation.activeJail(alex.id, System.currentTimeMillis());
        assertTrue(record.expiresAtMillis > System.currentTimeMillis(), "timed");

        assertEquals(1, run(admin, "togglejail Alex pit"));
        assertEquals("pit", moderation.activeJail(alex.id, System.currentTimeMillis()).jailName.toLowerCase());
        assertEquals(-20, alex.position.x);
        assertEquals(1, run(admin, "togglejail Alex"));
        assertEquals(300, alex.position.x, "the return spot survived the move");
    }

    @Test
    void thereIsForOperators() {
        TestPlatform.Player alex = platform.join("Alex", false);
        assertNotNull(dispatcher.getRoot().getChild("there"));
        assertNotNull(dispatcher.getRoot().getChild("tpthere"));
        assertFalse(dispatcher.getRoot().getChild("there").canUse(alex.source()));
    }
}
