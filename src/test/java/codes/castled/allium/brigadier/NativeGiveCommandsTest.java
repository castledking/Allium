package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeModeration;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NativeGiveCommandsTest {
    @TempDir Path folder;
    private TestPlatform platform;
    private TestPlatform.Player admin;
    private TestPlatform.Player guest;
    private CommandDispatcher<TestPlatform.Source> dispatcher;

    @BeforeEach
    void start() {
        platform = new TestPlatform(folder);
        platform.spawn = new Homes.Position("minecraft:overworld", 0, 64, 0, 0, 0);
        platform.stackSizes.put("minecraft:stick", 64);
        platform.stackSizes.put("minecraft:diamond", 64);
        platform.stackSizes.put("minecraft:diamond_leggings", 1);
        platform.stackSizes.put("mod:coin", 16);
        for (String part : List.of("helmet", "chestplate", "leggings", "boots")) {
            platform.stackSizes.put("minecraft:leather_" + part, 1);
        }
        platform.emptyArmor.addAll(List.of("head", "chest", "legs", "feet"));
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("give").executes(ctx -> 7));
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("item").executes(ctx -> 9));
        NativeGiveCommands.register(dispatcher, platform, NativeCommands.onlinePlayers(platform, new NativeModeration.SessionState()));
        admin = platform.join("Alex", true);
        guest = platform.join("Steve", false);
    }

    private List<String> commands() {
        return platform.ran.stream().map(line -> line.substring(line.indexOf(": ") + 2)).toList();
    }

    @Test
    void giveTitlesOnlyTheDisplayLabelAndPreservesPlayerNamesAndCustomNames() throws Exception {
        var player = platform.join("gg_pots", false);
        assertEquals(1, dispatcher.execute("allium:give gg_pots diamond_leggings 1", admin.source()));
        assertEquals(List.of("give gg_pots minecraft:diamond_leggings 1"), commands());
        assertTrue(admin.text().get(0).contains("Gave 1 Diamond Leggings to gg_pots."), admin.text().toString());
        assertTrue(admin.lines.get(0).plain().contains("§f1 Diamond Leggings"));
        assertTrue(player.text().get(0).contains("You received 1 Diamond Leggings."));

        assertEquals(1, dispatcher.execute("i stick 1 name:\"&ceXact_CASE\"", admin.source()));
        assertTrue(commands().get(1).contains("§ceXact_CASE"), commands().toString());
        assertTrue(admin.lines.get(1).plain().contains("§f1 eXact_CASE"), admin.text().toString());
        assertEquals(1, dispatcher.execute("i mod:coin 1", admin.source()));
        assertEquals("give Alex mod:coin 1", commands().get(2));
        assertTrue(admin.text().get(2).contains("Gave 1 Coin to Alex."));
    }

    @Test
    void namespacedGiveSharesArmorSetsWithSelfAndLeavesVanillaAvailable() throws Exception {
        assertEquals(7, dispatcher.execute("give", admin.source()));
        assertEquals(9, dispatcher.execute("item", admin.source()));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("i lset", guest.source()));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("allium:give Steve lset", guest.source()));
        assertTrue(Files.readString(folder.resolve("itemdb.yml")).contains("  leathergear: LEATHER_HELMET,"));
        platform.emptyArmor.remove("feet");
        assertEquals(1, dispatcher.execute("allium:give Ste lgear,leather_boots -e", admin.source()));
        assertEquals(List.of("item replace entity Steve armor.head with minecraft:leather_helmet 1",
                "item replace entity Steve armor.chest with minecraft:leather_chestplate 1",
                "item replace entity Steve armor.legs with minecraft:leather_leggings 1",
                "give Steve minecraft:leather_boots 1", "give Steve minecraft:leather_boots 1"), commands());
        assertTrue(guest.text().stream().anyMatch(line -> line.contains("5")));
        assertTrue(guest.text().get(0).contains("5 Leather Helmet, Leather Chestplate, Leather Leggings, Leather Boots."));
        var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse("i stick,leatherg", admin.source()))
                .join().getList();
        assertTrue(suggestions.stream().anyMatch(s -> s.apply("i stick,leatherg").equals("i stick,leathergear")));
        assertTrue(dispatcher.getCompletionSuggestions(dispatcher.parse("i coppergear", admin.source()))
                .join().getList().isEmpty());
    }

    @Test
    void reloadResolvesNestedAliasesAndChecksEachPolicyBeforeDelivery() throws Exception {
        Path db = folder.resolve("itemdb.yml");
        Files.writeString(db, "aliases:\n  myset: lset, DIAMOND\n  gset: mod:coin, STICK:3\n  badset: stick,missing\n");
        Files.writeString(folder.resolve("config.yml"), "items:\n  give:\n    policy:\n      deny: [diamond]\n");
        platform.config.reload();
        assertEquals(0, dispatcher.execute("i myset -e", admin.source()));
        assertTrue(admin.text().stream().anyMatch(line -> line.contains("minecraft:diamond")));
        assertEquals(0, dispatcher.execute("i badset", admin.source()));
        platform.parses = command -> !command.contains("leather_boots");
        assertEquals(0, dispatcher.execute("i leathergear -e", admin.source()));
        assertTrue(platform.ran.isEmpty());
        assertEquals(1, dispatcher.execute("allium:item gset", admin.source()));
        assertEquals(List.of("give Alex mod:coin 16", "give Alex minecraft:stick 3"), commands());
        assertTrue(Files.readString(db).contains("  gset: mod:coin, STICK:3"));
    }

    @Test
    void invalidPolicyAndDisabledItemsCannotDeliverAndRecoverOnReload() throws Exception {
        Path config = folder.resolve("config.yml");
        Files.writeString(config, "items:\n  give:\n    policy:\n      deny: diamond\n");
        platform.config.reload();
        assertEquals(0, dispatcher.execute("i diamond", admin.source()));
        Files.writeString(config, "modules:\n  items: false\n");
        platform.config.reload();
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("i diamond", admin.source()));
        assertTrue(platform.ran.isEmpty());
        Files.writeString(config, "modules:\n  items: true\n");
        platform.config.reload();
        assertEquals(1, dispatcher.execute("i diamond 1", admin.source()));
        assertEquals(List.of("give Alex minecraft:diamond 1"), commands());
    }

    @Test
    void overflowReservesStorageForUnequippedItemsBeforeTouchingAnySlot() throws Exception {
        platform.free = 1;
        assertEquals(0, dispatcher.execute("i lset,stick,diamond -e --overflow=refuse", admin.source()));
        assertTrue(platform.ran.isEmpty());
        assertTrue(admin.text().get(0).contains("64x Diamond"), admin.text().toString());
        assertEquals(1, dispatcher.execute("i lset,stick,diamond -e --overflow=partial", admin.source()));
        assertEquals(5, commands().size());
        assertEquals("give Alex minecraft:stick 64", commands().get(4));
        assertTrue(commands().stream().noneMatch(cmd -> cmd.contains("diamond")));
    }
}
