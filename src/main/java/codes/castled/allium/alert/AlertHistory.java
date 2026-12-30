package codes.castled.allium.alert;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Newest first. Only one immutable snapshot can be writing, with one more waiting behind it. */
final class AlertHistory implements AutoCloseable {
    static final int LIMIT = 200;
    record Entry(Instant time, String source, String message) {}

    private static final Pattern SOURCE = Pattern.compile("[a-zA-Z0-9_.-]{1,64}");
    // A backstop for accidental credential pastes. Addons must supply a safe summary in the first place.
    private static final Pattern UNSAFE = Pattern.compile(
            "[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}§]|://|/api/webhooks/|github_pat_|gh[pousr]_|"
                    + "-----BEGIN .*KEY|\\bbearer\\s|\\b(?:authorization|cookie|password|passwd|credential)s?\\b|"
                    + "(?:token|secret|api[-_ ]?key|private[-_ ]?key)[\"']?\\s*[:=]|\\beyJ[\\w-]+\\.eyJ",
            Pattern.CASE_INSENSITIVE);

    private final Path file;
    private final ThreadPoolExecutor writer;
    private final Consumer<String> warn;
    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private boolean writable = true;
    private boolean queued;
    private boolean closed;

    AlertHistory(Path file, ThreadPoolExecutor writer, Consumer<String> warn) {
        this.file = file;
        this.writer = writer;
        this.warn = warn;
        try {
            if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return;
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 256 * 1024) {
                throw new IOException();
            }
            for (String line : Files.readAllLines(file)) {
                String[] fields = line.split("\t", -1);
                if (fields.length != 3 || !valid(fields[1], fields[2]) || entries.size() == LIMIT) throw new IOException();
                entries.addLast(new Entry(Instant.ofEpochMilli(Long.parseLong(fields[0])), fields[1], fields[2]));
            }
        } catch (IOException | NumberFormatException unreadable) {
            entries.clear();
            writable = false;
            warn.accept("Cannot read staff-alerts.tsv. Keeping the file untouched and new staff alerts in memory.");
        }
    }

    private static boolean valid(String source, String message) {
        return source != null && SOURCE.matcher(source).matches() && message != null && message.length() <= 300
                && !message.isBlank() && !UNSAFE.matcher(message).find();
    }

    synchronized List<Entry> snapshot() {
        return List.copyOf(entries);
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized Entry record(String source, String message) {
        if (closed || !valid(source, message)) return null;
        Entry entry = new Entry(Instant.ofEpochMilli(System.currentTimeMillis()), source, message.strip());
        if (entries.size() == LIMIT) entries.removeLast();
        entries.addFirst(entry);
        if (writable && !queued) {
            queued = true;
            writer.execute(this::save);
        }
        return entry;
    }

    private void save() {
        List<Entry> snapshot;
        synchronized (this) {
            queued = false;
            snapshot = List.copyOf(entries);
        }
        StringBuilder rows = new StringBuilder();
        for (Entry entry : snapshot) {
            rows.append(entry.time.toEpochMilli()).append('\t').append(entry.source).append('\t').append(entry.message).append('\n');
        }
        try {
            Path temp = Files.createTempFile(file.getParent(), ".staff-alerts-", ".tmp");
            try {
                Files.writeString(temp, rows);
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException failure) {
            warn.accept("Could not save staff-alerts.tsv. The next alert will retry the full history.");
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            writer.shutdown();
        }
        try {
            if (!writer.awaitTermination(2, TimeUnit.SECONDS)) warn.accept("Staff alerts are still saving at shutdown.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
