package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.Homes;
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

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** /smite, /explode, /antioch, /nuke, /fireball, /skull, /rename and /lore on the shared Fabric/NeoForge layer. */
class NativeFunItemCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), new NativeModeration.SessionState(), new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void smiteStrikesTheBlockInSightOrAPlayer() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        assertEquals(0, run(admin, "smite"));
        assertTrue(last(admin).contains("No block in sight to smite"), admin.text().toString());
        platform.looking.put(admin, new int[]{4, 63, -2});
        assertEquals(1, run(admin, "lightning"));
        assertEquals(List.of("minecraft:overworld 4.5 64.0 -1.5"), platform.lightnings);
        assertTrue(last(admin).contains("Struck lightning at 4, 64, -2"), admin.text().toString());
        assertEquals(1, run(admin, "smite Alex"));
        assertTrue(last(alex).contains("You were struck by lightning"), alex.text().toString());
        assertTrue(last(admin).contains("Struck Alex with lightning"), admin.text().toString());
        assertFalse(dispatcher.getRoot().getChild("smite").canUse(alex.source()), "/smite is for operators");
    }

    @Test
    void explodeTakesAPlayerAndAPowerWithinBounds() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        assertEquals(1, run(admin, "explode"));
        assertTrue(last(admin).contains("Exploding with power 2"), admin.text().toString());
        assertEquals(1, run(admin, "explode 7"));
        assertEquals(1, run(admin, "explode Alex 4"));
        assertTrue(last(admin).contains("Exploding Alex with power 4"), admin.text().toString());
        assertEquals(List.of("minecraft:overworld 0.5 65.0 0.5 2.0", "minecraft:overworld 0.5 65.0 0.5 7.0",
                "minecraft:overworld 0.5 65.0 0.5 4.0"), platform.explosions);
        assertEquals(0, run(admin, "explode Alex 11"));
        assertTrue(last(admin).contains("Power must be a whole number from 1 to 10"), admin.text().toString());
        assertEquals(3, platform.explosions.size());
    }

    @Test
    void antiochAndNukeLightHarmlessTnt() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        alex.position = new Homes.Position("minecraft:overworld", 100.5, 70, 200.5, 0F, 0F);
        assertEquals(0, run(admin, "antioch"));
        platform.looking.put(admin, new int[]{1, 63, 1});
        assertEquals(1, run(admin, "grenade"));
        assertEquals(List.of("minecraft:overworld 1.5 64.5 1.5 80"), platform.tnt);

        platform.tnt.clear();
        assertEquals(1, run(admin, "nuke Alex"));
        assertEquals(25, platform.tnt.size(), "a five by five grid");
        assertTrue(platform.tnt.contains("minecraft:overworld 90.5 134.0 190.5 80"), platform.tnt.toString());
        assertTrue(platform.tnt.contains("minecraft:overworld 110.5 134.0 210.5 80"), platform.tnt.toString());
        assertTrue(last(alex).contains("May death rain upon them"), alex.text().toString());
        assertTrue(last(admin).contains("Nuked Alex"), admin.text().toString());

        platform.fun = false;
        assertEquals(0, run(admin, "nuke"));
        assertTrue(last(admin).contains("not available on this server's Minecraft version"), admin.text().toString());
    }

    @Test
    void fireballSummonsTheProjectileAlongTheLook() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        assertEquals(1, run(admin, "fireball"));
        assertTrue(platform.ran.get(0).contains("summon minecraft:fireball "), platform.ran.toString());
        assertTrue(platform.ran.get(0).contains("Motion:[0.0000d,0.0000d,2.0000d]"), "yaw 0 looks south: " + platform.ran.get(0));
        assertEquals(1, run(admin, "fireball snowball 1 ride"));
        assertTrue(platform.ran.stream().anyMatch(c -> c.contains("summon minecraft:snowball ")), platform.ran.toString());
        assertTrue(platform.ran.stream().anyMatch(c -> c.contains("ride Admin mount @e[tag=allium_fireball_")), platform.ran.toString());
        assertEquals(0, run(admin, "fireball dragonfly"));
        assertTrue(last(admin).contains("Unknown projectile dragonfly"), admin.text().toString());
        assertEquals(0, run(admin, "fireball arrow 9"));
        assertTrue(last(admin).contains("Speed must be a number from 0 to 8.0"), admin.text().toString());
    }

    @Test
    void projectileNbtCarriesTheOwnerAndBothAccelerationForms() {
        UUID owner = new UUID(0x0000000100000002L, 0x0000000300000004L);
        String nbt = NativeFunCommands.projectileNbt(NativeFunCommands.direction(90F, 0F), 1.0D, owner, "t");
        assertTrue(nbt.contains("Motion:[-1.0000d,"), nbt);
        assertTrue(nbt.contains("power:[") && nbt.contains("acceleration_power:0.1d"), nbt);
        assertTrue(nbt.contains("Owner:[I;1,2,3,4]"), nbt);
        assertTrue(nbt.contains("Tags:[\"t\"]"), nbt);
    }

    @Test
    void skullGivesAHeadThroughGive() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Alex", false);
        assertEquals(1, run(admin, "skull"));
        assertTrue(platform.ran.get(0).endsWith("give Admin minecraft:player_head[minecraft:profile=\"Admin\"] 1"), platform.ran.toString());
        assertEquals(1, run(admin, "head Notch Alex"));
        assertTrue(platform.ran.get(1).endsWith("give Alex minecraft:player_head[minecraft:profile=\"Notch\"] 1"), platform.ran.toString());
        assertTrue(last(admin).contains("Gave Notch's head to Alex"), admin.text().toString());
        assertEquals(0, run(admin, "skull bad-name"));
        assertTrue(last(admin).contains("Invalid skull owner bad-name"), admin.text().toString());
    }

    @Test
    void skullChangesAHeadInTheMainHandWithoutSpawningOne() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        admin.heldId = "minecraft:player_head";
        assertEquals(1, run(admin, "skull Notch"));
        assertEquals("Notch", admin.heldSkullOwner);
        assertEquals(1, run(admin, "head Admin"));
        assertEquals("Admin", admin.heldSkullOwner);
        assertTrue(platform.ran.isEmpty());
    }

    @Test
    void renameSetsAndClearsTheCustomName() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        assertEquals(0, run(admin, "rename Shiny"));
        assertTrue(last(admin).contains("Hold an item in your main hand"), admin.text().toString());
        admin.heldName = "Diamond Sword";
        assertEquals(1, run(admin, "rename &cShiny blade"));
        assertEquals("§cShiny blade", admin.customName);
        assertTrue(last(admin).contains("Renamed Diamond Sword to Shiny blade"), admin.text().toString());
        assertEquals(0, run(admin, "rename " + "x".repeat(65)));
        assertTrue(last(admin).contains("at most 64 characters"), admin.text().toString());
        assertEquals(1, run(admin, "itemname clear"));
        assertNull(admin.customName);
        assertTrue(last(admin).contains("it is a Diamond Sword again"), admin.text().toString());
        assertEquals(0, run(admin, "rename clear"));
        assertTrue(last(admin).contains("has no custom name"), admin.text().toString());
        platform.itemText = false;
        assertEquals(0, run(admin, "rename Shiny"));
        assertTrue(last(admin).contains("not available on this server's Minecraft version"), admin.text().toString());
    }

    @Test
    void loreEditsLinesAndCopiesThemBetweenItems() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        admin.heldName = "Stick";
        assertEquals(1, run(admin, "lore add &7One"));
        assertEquals(1, run(admin, "lore add Three"));
        assertEquals(1, run(admin, "lore insert 2 Two"));
        assertEquals(List.of("§7One", "Two", "Three"), admin.lore);
        assertTrue(last(admin).contains("Inserted lore line 2 into your Stick"), admin.text().toString());
        assertEquals(1, run(admin, "lore set 3 3"));
        assertEquals(0, run(admin, "lore remove 4"));
        assertTrue(last(admin).contains("There is no lore line 4; the item has 3"), admin.text().toString());
        assertEquals(1, run(admin, "ilore remove 1"));
        assertEquals(List.of("Two", "3"), admin.lore);
        assertEquals(1, run(admin, "lore copy"));
        assertEquals(1, run(admin, "lore clear"));
        assertTrue(admin.lore.isEmpty());
        assertEquals(0, run(admin, "lore clear"));
        assertTrue(last(admin).contains("Your Stick has no lore"), admin.text().toString());
        admin.heldName = "Bone";
        assertEquals(1, run(admin, "lore paste"));
        assertEquals(List.of("Two", "3"), admin.lore);
        assertTrue(last(admin).contains("Pasted 2 lore line(s) onto your Bone"), admin.text().toString());
        NativeItemCommands.forget(admin.id);
        assertEquals(0, run(admin, "lore paste"));
        assertTrue(last(admin).contains("Nothing is copied yet"), admin.text().toString());
    }
}
