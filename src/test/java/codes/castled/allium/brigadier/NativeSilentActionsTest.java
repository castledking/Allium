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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native -s and verbose-receive-messages on the player actions, /glow and /smite. */
class NativeSilentActionsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin;
    TestPlatform.Player alex;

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
    }

    private int run(TestPlatform.Source source, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, source);
    }

    private void verbose() throws Exception {
        Path config = folder.resolve("config.yml");
        Files.writeString(config, Files.readString(config).replace("verbose-receive-messages: false", "verbose-receive-messages: true"));
        platform.config.reload();
    }

    @Test
    void theTargetIsToldWithoutAName() throws Exception {
        assertEquals(1, run(admin.source(), "feed Alex"));
        assertEquals(List.of("[Allium] You have been fed."), strip(alex.text()));
    }

    @Test
    void verboseNamesTheStaffMemberOrTheConsole() throws Exception {
        verbose();
        assertEquals(1, run(admin.source(), "feed Alex"));
        assertTrue(alex.text().get(0).contains("You have been fed by Admin"), alex.text().toString());
        assertEquals(1, run(platform.consoleSource(), "heal Alex"));
        assertTrue(alex.text().get(1).contains("You have been healed by Console"), alex.text().toString());
        assertEquals(1, run(admin.source(), "glow red Alex"));
        assertTrue(alex.text().get(2).contains("by Admin"), alex.text().toString());
    }

    @Test
    void gamemodeTitlesAreForMessagesOnlyAndRespectTheConfiguredHighlight() throws Exception {
        assertEquals(1, run(admin.source(), "gmsp"));
        assertEquals("spectator", admin.gameMode);
        assertTrue(admin.lines.get(0).plain().contains("§fSpectator"), admin.text().toString());
        verbose();
        assertEquals(1, run(admin.source(), "gmc Alex"));
        assertEquals("creative", alex.gameMode);
        assertTrue(admin.text().get(1).contains("Set Alex's gamemode to Creative."));
        assertTrue(alex.text().get(0).contains("Gamemode set to Creative by Admin."));

        Files.writeString(folder.resolve("lang/en_US.yml"), """
                colors:
                  highlight: '&b'
                player:
                  gamemode-self: "&7Now {highlight}{mode}"
                """);
        platform.config.reload();
        assertEquals(1, run(admin.source(), "gma"));
        assertEquals("§7Now §bAdventure", admin.lines.get(2).plain());
    }

    @Test
    void silentTellsTheTargetNothing() throws Exception {
        verbose();
        assertEquals(1, run(admin.source(), "feed Alex -s"));
        assertEquals(1, run(admin.source(), "gmc Alex -s"));
        assertEquals(1, run(admin.source(), "glow red Alex -s"));
        assertEquals(1, run(admin.source(), "smite Alex -s"));
        assertEquals(1, run(admin.source(), "burn Alex 15 -s"));
        assertEquals(15, alex.fireSeconds);
        assertEquals(1, run(admin.source(), "freeze Alex -s"));
        assertEquals(List.of(), alex.text());
        assertTrue(admin.text().stream().anyMatch(line -> line.contains("Fed Alex")), admin.text().toString());
        assertEquals("red", platform.glows.get(alex));
    }

    @Test
    void anvilRunsOnTheNamedPlayerAndSilentSuppressesBothSuccessMessages() throws Exception {
        verbose();
        assertThrows(CommandSyntaxException.class, () -> run(alex.source(), "anvil Admin"));
        assertEquals(1, run(admin.source(), "anvil Alex -s"));
        assertEquals("anvil:Alex", alex.openMenu);
        assertEquals(List.of(), alex.text());
        assertEquals(List.of(), admin.text());
        assertEquals(1, run(admin.source(), "anvil Alex"));
        assertEquals(List.of("[Allium] Admin opened an anvil for you."), alex.text());
        assertEquals(List.of("[Allium] Opened an anvil for Alex."), admin.text());
    }

    @Test
    void burnAndFreezeUseNamedNoticesAndTheirUsageIncludesTheFlag() throws Exception {
        verbose();
        assertEquals(1, run(admin.source(), "burn Alex"));
        assertEquals(10, alex.fireSeconds);
        assertEquals(1, run(admin.source(), "freeze Alex"));
        assertEquals(1, run(admin.source(), "freeze Alex"));
        assertEquals(List.of("[Allium] Admin set you on fire for 10s.",
                "[Allium] Admin froze you. Do not log out.", "[Allium] Admin unfroze you."), strip(alex.text()));
        assertEquals(List.of("<player> [-s]", "<player> <seconds> [-s]"),
                NativeUsageCards.forms(dispatcher.getRoot().getChild("burn"), admin.source(), List.of()));
    }

    @Test
    void theFlagIsOnlyThereForStaffWhoMayUseIt() throws Exception {
        assertTrue(platform.isGamemaster(admin.source()));
        assertTrue(dispatcher.getRoot().getChild("feed").getChild("player").getChild("-s").canUse(admin.source()));
        TestPlatform.Source helper = new TestPlatform.Source(alex, false);
        assertFalse(dispatcher.getRoot().getChild("feed").getChild("player").getChild("-s").canUse(helper));
        assertThrows(CommandSyntaxException.class, () -> run(platform.consoleSource(), "feed Alex -x"));
    }

    private static List<String> strip(List<String> lines) {
        return lines.stream().map(line -> line.replaceAll("§.", "")).toList();
    }
}
