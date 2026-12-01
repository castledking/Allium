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

/** Native /glow: colours, rainbow, off and spectator-only, for operators. */
class NativeGlowCommandsTest {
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
        NativeGlowCommands.register(dispatcher, platform, NativeCommands.onlinePlayers(platform, new NativeModeration.SessionState()));
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void glowTakesAColourRainbowOrOff() throws Exception {
        assertEquals(1, run(admin, "glow light_purple"));
        assertEquals("light_purple", platform.glows.get(admin));
        assertTrue(last(admin).contains("Glow set to light purple"), admin.text().toString());
        assertEquals(1, run(admin, "glow rainbow Alex"));
        assertEquals("rainbow", platform.glows.get(alex));
        assertTrue(last(admin).contains("Set Alex's glow to rainbow"), admin.text().toString());
        assertTrue(last(alex).contains("Glow set to rainbow"), alex.text().toString());
        assertEquals(0, run(admin, "glow teal"));
        assertTrue(last(admin).contains("Unknown glow colour teal"), admin.text().toString());
        assertEquals(1, run(admin, "glow off Alex"));
        assertNull(platform.glows.get(alex));
        assertTrue(last(alex).contains("Glow removed"), alex.text().toString());
        assertFalse(dispatcher.getRoot().getChild("glow").canUse(alex.source()), "/glow is for operators");
    }

    @Test
    void spectatorOnlyToggles() throws Exception {
        assertEquals(1, run(admin, "glow spectator"));
        assertTrue(platform.spectatorGlow.contains(admin));
        assertTrue(last(admin).contains("Spectator-only glow on"), admin.text().toString());
        assertEquals(1, run(admin, "glow spectator Alex"));
        assertTrue(last(admin).contains("Spectator-only glow on for Alex"), admin.text().toString());
        assertEquals(1, run(admin, "glow spectator"));
        assertTrue(last(admin).contains("Spectator-only glow off"), admin.text().toString());
        platform.fun = false;
        assertEquals(0, run(admin, "glow red"));
        assertTrue(last(admin).contains("not available on this server's Minecraft version"), admin.text().toString());
    }
}
