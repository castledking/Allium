package codes.castled.allium.brigadier;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NativeGamemodeCommandsTest {
    @TempDir Path folder;
    private TestPlatform platform;
    private CommandDispatcher<TestPlatform.Source> dispatcher;
    private TestPlatform.Player admin;
    private TestPlatform.Player alex;

    @BeforeEach
    void setup() {
        platform = new TestPlatform(folder);
        register(false);
        admin = platform.join("Staff", true);
        alex = platform.join("Alex", false);
    }

    private void register(boolean gmTaken) {
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("gamemode")
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("creative").executes(ctx -> 42)));
        if (gmTaken) dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("gm").executes(ctx -> 13));
        NativeCommands.register(dispatcher, platform);
    }

    private List<String> complete(String input, TestPlatform.Source source) {
        return dispatcher.getCompletionSuggestions(dispatcher.parse(input, source)).join().getList()
                .stream().map(Suggestion::getText).toList();
    }

    @Test
    void modeShortFormsUseTheSameNotificationsAsShortcuts() throws Exception {
        assertEquals(1, dispatcher.execute("gm SPECTATOR", admin.source()));
        assertEquals("spectator", admin.gameMode);
        assertTrue(admin.lines.get(0).plain().contains("§fSpectator"));
        assertEquals(1, dispatcher.execute("allium:gamemode 1 Alex", admin.source()));
        assertEquals("creative", alex.gameMode);
        assertTrue(admin.text().get(1).contains("Set Alex's gamemode to Creative."));
        assertTrue(alex.text().get(0).contains("Gamemode set to Creative."));
        assertEquals(1, dispatcher.execute("allium:gm a Alex -s", admin.source()));
        assertEquals("adventure", alex.gameMode);
        assertEquals(1, alex.lines.size());
        assertEquals(1, dispatcher.execute("gm sp Alex", platform.consoleSource()));
        assertEquals("spectator", alex.gameMode);
        assertEquals(1, dispatcher.execute("gms Alex", admin.source()));
        assertEquals("survival", alex.gameMode);
    }

    @Test
    void completionsAndExecutionRequireAccessAndRespectVisibility() throws Exception {
        assertEquals(List.of("adventure", "creative", "spectator", "survival"), complete("gm ", admin.source()));
        assertEquals(List.of("spectator"), complete("allium:gamemode sp", admin.source()));
        assertEquals(List.of("Alex"), complete("allium:gm 3 a", admin.source()));
        assertEquals(List.of("-s"), complete("gm creative Alex ", admin.source()));
        assertEquals(List.of(), complete("gm invalid ", admin.source()));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("gm survival", alex.source()));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("allium:gamemode c Staff", alex.source()));
        assertEquals(1, dispatcher.execute("vanish", admin.source()));
        var helper = new TestPlatform.Source(alex, true);
        assertEquals(List.of("Alex"), complete("gm creative ", helper));
        assertEquals(0, dispatcher.execute("gm creative Staff", helper));
        assertEquals(0, dispatcher.execute("gmc Staff", helper));
        assertEquals("survival", admin.gameMode);
    }

    @Test
    void missingOrInvalidArgumentsShowUsageAndLeavePlayersAlone() throws Exception {
        assertEquals(0, dispatcher.execute("gm", admin.source()));
        assertTrue(admin.text().stream().anyMatch(line -> line.contains("Change your gamemode")));
        assertEquals(List.of("<mode>", "<mode> <player> [-s]"),
                NativeUsageCards.forms(dispatcher.getRoot().getChild("gm"), admin.source(), List.of()));
        assertEquals(0, dispatcher.execute("gm hardcore Alex", admin.source()));
        assertTrue(admin.text().stream().anyMatch(line -> line.contains("/gm <survival|creative|adventure|spectator>")));
        assertEquals(0, dispatcher.execute("gm 4", admin.source()));
        assertEquals(0, dispatcher.execute("gm adventure Missing", admin.source()));
        assertEquals(0, dispatcher.execute("gm spectator", platform.consoleSource()));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("gm 1 Alex -x", admin.source()));
        assertEquals("survival", alex.gameMode);
        assertEquals("survival", admin.gameMode);
    }

    @Test
    void vanillaAndThirdPartyLabelsSurviveConflictsAndDisablingTheWholeFamily() throws Exception {
        register(true);
        assertEquals(13, dispatcher.execute("gm", admin.source()));
        assertEquals(42, dispatcher.execute("gamemode creative", admin.source()));
        assertEquals(1, dispatcher.execute("allium:gm 2", admin.source()));
        var parsed = dispatcher.parse("allium:gamemode creative", admin.source());
        Files.writeString(folder.resolve("config.yml"), "disabled-commands: [gmsp]\n");
        assertEquals(1, dispatcher.execute("core reload", admin.source()));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute(parsed));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("allium:gm 0", admin.source()));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("gmc", admin.source()));
        assertEquals(42, dispatcher.execute("gamemode creative", admin.source()));
        register(false);
        assertNull(dispatcher.getRoot().getChild("gm"));
        assertNull(dispatcher.getRoot().getChild("allium:gamemode"));
        assertEquals(42, dispatcher.execute("gamemode creative", admin.source()));
    }
}
