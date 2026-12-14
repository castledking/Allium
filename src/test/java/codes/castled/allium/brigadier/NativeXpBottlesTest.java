package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.TeleportRequests;
import codes.castled.allium.xp.Experience;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /xpbottle and redeeming the bottles it makes. */
class NativeXpBottlesTest {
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
        NativeXpBottleCommands.register(dispatcher, platform, NativeCommands.onlinePlayers(platform, new NativeModeration.SessionState()));
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
        platform.spawn = new codes.castled.allium.portable.Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0F, 0F);
    }

    @AfterEach
    void restore() {
        NativeXpBottleCommands.random = (min, max) -> min == max ? min : java.util.concurrent.ThreadLocalRandom.current().nextInt(min, max + 1);
    }

    private int run(TestPlatform.Source source, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, source);
    }

    private String lastGive() {
        String ran = platform.ran.get(platform.ran.size() - 1);
        return ran.substring(ran.indexOf(": ") + 2);
    }

    private static String last(TestPlatform.Player player) {
        return player.text().get(player.text().size() - 1);
    }

    @Test
    void withdrawingTakesTheExperienceAndGivesABottle() throws Exception {
        alex.experience = Experience.fromTotal(500);
        assertEquals(1, run(alex.source(), "xpbottle 120"));
        assertEquals(380, alex.experience.total());
        String give = lastGive();
        assertTrue(give.startsWith("give Alex minecraft:experience_bottle["), give);
        assertTrue(give.contains("\"allium:xp_voucher_amount\":120") && give.contains("\"allium:xp_voucher_signer\":\"Alex\""), give);
        assertTrue(last(alex).contains("Created an XP bottle for 120 XP"), last(alex));

        assertEquals(1, run(alex.source(), "withdrawxp all"));
        assertEquals(0, alex.experience.total());
        assertTrue(last(alex).contains("380 XP"), last(alex));
    }

    @Test
    void levelsAndRefusals() throws Exception {
        alex.experience = Experience.fromTotal(Experience.totalForLevel(5));
        assertEquals(1, run(alex.source(), "bottle 5L"));
        assertEquals(0, alex.experience.total());
        assertEquals(0, run(alex.source(), "xpbottle 10"));
        assertTrue(last(alex).contains("need 10 XP but only have 0 XP"), last(alex));
        assertEquals(0, run(alex.source(), "xpbottle 1-5"));
        assertTrue(last(alex).contains("is not an amount"), last(alex));
        alex.experience = Experience.fromTotal(50);
        platform.free = 0;
        assertEquals(0, run(alex.source(), "xpbottle 10"));
        assertTrue(last(alex).contains("inventory is full"), last(alex));
        assertEquals(50, alex.experience.total(), "nothing taken when the bottle cannot be given");
        assertThrows(CommandSyntaxException.class, () -> run(alex.source(), "xpbottle 10 Admin"), "members cannot mint");
    }

    @Test
    void operatorsAndTheConsoleMintForOthersWithRanges() throws Exception {
        NativeXpBottleCommands.random = (min, max) -> max;
        assertEquals(1, run(admin.source(), "xpbottle 10-40 Alex"));
        String give = lastGive();
        assertTrue(give.contains("\"allium:xp_voucher_amount\":40") && give.contains("\"allium:xp_voucher_signer\":\"Admin\""), give);
        assertTrue(last(admin).contains("Gave an XP bottle for 40 XP to Alex"), last(admin));
        assertTrue(last(alex).contains("received an XP bottle for 40 XP from Admin"), last(alex));
        assertEquals(1, run(platform.consoleSource(), "expbottle 7 Alex"));
        assertTrue(last(alex).contains("from Console"), last(alex));
    }

    @Test
    void redeemingAddsTheExperienceAndUsesOneBottle() {
        alex.experience = Experience.fromTotal(5);
        AtomicInteger used = new AtomicInteger();
        String components = "[minecraft:custom_data={PublicBukkitValues:{\"allium:xp_voucher_amount\":120,\"allium:xp_voucher_signer\":\"Alex\"}}]";
        assertTrue(NativeXpBottles.redeem(platform, alex.source(), alex, components, used::incrementAndGet));
        assertEquals(1, used.get());
        assertEquals(125, alex.experience.total());
        assertTrue(last(alex).contains("Redeemed 120 XP"), last(alex));
        String nbt = "{PublicBukkitValues:{\"allium:xp_voucher_amount\":30,\"allium:xp_voucher_signer\":\"Console\"},display:{}}";
        assertTrue(NativeXpBottles.redeem(platform, alex.source(), alex, nbt, used::incrementAndGet));
        assertEquals(155, alex.experience.total());
        assertFalse(NativeXpBottles.redeem(platform, alex.source(), alex, "", used::incrementAndGet), "a plain bottle is thrown");
        assertFalse(NativeXpBottles.redeem(platform, alex.source(), alex, "[minecraft:custom_name='x']", used::incrementAndGet));
        assertEquals(2, used.get());
    }

    @Test
    void aFullBarKeepsTheBottle() {
        alex.experience = Experience.fromTotal(Experience.MAX_POINTS);
        AtomicInteger used = new AtomicInteger();
        assertTrue(NativeXpBottles.redeem(platform, alex.source(), alex,
                "{PublicBukkitValues:{\"allium:xp_voucher_amount\":30}}", used::incrementAndGet));
        assertEquals(0, used.get());
        assertTrue(last(alex).contains("maximum"), last(alex));
    }

    @Test
    void formsCoverEveryGiveSyntax() {
        List<String> forms = NativeXpBottleCommands.forms(25, "Ste\"ve");
        assertEquals(3, forms.size(), forms.toString());
        assertTrue(forms.get(0).contains("minecraft:enchantment_glint_override=true") && forms.get(0).contains("\"Ste\\\"ve\""), forms.get(0));
        assertTrue(forms.get(2).startsWith("minecraft:experience_bottle{PublicBukkitValues:{") && forms.get(2).contains("HideFlags:1"), forms.get(2));
        for (String form : forms) assertEquals(Integer.valueOf(25), NativeXpBottles.amountIn(form), form);
        assertNull(NativeXpBottles.amountIn("[minecraft:lore=['25']]"));
    }
}
