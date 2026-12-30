package codes.castled.servermanager.watch;

import com.google.gson.Gson;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** Immutable read view for /sm watch status. Only the single polling worker writes the file. */
record WatchState(Map<String, Entry> watches, long blockedUntil) {
    private static final Gson GSON = new Gson();

    WatchState {
        watches = Map.copyOf(watches);
    }

    /** Inputs used to derive overlap and version information from the GitHub file list. */
    record Filters(String versionFile, List<String> patches) {}

    record Entry(String identity, Filters filters, Comparison seen, long checked, long next, int failures, String error,
                 String notified, String acknowledged) {
        Entry success(Watch watch, Comparison current, long now, boolean delivered) {
            long jitter = ThreadLocalRandom.current().nextLong(watch.poll() / 10);
            return new Entry(identity, filters, current, now, now + watch.poll() + jitter, 0, "",
                    delivered ? current.head() : notified, acknowledged);
        }

        Entry failed(String reason, long now, long retryAfter) {
            long delay = Math.min(3_600_000L, 60_000L << Math.min(failures, 6));
            return new Entry(identity, filters, seen, checked, Math.max(retryAfter, now + delay), failures + 1,
                    reason, notified, acknowledged);
        }

        Entry acknowledge() {
            return new Entry(identity, filters, seen, checked, next, failures, error, notified, seen.head());
        }

        boolean needsNotice(Comparison result) {
            return result.pending() && !result.head().equals(notified) && !result.head().equals(acknowledged);
        }
    }

    static WatchState read(Path file) {
        if (Files.notExists(file)) return new WatchState(Map.of(), 0);
        try {
            if (Files.size(file) > 4_194_304) throw new IOException("File too large");
            WatchState snapshot = GSON.fromJson(Files.readString(file), WatchState.class);
            if (snapshot == null) throw new IOException("Empty state");
            for (Entry entry : snapshot.watches.values()) {
                Comparison seen = entry.seen();
                if (entry.identity() == null || entry.error() == null || entry.failures() < 0
                        || entry.notified() == null || entry.acknowledged() == null
                        || seen != null && (!seen.head().matches(Watch.SHA) || !seen.base().isEmpty() && !seen.base().matches(Watch.SHA)
                        || seen.files() == null || seen.overlaps() == null || seen.problem() == null || seen.tag() == null)) {
                    throw new IOException("Invalid state");
                }
            }
            return snapshot;
        } catch (IOException | RuntimeException invalid) {
            throw new IllegalArgumentException("Cannot read watch-state.json. Restore it before enabling watches.", invalid);
        }
    }

    /** A changed snapshot base invalidates the comparison. A recorded sync to the last head clears it immediately. */
    WatchState configured(Map<String, Watch> definitions) {
        Map<String, Entry> result = new HashMap<>();
        for (Watch watch : definitions.values()) {
            Entry old = watches.get(watch.id());
            Filters filters = new Filters(watch.versionFile(), watch.patches());
            if (old == null || !watch.identity().equals(old.identity)) {
                old = new Entry(watch.identity(), filters, null, 0, 0, 0, "", "", "");
            } else if (old.seen != null && watch.fork() == null && !watch.incorporated().equals(old.seen.base())) {
                Comparison synced = watch.incorporated().equals(old.seen.head())
                        ? new Comparison(old.seen.head(), old.seen.head(), 0, 0, "", List.of(),
                        0, List.of(), false, old.seen.tag(), old.seen.etag(), "") : null;
                old = new Entry(old.identity, filters, synced, synced == null ? 0 : old.checked, 0, 0, "", old.notified, old.acknowledged);
            } else if (!filters.equals(old.filters)) {
                // A new set of paths requires a fresh diff, even when the head has not moved.
                old = new Entry(old.identity, filters, null, 0, 0, 0, "", old.notified, old.acknowledged);
            } else if (old.failures == 0 && old.next > old.checked + watch.poll() + watch.poll() / 10) {
                old = new Entry(old.identity, filters, old.seen, old.checked, old.checked + watch.poll(),
                        0, "", old.notified, old.acknowledged);
            }
            result.put(watch.id(), old);
        }
        return new WatchState(result, blockedUntil);
    }

    WatchState with(String id, Entry value, long blocked) {
        Map<String, Entry> next = new HashMap<>(watches);
        next.put(id, value);
        return new WatchState(next, blocked);
    }

    void write(Path file) throws IOException {
        Path temporary = Files.createTempFile(file.getParent(), "watch-state-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(this));
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
