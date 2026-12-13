package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeModeration;
import com.mojang.brigadier.CommandDispatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** /actionbarmsg on the shared Fabric/NeoForge command layer. */
class NativeActionBarCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    final NativeModeration.SessionState modState = new NativeModeration.SessionState();
    final AtomicLong now = new AtomicLong(1_000_000L);
    NativeActionBarCommands.State state;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform);
        state = new NativeActionBarCommands.State(now::get);
    }

    private int run(TestPlatform.Source source, String arguments) {
        return NativeActionBarCommands.run(platform, modState, state, source, arguments);
    }

    private List<String> bars(TestPlatform.Player player) {
        return platform.actionBars.getOrDefault(player, List.of());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    private void tickAt(long offset) {
        now.set(1_000_000L + offset);
        NativeActionBarCommands.tick(platform, platform.consoleSource(), state);
    }

    @Test
    void operatorsOnlyWithItsAliases() {
        TestPlatform.Player member = platform.join("Member", false);
        for (String label : List.of("actionbarmsg", "abm", "actionbarmessage", "allium:actionbarmsg", "allium:abm")) {
            assertNotNull(dispatcher.getRoot().getChild(label), label);
            assertFalse(dispatcher.getRoot().getChild(label).canUse(member.source()), label + " is for operators");
        }

        TestPlatform plain = new TestPlatform(folder);
        plain.timedActionBar = false;
        CommandDispatcher<TestPlatform.Source> other = new CommandDispatcher<>();
        plain.dispatcher = other;
        NativeCommands.register(other, plain);
        assertNull(other.getRoot().getChild("actionbarmsg"), "a loader that cannot keep it up does not offer it");
    }

    @Test
    void showsOnceWithPlaceholdersForEachPlayer() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        platform.placeholders = "Text Placeholder API";

        assertEquals(1, dispatcher.execute("abm Alex &cHello %player:name%", admin.source()));
        assertEquals(List.of("Hello Alex"), bars(alex));
        assertEquals("[Allium] Showing that in the action bar of Alex.", last(admin));

        assertEquals(1, run(admin.source(), "Alex Hi"));
        tickAt(2_500);
        tickAt(10_000);
        assertEquals(List.of("Hello Alex", "Hi"), bars(alex), "without -t it is sent once, for the game's own few seconds");
    }

    @Test
    void timedMessagesAreSentAgainAndEndOnTime() {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);

        assertEquals(1, run(admin.source(), "Alex -t:5 Event soon"));
        assertTrue(last(admin).endsWith("Showing that in the action bar of Alex for 5s."), last(admin));
        tickAt(1_000);
        assertEquals(1, bars(alex).size());
        tickAt(2_000);
        tickAt(4_000);
        assertEquals(List.of("Event soon", "Event soon", "Event soon"), bars(alex));
        tickAt(5_000);
        assertEquals("", bars(alex).get(bars(alex).size() - 1), "it is taken away when its time is up");
        tickAt(9_000);
        assertEquals(4, bars(alex).size());
    }

    @Test
    void everyoneIncludesJoinersUntilCleared() {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);

        assertEquals(2, run(platform.consoleSource(), "all -t:1m Event in the arena"));
        assertTrue(platform.console.get(platform.console.size() - 1).replaceAll("§.", "").contains("action bar of everyone for 1m"));
        assertEquals(List.of("Event in the arena"), bars(admin));

        TestPlatform.Player late = platform.join("Late", false);
        NativeActionBarCommands.joined(platform, late, state);
        assertEquals(List.of("Event in the arena"), bars(late));

        assertEquals(3, run(platform.consoleSource(), "@a -clear"));
        assertEquals("", bars(alex).get(bars(alex).size() - 1));
        assertTrue(platform.console.get(platform.console.size() - 1).replaceAll("§.", "").contains("Cleared the action bar message of everyone."));
        TestPlatform.Player later = platform.join("Later", false);
        NativeActionBarCommands.joined(platform, later, state);
        assertTrue(bars(later).isEmpty());
        tickAt(10_000);
        assertEquals(2, bars(alex).size(), "a cleared message is not sent again");
    }

    @Test
    void targetsAndArgumentsAreChecked() {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        TestPlatform.Player bob = platform.join("Bob", false);

        assertEquals(2, run(admin.source(), "Alex,Bob Hi"));
        assertEquals("[Allium] Showing that in the action bar of 2 players.", last(admin));
        assertEquals(1, run(admin.source(), "@s Me"));
        assertEquals(List.of("Me"), bars(admin));
        assertEquals(1, run(admin.source(), "@r Lucky"));

        assertEquals(0, run(admin.source(), "Alex"));
        assertTrue(last(admin).contains("/actionbarmsg <player|all|@a|@r|@s>"), last(admin));
        assertEquals(0, run(admin.source(), "Alex -t:2d Too long"));
        assertEquals(0, run(admin.source(), "@e Hi"));
        assertEquals(0, run(admin.source(), "Ghost Hi"));
        assertEquals("[Allium] Player Ghost not found.", last(admin));
        assertEquals(0, run(admin.source(), "Ghost,Phantom Hi"));
        assertEquals("[Allium] No online player matches that.", last(admin));
        assertEquals(0, run(platform.consoleSource(), "@s Hi"), "the console has no action bar");

        modState.toggleVanish(bob.id);
        assertEquals(0, run(alex.source(), "Bob Hi"), "a vanished player is not found by those who cannot see them");
        assertEquals(1, run(admin.source(), "Bob Hi"));

        assertEquals("Hi", NativeActionBarCommands.template("&cH&#ff00ffi", false));
        assertEquals("&cHi", NativeActionBarCommands.template("&cHi", true));
        assertEquals(10_000L, NativeActionBarCommands.duration("10"));
        assertEquals(90_000L, NativeActionBarCommands.duration("1m30s"));
        assertEquals(0L, NativeActionBarCommands.duration("0"));
    }
}
