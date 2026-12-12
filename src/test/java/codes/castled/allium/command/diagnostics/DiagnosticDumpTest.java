package codes.castled.allium.command.diagnostics;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /core dump hides what must not leave the server and copies the rest of the configuration as written. */
class DiagnosticDumpTest {

    @TempDir
    Path folder;

    @Test
    void secretKeysEndInASecretWordSoBypassTokensAndWebhookNamesStay() {
        for (String key : List.of("password", "db-password", "Password", "token", "bot_token", "webhook", "moderation-webhook",
                "api-key", "apiKey", "host", "username", "user", "ip", "url", "jdbc-url", "secret", "license")) {
            assertTrue(DiagnosticDump.secretKey(key), key);
        }
        for (String key : List.of("bypass", "bypass-permission", "tokens", "enabled", "users-online", "format", "hostile-mobs", "channel",
                "webhook-name", "webhook-avatar", "webhook-delivery")) {
            assertFalse(DiagnosticDump.secretKey(key), key);
        }
    }

    @Test
    void secretValuesAreHiddenUnderAnyKey() {
        assertTrue(DiagnosticDump.secretValue("https://discord.com/api/webhooks/123/abc"));
        assertTrue(DiagnosticDump.secretValue("https://canary.discordapp.com/api/webhooks/1/x"));
        assertTrue(DiagnosticDump.secretValue("jdbc:mysql://db/allium"));
        assertTrue(DiagnosticDump.secretValue("mysql://admin:hunter2@db.example:3306/allium"));
        assertTrue(DiagnosticDump.secretValue("connect to 10.0.0.12 first"));
        assertFalse(DiagnosticDump.secretValue("1.21.8"));
        assertFalse(DiagnosticDump.secretValue("&7[&dAllium&7]"));
        assertFalse(DiagnosticDump.secretValue("https://github.com/castledking/Allium"));
    }

    @Test
    void redactHidesSecretsAndKeepsEverythingElse() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("""
                storage:
                  type: mysql
                  mysql:
                    host: db.example
                    port: 3306
                    username: allium
                    password: hunter2
                discord:
                  channels:
                    moderation: '123456789012345678'
                  moderation-webhook: https://discord.com/api/webhooks/1/secret
                  relays: [general, 'https://discord.com/api/webhooks/2/secret']
                chat:
                  tokens:
                    enabled: true
                  bypass-permission: allium.chat.bypass
                  empty-password: ''
                  webhook-delivery: true
                  webhook-name: Allium
                server-note: players join at 192.168.1.20
                """);
        int hidden = DiagnosticDump.redact(yaml);
        String out = yaml.saveToString();
        assertFalse(out.contains("hunter2"), out);
        assertFalse(out.contains("db.example"), out);
        assertFalse(out.contains("api/webhooks"), out);
        assertFalse(out.contains("192.168"), out);
        assertEquals(DiagnosticDump.HIDDEN, yaml.getString("storage.mysql.password"));
        assertEquals(List.of("general", DiagnosticDump.HIDDEN), yaml.getStringList("discord.relays"));
        assertEquals("mysql", yaml.getString("storage.type"));
        assertEquals(3306, yaml.getInt("storage.mysql.port"));
        assertEquals("123456789012345678", yaml.getString("discord.channels.moderation"), "channel ids are not secret");
        assertTrue(yaml.getBoolean("chat.tokens.enabled"));
        assertEquals("allium.chat.bypass", yaml.getString("chat.bypass-permission"));
        assertEquals("", yaml.getString("chat.empty-password"), "an empty value shows it is not set");
        assertTrue(yaml.getBoolean("chat.webhook-delivery"));
        assertEquals("Allium", yaml.getString("chat.webhook-name"));
        assertEquals(6, hidden);
    }

    @Test
    void aFileThatDoesNotParseIsNamedButNotCopied() throws Exception {
        Path broken = folder.resolve("config.yml");
        Files.writeString(broken, "storage:\n  password: hunter2\n  bad: [\n");
        String out = DiagnosticDump.redactedFile(broken);
        assertTrue(out.startsWith("(does not parse as YAML"), out);
        assertFalse(out.contains("hunter2"), out);
    }

    @Test
    void theConfigurationFilesComeInOrderAndTheDumpsFolderIsNotListed() throws Exception {
        Files.writeString(folder.resolve("config.yml"), "a: 1\n");
        Files.createDirectories(folder.resolve("modules"));
        Files.writeString(folder.resolve("modules/moderation.yml"), "b: 1\n");
        Files.writeString(folder.resolve("modules/chat.yml"), "c: 1\n");
        Files.writeString(folder.resolve("modules/notes.txt"), "not yaml\n");
        Files.writeString(folder.resolve("hide.yml"), "d: 1\n");
        Files.writeString(folder.resolve("warps.yml"), "data: 1\n");
        Files.createDirectories(folder.resolve(DiagnosticDump.FOLDER));
        assertEquals(List.of("config.yml", "modules/chat.yml", "modules/moderation.yml", "hide.yml"), DiagnosticDump.configFiles(folder));
        List<String> listing = DiagnosticDump.folderListing(folder);
        assertTrue(listing.contains("modules/ (3 entries)"), listing.toString());
        assertTrue(listing.contains("warps.yml (8 bytes)"), listing.toString());
        assertTrue(listing.stream().noneMatch(line -> line.startsWith(DiagnosticDump.FOLDER)), listing.toString());
        Files.writeString(folder.resolve("modules/hide.yml"), "e: 1\n");
        assertEquals(List.of("config.yml", "modules/chat.yml", "modules/hide.yml", "modules/moderation.yml"),
                DiagnosticDump.configFiles(folder));
    }
}
