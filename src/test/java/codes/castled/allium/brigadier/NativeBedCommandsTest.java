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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /bed, /home bed and the bed entry of /homes. */
class NativeBedCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player alex;
    final Homes.Position bed = new Homes.Position("minecraft:overworld", 40.5, 70.5625, -12.5, 90F, 0F);

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
        alex = platform.join("Alex", false);
    }

    private int run(TestPlatform.Source source, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, source);
    }

    private String last(TestPlatform.Player player) {
        return player.text().get(player.text().size() - 1);
    }

    @Test
    void bedAndHomeBedTeleportToTheRespawnPoint() throws Exception {
        alex.bed = bed;
        assertEquals(1, run(alex.source(), "bed"));
        assertSame(bed, alex.position);

        alex.position = new Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0F, 0F);
        assertEquals(1, run(alex.source(), "home bed"));
        assertSame(bed, alex.position);
        assertEquals(1, run(alex.source(), "allium:bed"));
    }

    @Test
    void missingBedIsReportedAndNothingMoves() throws Exception {
        Homes.Position start = alex.position;
        assertEquals(0, run(alex.source(), "bed"));
        assertTrue(last(alex).contains("no bed or charged respawn anchor"), alex.text().toString());
        assertEquals(0, run(alex.source(), "home bed"));
        assertSame(start, alex.position);
    }

    @Test
    void bareHomeUsesTheBedOnlyWhileNoHomeIsSet() throws Exception {
        alex.bed = bed;
        assertEquals(1, run(alex.source(), "home"));
        assertSame(bed, alex.position);

        alex.position = new Homes.Position("minecraft:overworld", 5.5, 64, 5.5, 0F, 0F);
        assertEquals(1, run(alex.source(), "sethome"));
        alex.position = new Homes.Position("minecraft:overworld", 99.5, 64, 99.5, 0F, 0F);
        assertEquals(1, run(alex.source(), "home"));
        assertEquals(5.5, alex.position.x);
    }

    @Test
    void homesListsTheBedLastWhenSet() throws Exception {
        run(alex.source(), "homes");
        assertTrue(last(alex).contains("no homes"), alex.text().toString());
        alex.bed = bed;
        run(alex.source(), "sethome base");
        run(alex.source(), "homes");
        assertTrue(last(alex).contains("base, bed"), alex.text().toString());
    }

    @Test
    void bedStaysReservedForHomeNames() throws Exception {
        alex.bed = bed;
        assertEquals(0, run(alex.source(), "sethome bed"));
        assertEquals(0, run(alex.source(), "delhome bed"));
    }

    @Test
    void loadersWithoutRespawnPointsReportAnUnsupportedVersion() throws Exception {
        platform.respawns = false;
        alex.bed = bed;
        assertEquals(0, run(alex.source(), "bed"));
        assertTrue(last(alex).contains("not supported"), alex.text().toString());
        assertEquals(0, run(alex.source(), "home bed"));
        assertTrue(last(alex).toLowerCase().contains("reserved") || last(alex).contains("bed"), alex.text().toString());
    }
}
