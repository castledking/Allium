package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeModeration;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /vanish levels: layered permissions, setlevel, and who may see whom. */
class NativeVanishLevelsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    NativeModeration.SessionState modState;
    TestPlatform.Player admin;
    TestPlatform.Player member;

    @BeforeEach
    void register() throws IOException {
        Files.createDirectories(folder.resolve("modules"));
        Files.writeString(folder.resolve("modules/moderation.yml"),
                "moderation:\n  vanish:\n    layered-permissions:\n      layered-see-and-use-permissions: true\n",
                StandardCharsets.UTF_8);
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        modState = new NativeModeration.SessionState();
        NativeModerationCommands.register(dispatcher, platform, modState, null,
                NativeCommands.onlinePlayers(platform, modState));
        admin = platform.join("Admin", true);
        member = platform.join("Alex", false);
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void levelsGateVisibilityAndSetLevelMovesThem() throws Exception {
        assertEquals(1, run(admin, "vanish"));
        assertEquals(100, modState.vanishLevel(platform.id(admin)), "an operator vanishes at the maximum level");
        assertTrue(NativeVanishLevels.canSeeVanished(platform, modState, admin.source(), admin));
        assertFalse(NativeVanishLevels.canSeeVanished(platform, modState, member.source(), admin),
                "a player with no see level does not see a level 100 vanish");

        assertEquals(1, run(admin, "vanish setlevel 3"));
        assertEquals(3, modState.vanishLevel(platform.id(admin)));
        assertTrue(last(admin).contains("set your vanish level to"), admin.text().toString());

        assertEquals(0, run(admin, "vanish setlevel 0"));
        assertEquals(3, modState.vanishLevel(platform.id(admin)), "an invalid level changes nothing");
        assertTrue(last(admin).contains("not a valid vanish level"), admin.text().toString());

        assertEquals(1, run(admin, "vanish off"));
        assertEquals(0, modState.vanishLevel(platform.id(admin)));

        assertEquals(1, run(admin, "vanish 7"));
        assertEquals(7, modState.vanishLevel(platform.id(admin)), "the numeric form vanishes at that level");
        assertFalse(dispatcher.getRoot().getChild("vanish").canUse(member.source()), "/vanish needs allium.vanish");
    }
}
