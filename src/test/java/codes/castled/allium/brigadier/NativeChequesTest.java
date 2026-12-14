package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeEconomyBackend;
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

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /cheque and redeeming the notes it writes. */
class NativeChequesTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin, alex;
    NativeEconomyBackend economy;
    BigDecimal start;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
        NativeChequeCommands.register(dispatcher, platform, NativeCommands.onlinePlayers(platform, new NativeModeration.SessionState()));
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
        platform.spawn = new codes.castled.allium.portable.Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0F, 0F);
        economy = platform.economyBackend(alex.source());
        start = economy.balance(UUID.randomUUID());
    }

    @AfterEach
    void restore() {
        NativeChequeCommands.random = (min, max) -> min == max ? min : java.util.concurrent.ThreadLocalRandom.current().nextLong(min, max + 1);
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

    /** The player's balance less what they started with. */
    private BigDecimal balance(TestPlatform.Player player) {
        return economy.balance(player.id).subtract(start);
    }

    @Test
    void writingANoteTakesTheMoneyAndRedeemingPaysItOnce() throws Exception {
        economy.addBalance(alex.id, "Alex", new BigDecimal("500"));
        assertEquals(1, run(alex.source(), "cheque 120.5"));
        assertEquals(0, new BigDecimal("379.5").compareTo(balance(alex)));
        String give = lastGive();
        assertTrue(give.startsWith("give Alex minecraft:paper["), give);
        assertTrue(give.contains("\"allium:cheque_amount_minor\":12050L") && give.contains("\"allium:cheque_signer\":\"Alex\""), give);
        assertTrue(last(alex).contains("Created a cheque for"), last(alex));

        AtomicInteger used = new AtomicInteger();
        assertTrue(NativeCheques.redeem(platform, alex.source(), alex, give, used::incrementAndGet));
        assertEquals(1, used.get());
        assertEquals(0, new BigDecimal("500").compareTo(balance(alex)));
        assertTrue(last(alex).contains("Redeemed a cheque for"), last(alex));

        assertTrue(NativeCheques.redeem(platform, alex.source(), alex, give, used::incrementAndGet), "a copy is still a note");
        assertEquals(1, used.get(), "a copy is not consumed");
        assertEquals(0, new BigDecimal("500").compareTo(balance(alex)), "a copy pays nothing");
        assertTrue(last(alex).contains("already been redeemed"), last(alex));
    }

    @Test
    void refusalsKeepTheMoney() throws Exception {
        economy.setBalance(alex.id, "Alex", new BigDecimal("50"));
        start = BigDecimal.ZERO;
        assertEquals(0, run(alex.source(), "cheque 80"));
        assertTrue(last(alex).contains("need"), last(alex));
        assertEquals(0, run(alex.source(), "cheque abc"));
        assertTrue(last(alex).contains("Invalid"), last(alex));
        assertEquals(0, run(alex.source(), "cheque -5"));
        platform.free = 0;
        assertEquals(0, run(alex.source(), "cheque 10"));
        assertTrue(last(alex).contains("inventory is full"), last(alex));
        platform.free = 5;
        platform.parses = command -> false;
        assertEquals(0, run(alex.source(), "cheque 10"));
        assertEquals(0, new BigDecimal("50").compareTo(balance(alex)), "refunded when the note cannot be given");
        assertEquals(0, run(alex.source(), "cheque 10 Admin"));
        assertTrue(last(alex).contains("permission"), last(alex));
    }

    @Test
    void operatorsAndTheConsoleMintNotesWithSignersAndRanges() throws Exception {
        NativeChequeCommands.random = (min, max) -> max;
        assertEquals(1, run(admin.source(), "cheque 10-40 Alex &6The Bank"));
        String give = lastGive();
        assertTrue(give.contains("\"allium:cheque_amount_minor\":4000L") && give.contains("\"allium:cheque_signer\":\"&6The Bank\""), give);
        assertTrue(give.contains("§6The Bank"), "the lore shows the signer's colours: " + give);
        assertTrue(last(admin).contains("Gave an admin cheque") && last(admin).contains("Alex"), last(admin));
        assertTrue(last(alex).contains("received a cheque"), last(alex));
        assertEquals(0, BigDecimal.ZERO.compareTo(balance(admin)), "admin notes cost nothing");

        assertEquals(1, run(platform.consoleSource(), "withdrawmoney Alex 7"));
        assertTrue(lastGive().contains("\"allium:cheque_signer\":\"Console\""), lastGive());
        AtomicInteger used = new AtomicInteger();
        assertTrue(NativeCheques.redeem(platform, alex.source(), alex, lastGive(), used::incrementAndGet));
        assertEquals(0, new BigDecimal("7").compareTo(balance(alex)));
    }

    @Test
    void unknownNotesAreRefusedAndPlainPaperIsLeftAlone() {
        AtomicInteger used = new AtomicInteger();
        String forged = "[minecraft:custom_data={PublicBukkitValues:{\"allium:cheque_id\":\"" + UUID.randomUUID()
                + "\",\"allium:cheque_amount_minor\":999999L}}]";
        assertTrue(NativeCheques.redeem(platform, alex.source(), alex, forged, used::incrementAndGet));
        assertTrue(last(alex).contains("not valid"), last(alex));
        assertEquals(0, BigDecimal.ZERO.compareTo(balance(alex)));
        assertFalse(NativeCheques.redeem(platform, alex.source(), alex, "", used::incrementAndGet));
        assertFalse(NativeCheques.redeem(platform, alex.source(), alex, "[minecraft:custom_name='x']", used::incrementAndGet));
        assertEquals(0, used.get());
    }

    @Test
    void formsCoverEveryGiveSyntax() {
        UUID id = UUID.randomUUID();
        List<String> forms = NativeChequeCommands.forms(id, new BigDecimal("12.34"), "Ste\"ve", "$12.34");
        assertEquals(3, forms.size(), forms.toString());
        assertTrue(forms.get(0).contains("minecraft:enchantment_glint_override=true") && forms.get(0).contains("\"Ste\\\"ve\""), forms.get(0));
        assertTrue(forms.get(2).startsWith("minecraft:paper{PublicBukkitValues:{") && forms.get(2).contains("HideFlags:1"), forms.get(2));
        for (String form : forms) assertEquals(id, NativeCheques.idIn(form), form);
        assertNull(NativeCheques.idIn("[minecraft:lore=['x']]"));
        assertNotNull(NativeChequeCommands.sample("1-2"));
        assertNull(NativeChequeCommands.sample("5-2"));
        assertNull(NativeChequeCommands.amount("0"));
    }
}
