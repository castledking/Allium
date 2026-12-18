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
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /clearinventory item filters, counts and *, each run twice for the confirmation. */
class NativeClearInventoryTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin, alex, bea;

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
        bea = platform.join("Bea", false);
        for (String id : new String[]{"minecraft:dirt", "minecraft:stone", "minecraft:diamond"}) platform.stackSizes.put(id, 64);
        for (TestPlatform.Player player : new TestPlatform.Player[]{admin, alex, bea}) player.items = stock();
        NativeClearConfirmation.reset();
    }

    @AfterEach
    void forget() {
        NativeClearConfirmation.reset();
    }

    private static LinkedHashMap<String, Integer> stock() {
        LinkedHashMap<String, Integer> items = new LinkedHashMap<>();
        items.put("minecraft:dirt", 20);
        items.put("minecraft:stone", 10);
        items.put("minecraft:diamond", 3);
        return items;
    }

    /** Runs a clear twice, as the confirmation wants. */
    private int twice(TestPlatform.Source source, String command) throws CommandSyntaxException {
        dispatcher.execute(command, source);
        return dispatcher.execute(command, source);
    }

    private static String last(TestPlatform.Player player) {
        return player.text().get(player.text().size() - 1);
    }

    @Test
    void anItemAndACountForYourself() throws Exception {
        assertEquals(1, twice(admin.source(), "ci dirt 5"));
        assertEquals(Map.of("minecraft:dirt", 15, "minecraft:stone", 10, "minecraft:diamond", 3), admin.items);
        assertTrue(last(admin).contains("Cleared 5 item(s) from your inventory"), last(admin));
        assertEquals(1, twice(admin.source(), "clean minecraft:stone,diamond"));
        assertEquals(Map.of("minecraft:dirt", 15), admin.items);
        assertEquals(1, twice(admin.source(), "ci"));
        assertTrue(admin.items.isEmpty());
        assertTrue(last(admin).contains("Cleared 15 item(s)"), last(admin));
    }

    @Test
    void anotherPlayersItems() throws Exception {
        assertEquals(1, twice(admin.source(), "ci Alex stone 4"));
        assertEquals(6, alex.items.get("minecraft:stone"));
        assertTrue(last(admin).contains("Cleared 4 item(s) from Alex's inventory"), last(admin));
        assertTrue(last(alex).contains("Cleared 4 item(s) from your inventory"), last(alex));
        assertEquals(1, twice(admin.source(), "ci Alex all 2 -s"));
        assertEquals(18, alex.items.get("minecraft:dirt"));
        assertEquals(1, twice(admin.source(), "clearinvent Alex"));
        assertTrue(alex.items.isEmpty());
    }

    @Test
    void everyoneOnlineWithStar() throws Exception {
        assertEquals(1, twice(platform.consoleSource(), "ci * diamond"));
        for (TestPlatform.Player player : new TestPlatform.Player[]{admin, alex, bea}) {
            assertEquals(null, player.items.get("minecraft:diamond"), player.name);
            assertEquals(20, player.items.get("minecraft:dirt"));
        }
    }

    @Test
    void refusals() throws Exception {
        dispatcher.execute("ci Alex emerald", admin.source());
        assertTrue(last(admin).contains("Unknown material emerald"), last(admin));
        dispatcher.execute("ci Alex dirt many", admin.source());
        assertTrue(last(admin).contains("'many' is not a valid number"), last(admin));
        dispatcher.execute("ci ** dirt", admin.source());
        assertTrue(last(admin).contains("unavailable"), last(admin));
        dispatcher.execute("ci Nobody", admin.source());
        assertTrue(last(admin).contains("not found"), last(admin));
        dispatcher.execute("ci Alex dirt 1 2", admin.source());
        assertTrue(last(admin).contains("Usage"), last(admin));
        assertEquals(stock(), alex.items);
    }

    @Test
    void materialAndSlotExclusions() throws Exception {
        // -diamond spares diamonds while everything else goes.
        assertEquals(1, twice(admin.source(), "ci -diamond"));
        assertEquals(Map.of("minecraft:diamond", 3), admin.items);
        admin.items = stock();
        // -a (armor slots 36-39) and -o (offhand 40) match none of the test slots 0-2: all goes.
        assertEquals(1, twice(admin.source(), "ci -a -o"));
        assertTrue(admin.items.isEmpty());
        admin.items = stock();
        // TestPlatform assigns slots by entry order (dirt 0, stone 1, diamond 2, all hotbar):
        // -h spares the whole hotbar, -m spares only the selected slot 0 (dirt).
        assertEquals(1, twice(admin.source(), "ci -h"));
        assertEquals(stock(), admin.items);
        assertEquals(1, twice(admin.source(), "ci -m"));
        assertEquals(Map.of("minecraft:dirt", 20), admin.items);
        // Exclusions compose with an item filter and a count.
        admin.items = stock();
        assertEquals(1, twice(admin.source(), "ci Alex dirt -stone"));
        assertEquals(null, alex.items.get("minecraft:dirt"));
        assertEquals(10, alex.items.get("minecraft:stone"));
        dispatcher.execute("ci -emerald", admin.source());
        assertTrue(last(admin).contains("Unknown material emerald"), last(admin));
    }

    @Test
    void withoutCountingOnlyAWholeClearWorks() throws Exception {
        alex.items = null;
        assertEquals(1, twice(admin.source(), "ci Alex"));
        assertEquals(1, alex.clears);
        assertTrue(last(admin).contains("Cleared all item(s)"), last(admin));
        assertEquals(0, twice(admin.source(), "ci Alex dirt"));
        assertTrue(last(admin).contains("not supported"), last(admin));
    }
}
