package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeModeration;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /spectate: the configured commands run as the server or as the staff member. */
class NativeSpectateCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    NativeModeration.SessionState modState;
    TestPlatform.Player admin;
    TestPlatform.Player alex;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        platform.spawn = new codes.castled.allium.portable.Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0F, 0F);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        modState = new NativeModeration.SessionState();
        NativeSpectateCommands.register(dispatcher, platform, modState, NativeCommands.onlinePlayers(platform, modState));
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void spectateRunsTheDefaultCommandsAsTheServer() throws Exception {
        assertEquals(1, run(admin, "spectate Alex"));
        assertEquals(2, platform.ran.size(), platform.ran.toString());
        assertTrue(platform.ran.get(0).endsWith(": tp Admin Alex"), platform.ran.toString());
        assertTrue(platform.ran.get(1).endsWith(": gmsp Admin"), platform.ran.toString());
        assertTrue(last(admin).contains("Now spectating"), admin.text().toString());
        assertTrue(last(admin).contains("Alex"), admin.text().toString());
        assertEquals(0, run(admin, "spectate Admin"));
        assertTrue(last(admin).contains("cannot spectate yourself"), admin.text().toString());
        assertEquals(0, run(admin, "spectate Nobody"));
        assertTrue(last(admin).contains("not found"), admin.text().toString());
        assertFalse(dispatcher.getRoot().getChild("spectate").canUse(alex.source()), "/spectate is for operators");
    }

    @Test
    void vanishedPlayersAreInvisibleToNonOperators() throws Exception {
        modState.setVanished(platform.id(alex), true);
        TestPlatform.Player helper = platform.join("Helper", false);
        assertEquals(1, run(admin, "spectate Alex"), "operators still see vanished players");
        assertEquals(0, NativeSpectateCommands.spectate(platform, modState, helper.source(), "Alex"));
        assertTrue(last(helper).contains("not found"), helper.text().toString());
    }
}
