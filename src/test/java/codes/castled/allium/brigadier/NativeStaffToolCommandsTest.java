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
import codes.castled.allium.xp.Experience;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /exp, /more, /invsee, /break and /spawnmob on the shared Fabric/NeoForge command layer. */
class NativeStaffToolCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("xp").executes(ctx -> 7)); // vanilla's
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void expShowsAndChangesExperienceWhileVanillaKeepsXp() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        assertEquals(7, run(admin, "xp"), "bare /xp stays vanilla's");

        assertEquals(1, run(alex, "exp"));
        assertTrue(last(alex).contains("You have 0 experience points: level 0, 7 more for the next level"), alex.text().toString());
        assertFalse(dispatcher.getRoot().getChild("exp").getChild("give").canUse(alex.source()), "changes are for operators");

        assertEquals(1, run(admin, "exp give Alex 5L"));
        assertEquals(5, alex.experience.level());
        assertTrue(last(admin).contains("Alex now has 55 experience points (level 5)"), admin.text().toString());
        assertTrue(last(alex).contains("Your experience was changed: 55 points (level 5)"), alex.text().toString());

        assertEquals(1, run(admin, "exp take Alex 10 points"));
        assertEquals(45, alex.experience.total());
        assertEquals(1, run(admin, "exp set Alex 100"));
        assertEquals(100, alex.experience.total());
        assertEquals(1, run(admin, "exp Alex"));
        assertTrue(last(admin).contains("Alex has 100 experience points: level 7"), admin.text().toString());
        assertEquals(1, run(admin, "exp reset Alex"));
        assertEquals(0, alex.experience.total());

        assertEquals(0, run(admin, "exp give Alex lots"));
        assertTrue(last(admin).contains("lots is not an amount"), admin.text().toString());
    }

    @Test
    void moreFillsOrSizesTheHeldStack() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        admin.heldCount = 3;
        admin.heldMax = 64;

        assertEquals(64, run(admin, "more"));
        assertEquals(64, admin.heldCount);
        assertTrue(last(admin).contains("Filled held stack to 64"), admin.text().toString());
        assertEquals(16, run(admin, "more 16"));
        assertEquals(0, run(admin, "more 65"));
        assertTrue(last(admin).contains("cannot be stacked above 64"), admin.text().toString());
        assertEquals(0, run(admin, "more 0"));
        assertTrue(last(admin).contains("'0' is not a valid number"), admin.text().toString());

        assertEquals(0, run(admin, "more 5 Alex"));
        assertTrue(last(admin).contains("Hold an item in your main hand"), admin.text().toString());
        admin.heldCount = 1;
        admin.heldMax = 1;
        assertEquals(0, run(admin, "more"), "a sword cannot stack");
        assertTrue(last(admin).contains("cannot be stacked above 1"), admin.text().toString());
        alex.heldCount = 1;
        alex.heldMax = 16;
        assertEquals(8, run(admin, "more 8 Alex"));
        assertEquals(8, alex.heldCount);
        assertTrue(last(admin).contains("Filled Alex's held stack to 8"), admin.text().toString());
    }

    @Test
    void invseeOpensAnotherPlayersInventory() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Alex", false);
        assertEquals(1, run(admin, "invsee Alex"));
        assertEquals("invsee:Alex", admin.openMenu);
        assertEquals(0, run(admin, "invsee Admin"));
        assertTrue(last(admin).contains("your own inventory"), admin.text().toString());
    }

    @Test
    void breakMinesTheTargetBlockUnlessRefused() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        assertEquals(0, run(admin, "break"));
        assertTrue(last(admin).contains("Look at a nearby block first"), admin.text().toString());
        platform.looking.put(admin, new int[]{4, 70, -2});
        assertEquals(1, run(admin, "break"));
        assertEquals(List.of("4,70,-2"), platform.broken);
        platform.unbreakable.add("4,70,-2");
        assertEquals(0, run(admin, "break"));
        assertTrue(last(admin).contains("You cannot change that block"), admin.text().toString());
    }

    @Test
    void spawnmobSummonsOnTheTargetBlockOrAtAPlayerWithinTheLimit() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        alex.position = new Homes.Position("minecraft:the_nether", 10.5, 40, -3.5, 0F, 0F);
        platform.looking.put(admin, new int[]{1, 63, 2});

        assertEquals(3, run(admin, "mob zombie 3"));
        assertEquals(3, platform.ran.size());
        assertEquals("minecraft:overworld 1.5 64.0 2.5: summon minecraft:zombie ~ ~ ~", platform.ran.get(0));
        assertTrue(last(admin).contains("Spawned 3 zombie"), admin.text().toString());

        platform.ran.clear();
        assertEquals(10, run(admin, "spawnmob minecraft:blaze 50 Alex"));
        assertEquals(10, platform.ran.size());
        assertTrue(platform.ran.get(0).startsWith("minecraft:the_nether 10.5 40.0 -3.5:"), platform.ran.get(0));
        assertTrue(admin.text().stream().anyMatch(l -> l.contains("Amount reduced to the server spawn limit (10)")), admin.text().toString());

        assertEquals(0, run(admin, "spawnmob dragonfly"));
        assertTrue(last(admin).contains("Unknown or unspawnable mob: dragonfly"), admin.text().toString());
        assertEquals(0, run(admin, "spawnmob player"));
        assertEquals(0, run(admin, "spawnmob zombie none"));
        assertTrue(last(admin).contains("Amount must be a positive whole number"), admin.text().toString());
        assertEquals(0, run(admin, "spawnmob zombie 2 Alex extra"));
        assertTrue(last(admin).contains("/spawnmob <mob> [amount] [player]"), admin.text().toString());
    }
}
