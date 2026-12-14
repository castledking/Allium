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

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /unlimited and the refill after a placement. */
class NativeUnlimitedTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin, alex;

    @BeforeEach
    void start() {
        NativeUnlimited.reset();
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

    @AfterEach
    void forget() {
        NativeUnlimited.reset();
    }

    private int run(TestPlatform.Source source, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, source);
    }

    private static String last(TestPlatform.Player player) {
        return player.text().get(player.text().size() - 1);
    }

    private void tick() {
        NativeUnlimited.tick(platform, platform.consoleSource());
    }

    /** One block placed from the main hand: the stack shrinks and the statistic rises. */
    private static void place(TestPlatform.Player player, String item) {
        player.mainCount--;
        player.uses.merge(item, 1, Integer::sum);
    }

    @Test
    void togglesListsClearsAndKeepsTheList() throws Exception {
        assertEquals(1, run(admin.source(), "unlimited stone"));
        assertTrue(last(admin).contains("Enabled unlimited stone for Admin"), last(admin));
        assertEquals(1, run(admin.source(), "ul minecraft:dirt"));
        assertEquals(1, run(admin.source(), "unl list"));
        assertTrue(last(admin).contains("Unlimited blocks for Admin: dirt, stone"), last(admin));
        assertTrue(new String(Files.readAllBytes(folder.resolve("unlimited.properties"))).contains("dirt,stone"));
        NativeUnlimited.reset();
        assertEquals(NativeUnlimited.items(folder, admin.id).toString(), "[dirt, stone]", "read back from the file");
        assertEquals(1, run(admin.source(), "unlimited stone"));
        assertTrue(last(admin).contains("Disabled unlimited stone"), last(admin));
        assertEquals(1, run(admin.source(), "unlimited clear"));
        assertTrue(last(admin).contains("Cleared unlimited blocks for Admin"), last(admin));
        assertEquals(1, run(admin.source(), "unlimited list"));
        assertTrue(last(admin).contains("Admin: -"), last(admin));
    }

    @Test
    void refusalsAndOthers() throws Exception {
        assertEquals(0, run(admin.source(), "unlimited diamond"));
        assertTrue(last(admin).contains("Choose a placeable block item"), last(admin));
        assertEquals(0, run(platform.consoleSource(), "unlimited stone"));
        assertEquals(1, run(platform.consoleSource(), "unlimited stone Alex"));
        assertEquals("[stone]", NativeUnlimited.items(folder, alex.id).toString());
        assertEquals(0, run(admin.source(), "unlimited stone Nobody"));
        assertThrows(CommandSyntaxException.class, () -> run(alex.source(), "unlimited list"), "members lack it");
    }

    @Test
    void aPlacedBlockIsPutBackButADroppedOneIsNot() throws Exception {
        run(admin.source(), "unlimited stone");
        admin.mainItem = "stone";
        admin.mainCount = 10;
        tick();
        place(admin, "stone");
        tick();
        assertEquals(10, admin.mainCount, "refilled after the placement");
        tick();
        admin.mainCount--;
        tick();
        assertEquals(9, admin.mainCount, "a drop does not raise the statistic, so it is not refilled");
        admin.mainCount = 1;
        admin.mainStack = new Object();
        tick();
        place(admin, "stone");
        tick();
        assertEquals("stone", admin.mainItem);
        assertEquals(1, admin.mainCount, "the last block comes back too");
    }

    @Test
    void onlySurvivalPlainStacksAndListedItemsRefill() throws Exception {
        run(admin.source(), "unlimited stone");
        admin.mainItem = "dirt";
        admin.mainCount = 5;
        tick();
        place(admin, "dirt");
        tick();
        assertEquals(4, admin.mainCount, "dirt is not on the list");
        admin.mainItem = "stone";
        admin.mainCount = 5;
        admin.mainPlain = false;
        admin.mainStack = new Object();
        tick();
        place(admin, "stone");
        tick();
        assertEquals(4, admin.mainCount, "a named stack is not refilled");
        admin.mainPlain = true;
        admin.gameMode = "creative";
        tick();
        place(admin, "stone");
        tick();
        assertEquals(3, admin.mainCount, "creative is left to the game");
        admin.gameMode = "survival";
        admin.mainCount = 0;
        admin.offItem = "stone";
        admin.offCount = 3;
        tick();
        admin.offCount--;
        admin.uses.merge("stone", 1, Integer::sum);
        tick();
        assertEquals(3, admin.offCount, "the off hand is refilled too");
        tick();
        admin.mainItem = "stone";
        admin.mainCount = 4;
        admin.mainStack = new Object();
        place(admin, "stone");
        tick();
        assertEquals(3, admin.mainCount, "a stack swapped in during the same tick is not topped up");
    }
}
