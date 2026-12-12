package codes.castled.allium.voting;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/**
 * Every player's vote totals, streak, per-site last votes and rewards waiting for them to log in, in
 * {@code data/players.json}, plus an append-only {@code data/votes.log} of every vote taken. Votes are
 * rare, so one file rewritten atomically after each change (off the server thread, coalesced) is
 * plenty, and it needs no database driver, which Fabric and NeoForge servers lack.
 *
 * <p>A player who votes before ever joining is kept under their name until they join, when the record
 * takes their UUID. All methods are thread-safe.
 */
public final class VoteStore {
    /** One player's record, as stored. Fields are public for Gson; treat copies from {@link #get} as read-only. */
    public static final class PlayerRecord {
        public String name;
        public String uuid;
        public int total;
        public int month;
        public String monthKey;
        public int week;
        public String weekKey;
        public int day;
        public String dayKey;
        public int streak;
        public int bestStreak;
        public String lastDay;
        public long lastVote;
        public Map<String, Long> siteLast = new LinkedHashMap<>();
        public List<Pending> pending = new ArrayList<>();

        PlayerRecord copy() {
            PlayerRecord out = new PlayerRecord();
            out.name = name;
            out.uuid = uuid;
            out.total = total;
            out.month = month;
            out.monthKey = monthKey;
            out.week = week;
            out.weekKey = weekKey;
            out.day = day;
            out.dayKey = dayKey;
            out.streak = streak;
            out.bestStreak = bestStreak;
            out.lastDay = lastDay;
            out.lastVote = lastVote;
            out.siteLast = new LinkedHashMap<>(siteLast == null ? Map.of() : siteLast);
            out.pending = new ArrayList<>(pending == null ? List.of() : pending);
            return out;
        }
    }

    /** A reward action waiting for its player to log in. */
    public static final class Pending {
        public String kind;
        public String text;
        public long queued;

        public Pending() {
        }

        public Pending(String kind, String text, long queued) {
            this.kind = kind;
            this.text = text;
            this.queued = queued;
        }
    }

    /** What one vote changed, for rewards and messages. */
    public record Counted(PlayerRecord after, boolean duplicate, boolean streakGrew, boolean firstToday) {
    }

    /** Which total a top list ranks by. */
    public enum Period {
        ALL, MONTH, WEEK, DAY;

        public static Period parse(String text) {
            if (text == null) return null;
            return switch (text.toLowerCase(Locale.ROOT)) {
                case "all", "alltime", "all-time", "total" -> ALL;
                case "month", "monthly" -> MONTH;
                case "week", "weekly" -> WEEK;
                case "day", "daily", "today" -> DAY;
                default -> null;
            };
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final long DUPLICATE_MILLIS = 60_000;

    private final Path file;
    private final Path log;
    private final ZoneId zone;
    private final Consumer<String> warn;
    private final Map<String, PlayerRecord> records = new HashMap<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Allium-VoteStore");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean writeQueued = new AtomicBoolean();

    public VoteStore(Path dataFolder, ZoneId zone, Consumer<String> warn) throws IOException {
        Files.createDirectories(dataFolder);
        this.file = dataFolder.resolve("players.json");
        this.log = dataFolder.resolve("votes.log");
        this.zone = zone;
        this.warn = warn;
        load();
    }

    private void load() throws IOException {
        if (!Files.isRegularFile(file)) return;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Map<String, PlayerRecord> read = GSON.fromJson(reader, new TypeToken<Map<String, PlayerRecord>>() { }.getType());
            if (read != null) {
                for (Map.Entry<String, PlayerRecord> entry : read.entrySet()) {
                    PlayerRecord record = entry.getValue();
                    if (record == null) continue;
                    if (record.siteLast == null) record.siteLast = new LinkedHashMap<>();
                    if (record.pending == null) record.pending = new ArrayList<>();
                    records.put(entry.getKey(), record);
                }
            }
        } catch (JsonParseException broken) {
            Path aside = file.resolveSibling("players.json.broken-" + System.currentTimeMillis());
            Files.copy(file, aside);
            throw new IOException("data/players.json is not valid JSON (copied to " + aside.getFileName() + "): " + broken.getMessage(), broken);
        }
    }

    private static String nameKey(String name) {
        return "name:" + name.toLowerCase(Locale.ROOT);
    }

    /** The record a vote or lookup for {@code name} belongs to: by UUID when known, else by name. */
    private PlayerRecord find(UUID id, String name) {
        if (id != null) {
            PlayerRecord byId = records.get(id.toString());
            if (byId != null) return byId;
        }
        if (name != null) {
            PlayerRecord byName = records.get(nameKey(name));
            if (byName != null) return byName;
            if (id != null) return null; // Never hand a previous name holder's rewards to a new UUID.
            for (PlayerRecord record : records.values()) {
                if (record.name != null && record.name.equalsIgnoreCase(name)) return record;
            }
        }
        return null;
    }

    private PlayerRecord findOrCreate(UUID id, String name) {
        PlayerRecord found = find(id, name);
        if (found != null) {
            if (id != null && found.uuid == null) {
                records.values().remove(found);
                found.uuid = id.toString();
                records.put(found.uuid, found);
            }
            if (name != null) found.name = name;
            return found;
        }
        PlayerRecord created = new PlayerRecord();
        created.name = name;
        created.uuid = id == null ? null : id.toString();
        records.put(id == null ? nameKey(name) : id.toString(), created);
        return created;
    }

    String dayKey(long millis) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toString();
    }

    String weekKey(long millis) {
        LocalDate date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate();
        return date.get(IsoFields.WEEK_BASED_YEAR) + "-W" + date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
    }

    String monthKey(long millis) {
        LocalDate date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate();
        return date.getYear() + "-" + date.getMonthValue();
    }

    /**
     * Counts one vote. A second vote from the same list for the same name within a minute is a
     * duplicate (lists retry) and changes nothing.
     */
    public synchronized Counted count(UUID id, String name, String siteKey, long now, String service, String address) {
        PlayerRecord record = findOrCreate(id, name);
        Long seen = record.siteLast.get(siteKey);
        if (seen != null && now - seen < DUPLICATE_MILLIS) return new Counted(record.copy(), true, false, false);

        String today = dayKey(now);
        roll(record, now);
        boolean firstToday = !today.equals(record.lastDay);
        boolean streakGrew = false;
        if (firstToday) {
            String yesterday = LocalDate.parse(today).minusDays(1).toString();
            record.streak = yesterday.equals(record.lastDay) ? record.streak + 1 : 1;
            record.bestStreak = Math.max(record.bestStreak, record.streak);
            record.lastDay = today;
            streakGrew = true;
        }
        record.total++;
        record.month++;
        record.week++;
        record.day++;
        record.lastVote = now;
        record.siteLast.put(siteKey, now);
        appendLog(now, service, name, address);
        queueWrite();
        return new Counted(record.copy(), false, streakGrew, firstToday);
    }

    /** Zeroes the day, week and month counters when their period has passed. */
    private void roll(PlayerRecord record, long now) {
        String day = dayKey(now), week = weekKey(now), month = monthKey(now);
        if (!day.equals(record.dayKey)) {
            record.dayKey = day;
            record.day = 0;
        }
        if (!week.equals(record.weekKey)) {
            record.weekKey = week;
            record.week = 0;
        }
        if (!month.equals(record.monthKey)) {
            record.monthKey = month;
            record.month = 0;
        }
        if (record.lastDay != null && !record.lastDay.equals(day)
                && !LocalDate.parse(day).minusDays(1).toString().equals(record.lastDay)) {
            record.streak = 0;
        }
    }

    /** A copy of the player's record with counters as of {@code now}, or null if they never voted. */
    public synchronized PlayerRecord get(UUID id, String name, long now) {
        PlayerRecord found = find(id, name);
        if (found == null) return null;
        PlayerRecord copy = found.copy();
        roll(copy, now);
        return copy;
    }

    /** Ties a name-only record (votes before the first join) to the player's UUID, and keeps the name current. */
    public synchronized void joined(UUID id, String name) {
        PlayerRecord byId = records.get(id.toString());
        PlayerRecord byName = records.remove(nameKey(name));
        if (byId == null && byName == null) return;
        if (byId == null) {
            byName.uuid = id.toString();
            byName.name = name;
            records.put(byName.uuid, byName);
        } else {
            if (byName != null) merge(byId, byName);
            byId.name = name;
        }
        queueWrite();
    }

    private static void merge(PlayerRecord into, PlayerRecord from) {
        into.total += from.total;
        if (from.monthKey != null && from.monthKey.equals(into.monthKey)) into.month += from.month;
        if (from.weekKey != null && from.weekKey.equals(into.weekKey)) into.week += from.week;
        if (from.dayKey != null && from.dayKey.equals(into.dayKey)) into.day += from.day;
        into.bestStreak = Math.max(into.bestStreak, from.bestStreak);
        into.lastVote = Math.max(into.lastVote, from.lastVote);
        from.siteLast.forEach((site, at) -> into.siteLast.merge(site, at, Math::max));
        into.pending.addAll(from.pending);
    }

    public synchronized void queue(UUID id, String name, Pending pending) {
        findOrCreate(id, name).pending.add(pending);
        queueWrite();
    }

    /** Removes and returns everything waiting for the player. */
    public synchronized List<Pending> takePending(UUID id, String name) {
        PlayerRecord record = find(id, name);
        if (record == null || record.pending.isEmpty()) return List.of();
        List<Pending> out = new ArrayList<>(record.pending);
        record.pending.clear();
        queueWrite();
        return out;
    }

    /** The top {@code limit} players by {@code period}, highest first, ties by name. */
    public synchronized List<PlayerRecord> top(Period period, int limit, long now) {
        List<PlayerRecord> rolled = new ArrayList<>();
        for (PlayerRecord record : records.values()) {
            PlayerRecord copy = record.copy();
            roll(copy, now);
            rolled.add(copy);
        }
        ToIntFunction<PlayerRecord> score = switch (period) {
            case ALL -> r -> r.total;
            case MONTH -> r -> r.month;
            case WEEK -> r -> r.week;
            case DAY -> r -> r.day;
        };
        rolled.removeIf(r -> score.applyAsInt(r) <= 0);
        rolled.sort(Comparator.comparingInt(score).reversed()
                .thenComparing(r -> r.name == null ? "" : r.name.toLowerCase(Locale.ROOT)));
        return rolled.size() > limit ? new ArrayList<>(rolled.subList(0, limit)) : rolled;
    }

    /** Every total, as {@link #top} would rank them, for placeholders. */
    public synchronized int score(PlayerRecord record, Period period) {
        if (record == null) return 0;
        return switch (period) {
            case ALL -> record.total;
            case MONTH -> record.month;
            case WEEK -> record.week;
            case DAY -> record.day;
        };
    }

    public synchronized int size() {
        return records.size();
    }

    private void appendLog(long now, String service, String name, String address) {
        String line = Instant.ofEpochMilli(now) + "\t" + service.replace('\t', ' ') + "\t" + name + "\t"
                + (address == null ? "" : address.replace('\t', ' ')) + "\n";
        writer.execute(() -> {
            try {
                Files.write(log, line.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException failed) {
                warn.accept("Could not append to data/votes.log: " + failed.getMessage());
            }
        });
    }

    private void queueWrite() {
        if (!writeQueued.compareAndSet(false, true)) return;
        writer.execute(() -> {
            writeQueued.set(false);
            writeNow();
        });
    }

    private void writeNow() {
        Map<String, PlayerRecord> snapshot = new HashMap<>();
        synchronized (this) {
            records.forEach((key, value) -> snapshot.put(key, value.copy()));
        }
        Path temp = file.resolveSibling("players.json.tmp");
        try {
            try (Writer out = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                GSON.toJson(snapshot, out);
            }
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notAtomic) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException failed) {
            warn.accept("Could not save data/players.json: " + failed.getMessage());
        }
    }

    /** Writes what is pending and stops the writer thread. */
    public void close() {
        writer.execute(this::writeNow);
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
