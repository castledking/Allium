package codes.castled.allium.portable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CustomTextFolderTest {

    @TempDir
    Path data;

    @Test
    void recognisesThePagesAndTheirVariantsOnly() {
        for (String page : List.of("info.txt", "rules.txt", "motd.txt", "custom.txt", "broadcasts.txt",
                "customtext.txt", "info_steve.txt", "INFO_VIP.txt", "motd_admin-team.txt")) {
            assertTrue(CustomTextFolder.isPage(page), page);
        }
        for (String other : List.of("config.yml", "summary.txt", "info.txt.before-import", "startups.txt",
                "info_.txt", "info_a/b.txt", "news.txt")) {
            assertFalse(CustomTextFolder.isPage(other), other);
        }
        assertFalse(CustomTextFolder.isPage(null));
    }

    @Test
    void movesOldPagesIntoTheFolderAndLeavesEverythingElse() throws Exception {
        Files.writeString(data.resolve("info.txt"), "my info\n");
        Files.writeString(data.resolve("info_steve.txt"), "steve\n");
        Files.writeString(data.resolve("info_.alex.txt"), "alex\n");
        Files.writeString(data.resolve("customtext.txt"), "pre-1.0\n");
        Files.writeString(data.resolve("config.yml"), "a: 1\n");
        Files.writeString(data.resolve("summary.txt"), "import notes\n");
        List<String> infos = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();

        List<String> moved = CustomTextFolder.migrate(data, infos::add, warnings::add);

        assertEquals(4, moved.size(), moved.toString());
        assertEquals("my info\n", Files.readString(data.resolve("customtext/info.txt")));
        assertEquals("steve\n", Files.readString(data.resolve("customtext/info_steve.txt")));
        assertEquals("alex\n", Files.readString(data.resolve("customtext/info_.alex.txt")));
        assertEquals("pre-1.0\n", Files.readString(data.resolve("customtext/customtext.txt")));
        assertFalse(Files.exists(data.resolve("info.txt")));
        assertTrue(Files.exists(data.resolve("config.yml")));
        assertTrue(Files.exists(data.resolve("summary.txt")));
        assertEquals(1, infos.size());
        assertTrue(infos.get(0).contains("customtext/"), infos.get(0));
        assertTrue(warnings.isEmpty(), warnings.toString());

        assertTrue(CustomTextFolder.migrate(data, infos::add, warnings::add).isEmpty(), "a second start moves nothing");
        assertEquals(1, infos.size());
    }

    @Test
    void neverOverwritesAPageAlreadyInTheFolder() throws Exception {
        Files.createDirectories(data.resolve("customtext"));
        Files.writeString(data.resolve("customtext/rules.txt"), "new rules\n");
        Files.writeString(data.resolve("rules.txt"), "old rules\n");
        List<String> warnings = new ArrayList<String>();

        List<String> moved = CustomTextFolder.migrate(data, line -> { }, warnings::add);

        assertTrue(moved.isEmpty());
        assertEquals("new rules\n", Files.readString(data.resolve("customtext/rules.txt")));
        assertEquals("old rules\n", Files.readString(data.resolve("rules.txt")), "the old copy stays for the admin");
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("rules.txt"), warnings.get(0));
    }

    @Test
    void doesNothingWithoutPagesOrAFolder() {
        List<String> warnings = new ArrayList<String>();
        assertTrue(CustomTextFolder.migrate(data, line -> { }, warnings::add).isEmpty());
        assertFalse(Files.exists(data.resolve("customtext")), "no empty folder for a server without pages");
        assertTrue(CustomTextFolder.migrate(data.resolve("missing"), line -> { }, warnings::add).isEmpty());
        assertTrue(warnings.isEmpty());
    }

    @Test
    void installsABundledPageOnceAndKeepsEdits() throws Exception {
        CustomTextFolder.Resources bundled = name -> "info.txt".equals(name)
                ? new ByteArrayInputStream("bundled\n".getBytes(StandardCharsets.UTF_8)) : null;

        assertTrue(CustomTextFolder.installDefault(data, "info.txt", bundled));
        assertEquals("bundled\n", Files.readString(data.resolve("customtext/info.txt")));

        Files.writeString(data.resolve("customtext/info.txt"), "edited\n");
        assertTrue(CustomTextFolder.installDefault(data, "info.txt", bundled));
        assertEquals("edited\n", Files.readString(data.resolve("customtext/info.txt")));

        assertFalse(CustomTextFolder.installDefault(data, "rules.txt", bundled), "nothing bundled");
        assertFalse(Files.exists(data.resolve("customtext/rules.txt")));
    }
}
