package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeModeration;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Native kits: Paper's kit files and item specs handed out through /give. */
class NativeKitCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin;
    TestPlatform.Player alex;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        platform.spawn = new Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0F, 0F);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeKitCommands.register(dispatcher, platform, NativeCommands.onlinePlayers(platform, new NativeModeration.SessionState()));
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

    private List<String> gives() {
        return platform.ran.stream().map(line -> line.substring(line.indexOf(": ") + 2)).collect(Collectors.toList());
    }

    @Test
    void theStarterKitIsInstalledAndHandedOutWithACooldown() throws Exception {
        assertEquals(1, run(admin, "kits"));
        assertTrue(Files.isRegularFile(folder.resolve("kits/starter.yml")), "the bundled starter kit is written");
        assertTrue(last(admin).contains("Kits: starter"), admin.text().toString());
        assertEquals(1, run(admin, "kit starter"));
        assertEquals(List.of(
                "give Admin minecraft:stone_sword[minecraft:enchantments={\"minecraft:unbreaking\":1}] 1",
                "give Admin minecraft:stone_pickaxe[minecraft:enchantments={\"minecraft:efficiency\":1}] 1",
                "give Admin minecraft:cooked_beef 16"), gives());
        assertTrue(last(admin).contains("Received kit starter"), admin.text().toString());
        assertEquals(0, run(admin, "kit starter"));
        assertTrue(last(admin).contains("Kit starter on cooldown. Wait 4m 59s") || last(admin).contains("Wait 5m 0s"), admin.text().toString());

        assertEquals(1, run(admin, "kitreset starter"));
        assertTrue(last(admin).contains("Cleared your cooldown for kit starter"), admin.text().toString());
        assertEquals(1, run(admin, "kit starter"));
    }

    @Test
    void kitsNeedTheirPermissionAndRoomForEveryStack() throws Exception {
        assertEquals(0, run(alex, "kits"));
        assertTrue(last(alex).contains("No kits available"), alex.text().toString());
        assertEquals(0, run(alex, "kit starter"));
        assertTrue(last(alex).contains("You don't have permission to claim kit starter"), alex.text().toString());

        platform.free = 2;
        assertEquals(0, run(admin, "kit starter"));
        assertTrue(last(admin).contains("cannot hold all items from kit starter; nothing was given"), admin.text().toString());
        assertTrue(platform.ran.isEmpty());
        assertFalse(dispatcher.getRoot().getChild("kit").getChild("kit").getChild("player").canUse(alex.source()),
                "giving kits to others is for operators");
        platform.free = 36;
        assertEquals(1, run(admin, "kit starter Alex"));
        assertTrue(gives().get(0).startsWith("give Alex "), gives().toString());
        assertTrue(last(alex).contains("Received kit starter"), alex.text().toString());
        assertTrue(last(admin).contains("Gave kit starter to Alex"), admin.text().toString());
    }

    @Test
    void olderGamesGetTheItemSyntaxTheyRead() throws Exception {
        platform.parses = command -> !command.contains("[minecraft:");
        assertEquals(1, run(admin, "kit starter"));
        assertEquals("give Admin minecraft:stone_sword{Enchantments:[{id:\"minecraft:unbreaking\",lvl:1s}]} 1", gives().get(0));
        platform.ran.clear();
        platform.parses = command -> !command.contains("enchantments={\"");
        assertEquals(1, run(admin, "kitreset starter"));
        assertEquals(1, run(admin, "kit starter"));
        assertEquals("give Admin minecraft:stone_sword[minecraft:enchantments={levels:{\"minecraft:unbreaking\":1}}] 1", gives().get(0));
    }

    @Test
    void createKitCapturesTheStorageAndDelkitRemovesIt() throws Exception {
        assertEquals(0, run(admin, "createkit Bad!Name"));
        assertTrue(last(admin).contains("Use 1-32 lowercase letters"), admin.text().toString());
        assertEquals(0, run(admin, "createkit tools"));
        assertTrue(last(admin).contains("Put at least one item in your storage inventory"), admin.text().toString());
        platform.storage.add("minecraft:diamond_sword[minecraft:custom_name='{\"text\":\"Edge\"}'] 1");
        platform.storage.add("minecraft:torch 32");
        assertEquals(1, run(admin, "createkit tools 1h once"));
        assertTrue(last(admin).contains("Created kit tools with 2 item stack(s)"), admin.text().toString());
        String file = Files.readString(folder.resolve("kits/tools.yml"));
        assertTrue(file.contains("cooldown-seconds: 3600") && file.contains("one-time: true"), file);
        assertEquals(0, run(admin, "createkit tools"));
        assertTrue(last(admin).contains("Kit tools already exists"), admin.text().toString());

        assertEquals(1, run(admin, "kit tools"));
        assertEquals(List.of("give Admin minecraft:diamond_sword[minecraft:custom_name='{\"text\":\"Edge\"}'] 1",
                "give Admin minecraft:torch 32"), gives());
        assertEquals(0, run(admin, "kit tools"));
        assertTrue(last(admin).contains("already claimed one-time kit tools"), admin.text().toString());

        assertEquals(1, run(admin, "showkit tools"));
        assertTrue(last(admin).contains("32x Torch"), admin.text().toString());
        assertEquals(1, run(admin, "delkit tools"));
        assertFalse(Files.exists(folder.resolve("kits/tools.yml")));
        assertEquals(0, run(admin, "kit tools"));
        assertTrue(last(admin).contains("Kit tools not found"), admin.text().toString());
    }

    @Test
    void itemSpecsBecomeGiveLinesWithNamesLoreAndRawData() {
        List<NativeKitCommands.Delivery> out = NativeKitCommands.deliveries(
                "minecraft:diamond_axe 2 name:&cBig_Axe lore:\"First line|second\" sharpness:3 unbreakable");
        assertEquals(1, out.size());
        assertEquals(2, out.get(0).amount);
        assertEquals("Big Axe", out.get(0).displayName);
        assertEquals("minecraft:diamond_axe[minecraft:enchantments={\"minecraft:sharpness\":3},"
                + "minecraft:custom_name={\"text\":\"§cBig Axe\",\"italic\":false},"
                + "minecraft:lore=[{\"text\":\"First line\",\"italic\":false},{\"text\":\"second\",\"italic\":false}],"
                + "minecraft:unbreakable={}]", out.get(0).forms.get(0));
        assertTrue(out.get(0).forms.get(2).startsWith("minecraft:diamond_axe{Enchantments:[{id:\"minecraft:sharpness\",lvl:3s}],display:{Name:'"),
                out.get(0).forms.get(2));

        List<NativeKitCommands.Delivery> raw = NativeKitCommands.deliveries("minecraft:potion[minecraft:potion_contents={potion:\"minecraft:swiftness\"}] 3");
        assertEquals(List.of("minecraft:potion[minecraft:potion_contents={potion:\"minecraft:swiftness\"}]"), raw.get(0).forms);
        assertEquals("create:wrench", NativeKitCommands.deliveries("create:wrench").get(0).id);
        assertThrows(IllegalArgumentException.class, () -> NativeKitCommands.deliveries("allium:handcuffs"));
        assertThrows(IllegalArgumentException.class, () -> NativeKitCommands.deliveries("minecraft:potion potion:swiftness"));
    }

    @Test
    void essentialsEnchantmentNamesBecomeRegistryKeys() {
        NativeKitCommands.Delivery sword = NativeKitCommands.deliveries(
                "diamond_sword 1 fire_aspect:2 damage_all:4 durability:3 sweeping:2").get(0);
        assertEquals("minecraft:diamond_sword[minecraft:enchantments={\"minecraft:fire_aspect\":2,\"minecraft:sharpness\":4,"
                + "\"minecraft:unbreaking\":3,\"minecraft:sweeping_edge\":2}]", sword.forms.get(0));
        assertEquals("minecraft:diamond_sword{Enchantments:[{id:\"minecraft:fire_aspect\",lvl:2s},{id:\"minecraft:sharpness\",lvl:4s},"
                + "{id:\"minecraft:unbreaking\",lvl:3s},{id:\"minecraft:sweeping\",lvl:2s}]}", sword.forms.get(2));
        assertTrue(NativeKitCommands.deliveries("diamond_helmet 1 water_worker:1 protection_environmental:3").get(0).forms.get(0)
                .contains("{\"minecraft:aqua_affinity\":1,\"minecraft:protection\":3}"));
    }

    @Test
    void kitFilesKeepPaperKeys() throws Exception {
        Files.createDirectories(folder.resolve("kits"));
        Files.writeString(folder.resolve("kits/vip.yml"), "name: vip\nenabled: true\ncooldown-seconds: 60\none-time: false\n"
                + "cost: '25.00'\nitems:\n  - \"minecraft:golden_apple 2\"\n");
        Map<String, NativeKitCommands.Kit> kits = NativeKitCommands.load(folder);
        assertTrue(kits.containsKey("vip"));
        assertEquals(60, kits.get("vip").cooldownSeconds);
        assertEquals("25.00", kits.get("vip").cost.toPlainString());
        assertFalse(kits.containsKey("starter"), "the starter kit is only written into a missing folder");
    }
}
