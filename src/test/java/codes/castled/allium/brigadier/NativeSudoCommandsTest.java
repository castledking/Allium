package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeModeration;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Native /sudo: commands and c: chat as another player, for operators. */
class NativeSudoCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin;
    TestPlatform.Player alex;
    TestPlatform.Player bob;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeSudoCommands.register(dispatcher, platform, NativeCommands.onlinePlayers(platform, new NativeModeration.SessionState()));
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
        bob = platform.join("Bob", false);
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void sudoRunsCommandsAndChatAsThePlayer() throws Exception {
        assertEquals(1, run(admin, "sudo Alex /spawn now"));
        assertEquals(1, run(admin, "esudo Alex c:hello there"));
        assertEquals(List.of("Alex: /spawn now", "Alex: hello there"), platform.sudoed);
        assertTrue(last(admin).contains("Forcing Alex to say: hello there"), admin.text().toString());
        assertEquals(0, run(admin, "sudo Admin spawn"));
        assertTrue(last(admin).contains("You can't sudo yourself"), admin.text().toString());
        assertEquals(0, run(admin, "sudo Alex c:"));
        assertTrue(last(admin).contains("Usage"), admin.text().toString());
        assertFalse(dispatcher.getRoot().getChild("sudo").canUse(alex.source()), "/sudo is for operators");
    }

    @Test
    void starSudoesEveryoneButTheSender() throws Exception {
        assertEquals(2, run(admin, "sudo * c:hi"));
        assertEquals(List.of("Alex: hi", "Bob: hi"), platform.sudoed);
        assertTrue(last(admin).contains("Forcing Alex, Bob to say: hi"), admin.text().toString());
        platform.sudoed.clear();
        assertEquals(3, dispatcher.execute("sudo * spawn", platform.consoleSource()), "from the console, everyone online");
        assertEquals(List.of("Admin: /spawn", "Alex: /spawn", "Bob: /spawn"), platform.sudoed);
    }
}
