package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeServerAccess;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** /lockdown and /maintenance on the shared Fabric/NeoForge command layer. */
class NativeAccessCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform);
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void operatorsOnlyAndBothLabels() {
        TestPlatform.Player member = platform.join("Member", false);
        for (String label : List.of("lockdown", "allium:lockdown", "maintenance", "allium:maintenance")) {
            assertNotNull(dispatcher.getRoot().getChild(label), label);
            assertFalse(dispatcher.getRoot().getChild(label).canUse(member.source()), label + " is for operators");
        }
    }

    @Test
    void lockdownTogglesAndRefusesJoiningPlayers() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player online = platform.join("Online", false);

        assertEquals(1, run(admin, "lockdown"));
        assertTrue(last(admin).contains("Lockdown is on") && last(admin).contains("allium.lockdown.bypass"), last(admin));
        assertNull(online.kickedFor, "lockdown leaves players online by default");
        String refused = NativeAccessCommands.refusal(folder, platform.config, UUID.randomUUID(), "Late", false);
        assertEquals("Server is on lockdown. Please try again later.", refused.replaceAll("§.", ""));
        assertNull(NativeAccessCommands.refusal(folder, platform.config, UUID.randomUUID(), "Op", true));

        assertEquals(1, run(admin, "lockdown"));
        assertTrue(last(admin).contains("Lockdown is off"), last(admin));
        assertNull(NativeAccessCommands.refusal(folder, platform.config, UUID.randomUUID(), "Late", false));
        assertEquals(0, run(admin, "lockdown off"));
        assertTrue(last(admin).contains("Lockdown is not on"), last(admin));

        assertEquals(1, run(admin, "lockdown Back after the event"));
        assertEquals("Back after the event",
                NativeAccessCommands.refusal(folder, platform.config, UUID.randomUUID(), "Late", false).replaceAll("§.", ""));
        assertEquals(0, run(admin, "lockdown off now"), "off takes no reason");
        assertTrue(last(admin).contains("/lockdown [on|off] [reason]"), last(admin));
    }

    @Test
    void maintenanceDisconnectsWhoCannotStayAndLastsARestart() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        TestPlatform.Player bob = platform.join("Bob", false);

        assertEquals(1, run(admin, "maintenance on Patching"));
        assertEquals("Patching", alex.kickedFor.replaceAll("§.", ""));
        assertNotNull(bob.kickedFor);
        assertNull(admin.kickedFor, "operators stay");
        assertTrue(admin.text().stream().anyMatch(line -> line.contains("Disconnected 2")), admin.text().toString());

        NativeServerAccess restarted = new NativeServerAccess(folder);
        assertEquals("Patching", restarted.active(NativeServerAccess.Mode.MAINTENANCE).reason);
        assertEquals("Admin", restarted.active(NativeServerAccess.Mode.MAINTENANCE).by);
    }

    @Test
    void notRegisteredWhereTheLoaderCannotRefuseJoins() {
        TestPlatform old = new TestPlatform(folder.resolve("old"));
        old.loginGate = false;
        CommandDispatcher<TestPlatform.Source> tree = new CommandDispatcher<>();
        old.dispatcher = tree;
        NativeCommands.register(tree, old);
        assertNull(tree.getRoot().getChild("allium:lockdown"));
        assertNull(tree.getRoot().getChild("maintenance"));
    }
}
