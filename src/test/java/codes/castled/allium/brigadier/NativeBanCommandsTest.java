package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.NativeBan;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.TeleportRequests;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** /ban, /tempban, /unban, /banlist, /ipban, /tempbanip and /unbanip on the shared Fabric/NeoForge command layer. */
class NativeBanCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        // Vanilla owns these names; Allium only adds its allium: forms there.
        for (String vanilla : List.of("ban", "banlist", "pardon")) {
            dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal(vanilla).executes(ctx -> 7));
        }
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
    void vanillaKeepsItsNamesAndAlliumAddsTheRest() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        assertEquals(7, run(admin, "ban"), "bare /ban stays vanilla's");
        for (String label : List.of("allium:ban", "allium:banlist", "allium:unban", "tempban", "unban", "ipban", "banip",
                "tempbanip", "unbanip", "pardonip")) {
            assertNotNull(dispatcher.getRoot().getChild(label), label);
            assertFalse(dispatcher.getRoot().getChild(label).canUse(platform.join("M" + label.length(), false).source()), label + " is for operators");
        }
    }

    @Test
    void banKicksTheOnlinePlayerAndUnbanLiftsIt() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);

        assertEquals(1, run(admin, "allium:ban Alex griefing spawn"));
        assertEquals(1, platform.banList.size());
        NativeBan ban = platform.banList.get(0);
        assertEquals("Alex", ban.target);
        assertTrue(ban.isPermanent());
        assertEquals("griefing spawn", ban.reason);
        assertEquals("Admin", ban.source);
        assertTrue(alex.kickedFor.contains("You are banned from this server.") && alex.kickedFor.contains("griefing spawn"), alex.kickedFor);
        assertTrue(last(admin).contains("Alex has been banned. Reason: griefing spawn"), admin.text().toString());

        assertEquals(1, run(admin, "unban alex"));
        assertTrue(platform.banList.isEmpty());
        assertEquals(0, run(admin, "unban alex"));
        assertTrue(last(admin).contains("alex is not banned"), admin.text().toString());
    }

    @Test
    void tempbanSetsTheExpiryAndRefusesABadDuration() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        UUID offline = UUID.randomUUID();
        new NativePlayerInfo(folder).recordPresence(offline, "Gone", null, System.currentTimeMillis());

        long before = System.currentTimeMillis();
        assertEquals(1, run(admin, "tempban Gone 2h"));
        NativeBan ban = platform.banList.get(0);
        assertTrue(ban.expiresAtMillis >= before + 7_200_000L && ban.expiresAtMillis <= System.currentTimeMillis() + 7_200_000L);
        assertEquals("Banned by staff.", ban.reason);
        assertTrue(last(admin).contains("Gone banned for 2h"), admin.text().toString());

        assertEquals(0, run(admin, "tempban Gone soon"));
        assertTrue(last(admin).contains("Use a duration such as"), admin.text().toString());
        assertEquals(0, run(admin, "tempban Nobody 1d"));
        assertTrue(last(admin).contains("Player Nobody not found"), admin.text().toString());
        assertEquals(0, run(admin, "allium:ban Admin"));
        assertTrue(last(admin).contains("can't ban yourself"), admin.text().toString());
    }

    @Test
    void ipBansTakeAPlayersAddressOrALiteralOne() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        TestPlatform.Player twin = platform.join("Twin", false);
        twin.address = alex.address;

        assertEquals(1, run(admin, "banip Alex alt farm"));
        assertEquals(alex.address, platform.banList.get(0).target);
        assertTrue(platform.banList.get(0).ip);
        assertNotNull(alex.kickedFor);
        assertNotNull(twin.kickedFor, "everyone on that address goes");

        assertEquals(1, run(admin, "tempbanip 203.0.113.9 30m"));
        assertEquals(2, platform.banList.size());

        assertEquals(2, run(admin, "allium:banlist"));
        List<String> text = admin.text();
        assertTrue(text.stream().anyMatch(l -> l.contains("Active bans (2):")), text.toString());
        assertTrue(text.stream().anyMatch(l -> l.equals("- IP 203.0.113.9 (30m, by Admin): Banned by staff.") || l.startsWith("- IP 203.0.113.9 (29m")), text.toString());

        assertEquals(1, run(admin, "pardonip 203.0.113.9"));
        assertEquals(1, run(admin, "unbanip " + alex.address));
        assertTrue(platform.banList.isEmpty());
    }

    @Test
    void anIpBanThatWouldLockOutTheSenderIsRefused() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        alex.address = admin.address;
        assertEquals(0, run(admin, "ipban Alex"));
        assertEquals(0, run(admin, "ipban " + admin.address));
        assertTrue(platform.banList.isEmpty());
        assertNull(alex.kickedFor);
        assertTrue(last(admin).contains("that ban would lock you out too"), admin.text().toString());
    }

    @Test
    void aLoaderWithoutBanListsSaysSo() throws Exception {
        platform.banList = null;
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Alex", false);
        assertEquals(0, run(admin, "tempban Alex 1d"));
        assertTrue(last(admin).contains("not available on this server's Minecraft version"), admin.text().toString());
    }

    @Test
    void addressesAreRecognised() {
        assertTrue(NativeBan.isAddress("192.168.0.1"));
        assertTrue(NativeBan.isAddress("2001:db8::1"));
        assertFalse(NativeBan.isAddress("Alex"));
        assertFalse(NativeBan.isAddress("300.1.1.1"));
    }
}
