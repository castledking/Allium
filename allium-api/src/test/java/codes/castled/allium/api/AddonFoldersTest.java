package codes.castled.allium.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AddonFoldersTest {
    @TempDir
    Path server;

    @Test
    void addonFolderSitsBesideTheAddonJars() {
        File bukkit = server.resolve("plugins").resolve("Crops").toFile();
        assertEquals(server.resolve("plugins/Allium/addons/Crops").toAbsolutePath().normalize(),
                AddonFolders.folderFor(bukkit, "Crops").toPath().toAbsolutePath().normalize());
    }

    @Test
    void spigotAlreadyChoosesTheAddonFolderAndPreviouslyNestedDataIsRecoveredOnce() throws Exception {
        Path target = server.resolve("plugins/Allium/addons/AlliumServerManager");
        Path nested = target.getParent().resolve("Allium/addons/AlliumServerManager");
        assertEquals(target.toFile(), AddonFolders.folderFor(target.toFile(), "AlliumServerManager"));
        Files.createDirectories(nested);
        Files.writeString(nested.resolve("reloads.yml"), "reload-commands: {}");
        assertEquals(AddonFolders.Outcome.MOVED, AddonFolders.recoverNested(target));
        assertEquals("reload-commands: {}", Files.readString(target.resolve("reloads.yml")));
        assertEquals(AddonFolders.Outcome.NOTHING, AddonFolders.recoverNested(target));
    }

    @Test
    void anOlderFolderMovesAcrossWithEverythingInIt() throws IOException {
        Path old = server.resolve("plugins/Crops");
        Files.createDirectories(old.resolve("data"));
        Files.writeString(old.resolve("config.yml"), "growth: 2\n");
        Files.writeString(old.resolve("data/fields.yml"), "a: 1\n");
        Path target = server.resolve("plugins/Allium/addons/Crops");

        assertEquals(AddonFolders.Outcome.MOVED, AddonFolders.migrate(old, target));
        assertFalse(Files.exists(old));
        assertEquals("growth: 2\n", Files.readString(target.resolve("config.yml")));
        assertEquals("a: 1\n", Files.readString(target.resolve("data/fields.yml")));
    }

    @Test
    void anEmptyTargetLeftByAnEarlierStartDoesNotBlockTheMove() throws IOException {
        Path old = server.resolve("plugins/Curios");
        Files.createDirectories(old);
        Files.writeString(old.resolve("config.yml"), "x: 1\n");
        Path target = server.resolve("plugins/Allium/addons/Curios");
        Files.createDirectories(target);

        assertEquals(AddonFolders.Outcome.MOVED, AddonFolders.migrate(old, target));
        assertTrue(Files.isRegularFile(target.resolve("config.yml")));
    }

    @Test
    void aFileBothFoldersHaveStaysBehindWhileTheRestMovesIn() throws IOException {
        Path old = server.resolve("plugins/Ores");
        Files.createDirectories(old);
        Files.writeString(old.resolve("config.yml"), "old: true\n");
        Path target = server.resolve("plugins/Allium/addons/Ores");
        Files.createDirectories(target);
        Files.writeString(target.resolve("config.yml"), "new: true\n");

        Files.writeString(old.resolve("veins.yml"), "v: 1\n");

        assertEquals(AddonFolders.Outcome.BOTH, AddonFolders.migrate(old, target));
        assertEquals("old: true\n", Files.readString(old.resolve("config.yml")));
        assertEquals("v: 1\n", Files.readString(target.resolve("veins.yml")));
        assertEquals("new: true\n", Files.readString(target.resolve("config.yml")));
    }

    @Test
    void filesTheNewFolderLacksMoveInBesideOnesAlliumWroteFirst() throws IOException {
        Path old = server.resolve("plugins/CreativeManager");
        Files.createDirectories(old);
        Files.writeString(old.resolve("player-gamemodes.yml"), "steve: SURVIVAL\n");
        Path target = server.resolve("plugins/Allium/addons/CreativeManager");
        Files.createDirectories(target);
        Files.writeString(target.resolve("config.yml"), "creative-manager: {}\n");

        assertEquals(AddonFolders.Outcome.MOVED, AddonFolders.migrate(old, target));
        assertEquals("steve: SURVIVAL\n", Files.readString(target.resolve("player-gamemodes.yml")));
        assertEquals("creative-manager: {}\n", Files.readString(target.resolve("config.yml")));
        assertFalse(Files.exists(old));
    }

    @Test
    void nothingToMoveWithoutAnOldFolder() throws IOException {
        assertEquals(AddonFolders.Outcome.NOTHING, AddonFolders.migrate(server.resolve("plugins/Menus"),
                server.resolve("plugins/Allium/addons/Menus")));
        assertFalse(Files.exists(server.resolve("plugins/Allium/addons/Menus")));
    }
}
