package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeModeration;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native /tppet and /tpent: selection by click, companions following a jump. */
class NativeCompanionCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TestPlatform.Player admin;
    TestPlatform.Player alex;

    @BeforeEach
    void register() {
        NativeCompanionCommands.reset();
        platform = new TestPlatform(folder);
        platform.spawn = new Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0F, 0F);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCompanionCommands.register(dispatcher, platform,
                NativeCommands.onlinePlayers(platform, new NativeModeration.SessionState()));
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

    private boolean click(TestPlatform.Player player, UUID entity, String type, UUID tamedOwner) {
        return NativeCompanionCommands.click(platform, player.source(), player,
                new NativeCompanionCommands.Click(entity, type, false, tamedOwner));
    }

    @Test
    void petsFollowAJumpAndSelectionClears() throws Exception {
        UUID wolf = UUID.randomUUID();
        UUID othersWolf = UUID.randomUUID();
        assertEquals(1, run(admin, "tppet"));
        assertTrue(last(admin).contains("Pet selection enabled"), admin.text().toString());
        assertTrue(click(admin, wolf, "minecraft:wolf", platform.id(admin)));
        assertTrue(last(admin).contains("Selected WOLF"), admin.text().toString());
        assertFalse(click(admin, othersWolf, "minecraft:wolf", platform.id(alex)), "another player's pet");
        assertTrue(platform.ran.stream().anyMatch(line -> line.contains("effect give " + wolf + " minecraft:glowing")),
                platform.ran.toString());
        platform.ran.clear();
        admin.position = new Homes.Position("minecraft:overworld", 500.5, 64, 0.5, 0F, 0F);
        NativeCompanionCommands.tick(platform, platform.consoleSource());
        assertTrue(platform.ran.stream().anyMatch(line -> line.contains("execute in minecraft:overworld run tp " + wolf + " 500.50 64.00 0.50")),
                platform.ran.toString());
        assertTrue(last(admin).contains("Teleported 1 selected companion(s); selection disabled."), admin.text().toString());
        assertTrue(NativeCompanionCommands.selections().isEmpty());
    }

    @Test
    void entitySelectionDeselectsAndExpiresWhenWalkingAway() throws Exception {
        UUID cow = UUID.randomUUID();
        assertEquals(1, run(admin, "tpe"));
        assertTrue(click(admin, cow, "minecraft:cow", null));
        assertTrue(click(admin, cow, "minecraft:cow", null));
        assertTrue(last(admin).contains("Deselected COW"), admin.text().toString());
        assertTrue(click(admin, cow, "minecraft:cow", null));
        admin.op = false; // operators (allium.admin) are exempt from expiry, as on Paper
        // Walking (no tick jump) more than 30 blocks from the start clears the selection.
        NativeCompanionCommands.tick(platform, platform.consoleSource());
        admin.position = new Homes.Position("minecraft:overworld", 5.5, 64, 0.5, 0F, 0F);
        NativeCompanionCommands.tick(platform, platform.consoleSource());
        admin.position = new Homes.Position("minecraft:overworld", 10.5, 64, 0.5, 0F, 0F);
        NativeCompanionCommands.tick(platform, platform.consoleSource());
        admin.position = new Homes.Position("minecraft:overworld", 20.5, 64, 0.5, 0F, 0F);
        NativeCompanionCommands.tick(platform, platform.consoleSource());
        admin.position = new Homes.Position("minecraft:overworld", 29.5, 64, 0.5, 0F, 0F);
        NativeCompanionCommands.tick(platform, platform.consoleSource());
        assertFalse(NativeCompanionCommands.selections().isEmpty(), "29 blocks is still in range");
        admin.position = new Homes.Position("minecraft:overworld", 31.5, 64, 0.5, 0F, 0F);
        NativeCompanionCommands.tick(platform, platform.consoleSource());
        assertTrue(NativeCompanionCommands.selections().isEmpty(), admin.text().toString());
        assertTrue(platform.ran.stream().noneMatch(line -> line.contains("run tp " + cow)), "expiry never teleports");
    }

    @Test
    void unsupportedLoadersAndNonOperatorsAreRefused() throws Exception {
        platform.companions = false;
        assertEquals(0, run(admin, "tppet"));
        assertTrue(last(admin).contains("not available on this server's Minecraft version"), admin.text().toString());
        platform.companions = true;
        assertFalse(dispatcher.getRoot().getChild("tppet").canUse(alex.source()), "/tppet is for operators");
        assertFalse(dispatcher.getRoot().getChild("tpe").canUse(alex.source()), "/tpe is for operators");
    }
}
