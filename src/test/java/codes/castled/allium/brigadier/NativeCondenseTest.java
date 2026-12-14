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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /condense: its arguments and answers; the crafting itself is the loader's. */
class NativeCondenseTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin, alex;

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
        platform.stackSizes.put("minecraft:iron_ingot", 64);
        platform.stackSizes.put("minecraft:snowball", 16);
    }

    private int run(TestPlatform.Source source, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, source);
    }

    private static String last(TestPlatform.Player player) {
        return player.text().get(player.text().size() - 1);
    }

    @Test
    void condensesEverythingOrOneItem() throws Exception {
        platform.condensed = 5;
        assertEquals(1, run(admin.source(), "condense"));
        assertNull(platform.condenseOnly);
        assertTrue(last(admin).contains("Condensed your items into 5 blocks"), last(admin));
        assertEquals(1, run(admin.source(), "compact iron_ingot"));
        assertEquals("minecraft:iron_ingot", platform.condenseOnly);
        assertEquals(1, run(admin.source(), "toblocks minecraft:snowball"));
        assertEquals("minecraft:snowball", platform.condenseOnly);
    }

    @Test
    void nothingToCondenseUnknownItemsAndUnsupportedVersions() throws Exception {
        assertEquals(0, run(admin.source(), "blocks"));
        assertTrue(last(admin).contains("No items could be condensed"), last(admin));
        platform.condenseOnly = "unset";
        assertEquals(0, run(admin.source(), "condense not_an_item"));
        assertTrue(last(admin).contains("/condense [item]"), last(admin));
        assertEquals("unset", platform.condenseOnly, "the loader is not asked");
        platform.condensed = null;
        assertEquals(0, run(admin.source(), "condense"));
        assertTrue(last(admin).contains("not supported"), last(admin));
    }

    @Test
    void operatorsOnlyByDefaultAndPlayersOnly() throws Exception {
        assertThrows(CommandSyntaxException.class, () -> run(alex.source(), "condense"));
        assertEquals(0, run(platform.consoleSource(), "condense"));
    }
}
