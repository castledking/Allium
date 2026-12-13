package codes.castled.allium.portable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Secret hiding and the file lists behind the native {@code /core dump}. */
class NativeDiagnosticsTest {
    @TempDir
    Path folder;

    @Test
    void hidesSecretsByKeyAndByValue() {
        List<String> out = NativeDiagnostics.redact(Arrays.asList(
                "storage:",
                "  mysql:",
                "    host: db.example.com",
                "    port: 3306",
                "    username: root",
                "    password: \"hunter2\"",
                "    use-ssl: true",
                "discord:",
                "  webhook-name: Allium",
                "  webhooks:",
                "    - https://discord.com/api/webhooks/123/abc",
                "  token: ''",
                "  bot-token: abc.def",
                "broadcast:",
                "  servers:",
                "    - 10.0.0.5:25565",
                "    - lobby",
                "# Staff connect to 192.168.1.20",
                "# A comment",
                "link: https://user:pw@example.com/x",
                "database: jdbc:mysql://localhost/allium",
                "version: 1.21.11",
                "plain: hello"));
        assertEquals(Arrays.asList(
                "storage:",
                "  mysql:",
                "    host: <hidden>",
                "    port: 3306",
                "    username: <hidden>",
                "    password: <hidden>",
                "    use-ssl: true",
                "discord:",
                "  webhook-name: Allium",
                "  webhooks:",
                "    - <hidden>",
                "  token: ''",
                "  bot-token: <hidden>",
                "broadcast:",
                "  servers:",
                "    - <hidden>",
                "    - lobby",
                "# <hidden>",
                "# A comment",
                "link: <hidden>",
                "database: <hidden>",
                "version: 1.21.11",
                "plain: hello"), out);
    }

    @Test
    void listsConfigurationFilesAndTheFolder() throws Exception {
        Files.writeString(folder.resolve("config.yml"), "a: 1\n");
        Files.createDirectories(folder.resolve("modules"));
        Files.writeString(folder.resolve("modules/moderation.yml"), "moderation: {}\n");
        Files.writeString(folder.resolve("modules/chat.yml"), "chat: {}\n");
        Files.writeString(folder.resolve("hide.yml"), "enabled: false\n");
        Files.createDirectories(folder.resolve("homes"));
        Files.writeString(folder.resolve("homes/a.properties"), "x=1\n");
        Files.createDirectories(folder.resolve("dumps"));

        assertEquals(List.of("config.yml", "modules/chat.yml", "modules/moderation.yml", "hide.yml"),
                NativeDiagnostics.configFiles(folder));
        assertEquals(List.of("config.yml (5 bytes)", "hide.yml (15 bytes)", "homes/ (1 entries)", "modules/ (2 entries)"),
                NativeDiagnostics.folderListing(folder));
        assertEquals("a: 1\n", NativeDiagnostics.redactedFile(folder.resolve("config.yml")));
        assertEquals("(could not be read)\n", NativeDiagnostics.redactedFile(folder.resolve("missing.yml")));
    }

    @Test
    void secretKeysFollowTheBukkitRules() {
        for (String key : List.of("password", "db-password", "apiKey", "private_key", "webhook", "host", "ip", "jdbc-url", "user")) {
            assertTrue(NativeDiagnostics.secretKey(key), key);
        }
        for (String key : List.of("webhook-name", "hostile-mobs", "users-online", "port", "enabled")) {
            assertFalse(NativeDiagnostics.secretKey(key), key);
        }
    }
}
