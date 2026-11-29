package codes.castled.allium.portable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NativeMessagesTest {
    @TempDir
    Path folder;

    @Test
    void stubFilesFromAJarWithoutDefaultsAreReplacedButEditedFilesAreKept() throws Exception {
        Files.createDirectories(folder.resolve("lang"));
        Files.write(folder.resolve("config.yml"), "# Allium Configuration\nsettings:\n  locale: en_US\n".getBytes(StandardCharsets.UTF_8));
        Files.write(folder.resolve("lang/en_US.yml"),
                "prefix: '&8[&dAllium&8]&r'\ncore:\n  reload-success: '{prefix} &aConfiguration reloaded.'\n".getBytes(StandardCharsets.UTF_8));
        Files.write(folder.resolve("lang/es_ES.yml"), "prefix: 'mine'\n".getBytes(StandardCharsets.UTF_8));

        NativeConfig config = new NativeConfig(folder);

        assertTrue(Files.size(folder.resolve("config.yml")) > 10_000, "the bundled config.yml replaced the stub");
        assertTrue(config.langRaw().contains("rtp.portal.wait"), "the bundled lang replaced the stub");
        assertEquals("prefix: 'mine'\n", new String(Files.readAllBytes(folder.resolve("lang/es_ES.yml")), StandardCharsets.UTF_8));
    }

    @Test
    void listEntriesGiveTextAndSoundWithConfigDefaultsAndValuesStayUncoloured() throws Exception {
        Files.createDirectories(folder.resolve("lang"));
        Files.write(folder.resolve("config.yml"), Arrays.asList(
                "sounds:", "  defaults:", "    volume: 0.8", "    pitch: 1.0", "  messages:", "    fallback-volume: 0.5"),
                StandardCharsets.UTF_8);
        Files.write(folder.resolve("lang/en_US.yml"), Arrays.asList(
                "prefix: '&8[&dA&8]&r'",
                "greet:",
                "  - \"{prefix} &aHi &f{player}&a.\"",
                "  - \"[sound] entity.player.levelup 1.5\"",
                "quiet:",
                "  - \"{prefix} &7Shh.\"",
                "  - \"[sound] none\""), StandardCharsets.UTF_8);
        NativeConfig config = new NativeConfig(folder);

        NativeConfig.Message greet = config.message("greet", "fallback", "{player}", "&cRed");
        assertEquals("§8[§dA§8]§r §aHi §f&cRed§a.", greet.text, "a typed & stays text");
        assertEquals("minecraft:entity.player.levelup", greet.sound);
        assertEquals(1.5F, greet.pitch, 1e-6);
        assertEquals(0.4F, greet.volume, 1e-6); // 0.8 default volume x 0.5 fallback-volume

        assertNull(config.message("quiet", "x").sound);
        NativeConfig.Message missing = config.message("nope", "{prefix} &cFallback {n}", "{n}", "1");
        assertEquals("§8[§dA§8]§r §cFallback 1", missing.text);
        assertNull(missing.sound);
    }

    @Test
    void homesKeepTheirPlainWordingWhileNamingLangKeys() {
        List<String> plain = new ArrayList<String>();
        List<String> keys = new ArrayList<String>();
        Homes homes = new Homes(folder.resolve("homes"), UUID.randomUUID(), 1,
                () -> new Homes.Position("minecraft:overworld", 0, 64, 0, 0, 0), destination -> true);
        assertEquals(1, homes.execute(Homes.Action.SET, "base", plain::add));
        assertEquals(0, homes.execute(Homes.Action.SET, "other", plain::add));
        assertEquals(1, homes.execute(Homes.Action.VISIT, "base", (key, text, placeholders) -> keys.add(key)));
        assertEquals(1, homes.execute(Homes.Action.LIST, null, (key, text, placeholders) -> keys.add(key)));
        assertEquals(Arrays.asList("Home 'base' set.", "You have reached your home limit (1)."), plain);
        assertEquals(Arrays.asList("teleport.success", "home.list"), keys);
    }
}
