package codes.castled.allium.alert;

import codes.castled.allium.scheduler.BoundedPools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class AlertHistoryTest {
    @TempDir Path folder;
    final List<String> warnings = new CopyOnWriteArrayList<>();

    private AlertHistory open() {
        return new AlertHistory(folder.resolve("staff-alerts.tsv"), BoundedPools.create("Test-Alerts", 1, 1), warnings::add);
    }

    @Test
    void shutdownDrainsCoalescedWritesAndRestartKeepsTheNewestTwoHundred() throws Exception {
        List<AlertHistory.Entry> entries;
        try (var history = open()) {
            for (int i = 0; i < 400; i++) history.record("ServerManager", "上游 · " + i);
            entries = history.snapshot();
        }
        assertEquals(200, Files.readAllLines(folder.resolve("staff-alerts.tsv")).size());
        try (var reopened = open()) {
            assertEquals(entries, reopened.snapshot());
            assertEquals(200, entries.size());
            assertEquals("上游 · 399", entries.get(0).message());
            assertEquals("上游 · 200", entries.get(199).message());
        }
        assertEquals(List.of(), warnings);
    }

    @Test
    void malformedOrSensitiveInputNeverEntersStorageOrLogs() throws Exception {
        try (var history = open()) {
            assertNull(history.record("Bad]\n[Source", "Invalid source"));
            for (String input : List.of("", "  ", "x".repeat(301), "first\nsecond", "fake\tcolumns",
                    "§4spoof", "\u202efake", "https://example.org/private", "Authorization: Bearer sample",
                    "api_key=paste", "token=paste", "password=paste", "client-secret: paste")) {
                assertNull(history.record("Addon", input));
            }
            assertTrue(history.snapshot().isEmpty());
            assertNotNull(history.record("Addon", "Review upstream changes"));
        }
        assertTrue(Files.readString(folder.resolve("staff-alerts.tsv")).matches("[0-9]+\tAddon\tReview upstream changes\n"));
        assertEquals(List.of(), warnings);
    }

    @Test
    void corruptHistoryIsNeitherShownNorOverwritten() throws Exception {
        Path file = folder.resolve("staff-alerts.tsv");
        String original = "1\tAddon\tFirst\n2\tAddon\tpassword=paste\n";
        Files.writeString(file, original);
        try (var history = open()) {
            assertTrue(history.snapshot().isEmpty());
            history.record("Addon", "New summary");
            assertEquals(1, history.snapshot().size());
        }
        assertEquals(original, Files.readString(file));
        assertEquals(1, warnings.size());
        assertFalse(warnings.get(0).contains("paste"));
    }
}
