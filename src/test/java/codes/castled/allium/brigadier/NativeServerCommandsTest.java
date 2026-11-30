package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.NativeTickRate;
import codes.castled.allium.portable.TeleportRequests;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /gc, /mutes, /broadcastworld and /compass on the shared Fabric/NeoForge command layer. */
class NativeServerCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    @Test
    void gcReportsRuntimeMemoryPlayersAndWorlds() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Alex", false);
        assertFalse(dispatcher.getRoot().getChild("tps").canUse(platform.join("Member", false).source()));

        assertEquals(1, run(admin, "lag"));
        List<String> text = admin.text();
        assertTrue(text.get(0).matches(".*Runtime uptime: \\S+, TPS: N/A"), text.toString());
        assertTrue(text.get(1).matches(".*Memory: \\d+ MB used / \\d+ MB allocated / \\d+ MB max(, Disk free: [\\d.]+/[\\d.]+ GB)?"), text.toString());
        assertTrue(text.get(2).contains("Players: 3/20, Worlds (1):"), text.toString());
        assertEquals("  - overworld: ? chunks, ? entities", text.get(3), "a loader without world counts says so");
    }

    @Test
    void tickRateAveragesTheLastMinuteAndCapsAtTwenty() {
        NativeTickRate rate = new NativeTickRate();
        assertNull(rate.perSecond());
        long t = 0;
        for (int i = 0; i < 21; i++) { rate.tick(t); t += 100_000_000L; } // 10 ticks a second
        assertEquals(10.0, rate.perSecond(), 1e-9);
        for (int i = 0; i < 1300; i++) { rate.tick(t); t += 40_000_000L; } // faster than 20
        assertEquals(20.0, rate.perSecond(), 1e-9);
    }

    @Test
    void mutesListsActiveMutesSoonestFirst() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        assertEquals(1, run(admin, "mutes"));
        assertTrue(admin.text().get(0).contains("There are no active mutes"), admin.text().toString());

        NativeModeration moderation = new NativeModeration(folder);
        long now = System.currentTimeMillis();
        moderation.mute(java.util.UUID.randomUUID(), "Forever", "Admin", 0L, "spam", now);
        moderation.mute(java.util.UUID.randomUUID(), "Soon", "Mod", 90_000L, "caps", now);
        moderation.mute(java.util.UUID.randomUUID(), "Gone", "Mod", 1_000L, "old", now - 5_000L);

        assertEquals(2, run(admin, "mutelist"));
        List<String> text = admin.text();
        assertTrue(text.get(1).contains("Active mutes (2):"), text.toString());
        assertTrue(text.get(2).startsWith("- Soon (1m"), text.toString());
        assertTrue(text.get(2).endsWith("by Mod): caps"), text.toString());
        assertEquals("- Forever (permanent, by Admin): spam", text.get(3));
    }

    @Test
    void broadcastWorldReachesOnlyThatWorld() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player nether = platform.join("Nether", false);
        nether.position = new Homes.Position("minecraft:the_nether", 0, 64, 0, 0F, 0F);
        platform.worlds.put("minecraft:overworld", null);
        platform.worlds.put("minecraft:the_nether", null);

        assertEquals(1, run(admin, "bcw nether Lava drills at noon"));
        assertEquals(List.of("[Broadcast] Lava drills at noon"), nether.text());
        assertTrue(admin.text().isEmpty(), "players in other worlds hear nothing");

        assertEquals(0, run(admin, "broadcastworld mars hi"));
        assertTrue(admin.text().get(0).contains("World mars not found"), admin.text().toString());
    }

    @Test
    void compassNamesTheEightDirections() throws Exception {
        TestPlatform.Player alex = platform.join("Alex", false);
        float[] yaws = {180F, -135F, -90F, -45F, 0F, 45F, 90F, 135F, 205F};
        String[] names = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west", "north-east"};
        for (int i = 0; i < yaws.length; i++) {
            alex.position = new Homes.Position("minecraft:overworld", 0, 64, 0, yaws[i], 0F);
            alex.lines.clear();
            assertEquals(1, run(alex, "direction"));
            assertTrue(alex.text().get(0).contains("You are facing " + names[i] + " ("), yaws[i] + ": " + alex.text());
        }
    }
}
