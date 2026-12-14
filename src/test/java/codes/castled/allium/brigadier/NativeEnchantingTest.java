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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /allium:enchant. */
class NativeEnchantingTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin, alex;

    private void start() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
        admin = platform.join("Admin", true);
        alex = platform.join("Alex", false);
        for (TestPlatform.Player player : Arrays.asList(admin, alex)) {
            player.heldName = "Diamond Sword";
            player.heldId = "minecraft:diamond_sword";
        }
    }

    private int run(TestPlatform.Source source, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, source);
    }

    private static String last(TestPlatform.Player player) {
        return player.text().get(player.text().size() - 1);
    }

    @Test
    void appliesCapsAndRemoves() throws Exception {
        start();
        assertEquals(1, run(admin.source(), "allium:enchant sharpness 3"));
        assertEquals(Integer.valueOf(3), admin.enchants.get("minecraft:sharpness"));
        assertTrue(last(admin).contains("Applied Sharpness 3") && last(admin).contains("Admin's Diamond Sword"), last(admin));
        assertEquals(1, run(admin.source(), "allium:enchant minecraft:unbreaking 10"));
        assertEquals(Integer.valueOf(3), admin.enchants.get("minecraft:unbreaking"));
        String said = String.join("\n", admin.text());
        assertTrue(said.contains("exceeds maximum level. Limiting to 3") && said.contains("Applied Unbreaking 3"), said);
        assertEquals(1, run(admin.source(), "allium:enchant sharpness 0"));
        assertNull(admin.enchants.get("minecraft:sharpness"));
        assertTrue(last(admin).contains("Removed Sharpness from Admin's Diamond Sword"), last(admin));
    }

    @Test
    void readsOldNamesAndRefusesWhatTheGameWould() throws Exception {
        start();
        assertEquals(1, run(admin.source(), "allium:enchant damage_all 2"));
        assertEquals(Integer.valueOf(2), admin.enchants.get("minecraft:sharpness"), "Bukkit's old name");
        assertEquals(1, run(admin.source(), "allium:enchant sweeping 1"));
        assertEquals(Integer.valueOf(1), admin.enchants.get("minecraft:sweeping_edge"), "1.20.4's sweeping");
        assertEquals(0, run(admin.source(), "allium:enchant smite 1"));
        assertTrue(last(admin).contains("cannot be combined with Sharpness"), last(admin));
        assertEquals(0, run(admin.source(), "allium:enchant aqua_affinity 1"));
        assertTrue(last(admin).contains("can't be applied to Diamond Sword"), last(admin));
        assertEquals(0, run(admin.source(), "allium:enchant notreal 1"));
        assertTrue(last(admin).contains("Unknown enchantment notreal"), last(admin));
        assertEquals(0, run(admin.source(), "allium:enchant sharpness 256"));
        assertTrue(last(admin).contains("Usage"), last(admin));
        admin.heldName = null;
        assertEquals(0, run(admin.source(), "allium:enchant sharpness 1"));
        assertTrue(last(admin).contains("Hold an item"), last(admin));
    }

    @Test
    void othersNeedThePermissionAndEitherOrderWorks() throws Exception {
        start();
        assertEquals(1, run(admin.source(), "allium:enchant sharpness 4 Alex"));
        assertEquals(Integer.valueOf(4), alex.enchants.get("minecraft:sharpness"));
        assertTrue(last(admin).contains("Alex's Diamond Sword"), last(admin));
        assertEquals(1, run(platform.consoleSource(), "allium:enchant Alex unbreaking 2"));
        assertEquals(Integer.valueOf(2), alex.enchants.get("minecraft:unbreaking"), "Essentials' player-first order");
        assertEquals(0, run(platform.consoleSource(), "allium:enchant sharpness 1"));
        assertThrows(CommandSyntaxException.class, () -> run(alex.source(), "allium:enchant sharpness 1"), "members lack it");
    }

    @Test
    void unsafeNeedsTheSettingAndThePermission() throws Exception {
        Files.write(folder.resolve("config.yml"), "allow-unsafe-enchants: true\n".getBytes());
        start();
        assertEquals(1, run(admin.source(), "allium:enchant sharpness 10"));
        assertEquals(Integer.valueOf(10), admin.enchants.get("minecraft:sharpness"));
        assertEquals(1, run(admin.source(), "allium:enchant smite 2"), "clashes allowed when unsafe");
        assertEquals(1, run(admin.source(), "allium:enchant aqua_affinity 1"));
    }

    @Test
    void unsupportedLoadersSaySo() throws Exception {
        start();
        platform.enchantMax.clear();
        assertEquals(0, run(admin.source(), "allium:enchant sharpness 1"));
        assertTrue(last(admin).contains("not supported"), last(admin));
        assertEquals("Fire Aspect", NativeEnchanting.title("minecraft:fire_aspect"));
        assertNull(NativeEnchanting.resolve(Arrays.asList("minecraft:sharpness"), "other:sharpness"));
    }
}
