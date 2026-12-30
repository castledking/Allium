package codes.castled.allium.brigadier;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NativePingCommandsTest {
    @TempDir Path folder;
    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player member, admin;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform);
        member = platform.join("Alex", false);
        member.ping = 43;
        admin = platform.join("Staff", true);
        admin.ping = -1;
    }

    @Test
    void allAliasesUseSelfAndOtherMessagesAndOnlyAnswerTheSender() throws Exception {
        var tree = NativeCommandTree.of(dispatcher);
        assertEquals(Boolean.TRUE, tree.defaultOf("allium.ping"));
        for (String label : List.of("ping", "pong", "allium:ping", "allium:pong")) {
            assertEquals("ping", tree.canonicalOf(label));
            assertEquals(1, dispatcher.execute(label, member.source()));
            assertEquals(1, dispatcher.execute(label + " alex", admin.source()));
        }
        assertEquals(4, member.lines.size());
        assertTrue(member.text().stream().allMatch(line -> line.contains("Your ping: 43ms.")));
        assertTrue(admin.text().stream().allMatch(line -> line.contains("Alex's ping: 43ms.")));
        assertEquals(1, dispatcher.execute("pong Staff", admin.source()));
        assertTrue(admin.text().get(4).contains("Your ping: 0ms."));
        assertEquals(0, dispatcher.execute("pong", platform.consoleSource()));
        assertTrue(platform.console.get(0).contains("/ping <player>"));
        assertEquals(1, dispatcher.execute("ping Alex", platform.consoleSource()));
        assertTrue(platform.console.get(1).contains("Alex's ping: 43ms."));
    }

    @Test
    void targetLookupAndSuggestionsRequirePermissionAndRespectVanish() throws Exception {
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("pong Staff", member.source()));
        assertEquals(List.of(), complete("pong ", member.source()));
        assertEquals(List.of("Alex"), complete("pong a", admin.source()));
        assertEquals(1, dispatcher.execute("vanish", admin.source()));
        // The command source may inspect other players, but the viewer has no vanish visibility.
        var helper = new TestPlatform.Source(member, true);
        assertEquals(List.of("Alex"), complete("allium:pong ", helper));
        assertEquals(0, dispatcher.execute("pong Staff", helper));
        assertTrue(member.text().get(0).contains("not found"));
    }

    @Test
    void reloadUsesConfiguredHighlightsForBothKeys() throws Exception {
        Files.writeString(folder.resolve("lang/en_US.yml"), """
                utility:
                  ping-self:
                    - "&aMine &f{ping}ms"
                  ping-other:
                    - "&f{player} &7has &f{ping}ms"
                """);
        platform.config.reload();
        assertEquals(1, dispatcher.execute("pong", member.source()));
        assertEquals("§aMine §f43ms", member.lines.get(0).plain());
        assertEquals(1, dispatcher.execute("allium:ping Alex", admin.source()));
        assertEquals("§fAlex §7has §f43ms", admin.lines.get(0).plain());
    }

    private List<String> complete(String command, TestPlatform.Source source) {
        return dispatcher.getCompletionSuggestions(dispatcher.parse(command, source)).join().getList()
                .stream().map(Suggestion::getText).toList();
    }
}
