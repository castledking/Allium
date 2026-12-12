package codes.castled.allium.voting;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * One chat line per voter instead of one per vote: the first vote starts a wait of
 * {@code delay-seconds}, later votes in that wait add to the count, and when it ends everyone sees
 * {@code &6Steve &ehas voted &64 &etimes!}. {@code %player%}, {@code %votecount%} (or {@code %votes%})
 * and {@code %times%} (the word for one or several) fill the message.
 */
public final class DelayedBroadcast {
    /** The settings under {@code delayed-broadcast} in config.yml. */
    public record Settings(boolean enabled, long delaySeconds, String message, String once, String several) {
        public static Settings read(VoteSettings section) {
            return new Settings(section.bool("enabled", section.bool("Enabled", true)), Math.max(0, section.longValue("delay-seconds", section.longValue("DelaySeconds", 120))),
                    section.string("message", section.string("Message", "&a⬆ &6%player% &ehas voted &6%votecount% &e%times%! &6/vote")),
                    section.string("time-word", "time"), section.string("times-word", "times"));
        }
    }

    private static final class Waiting {
        final String name;
        int votes;
        ScheduledFuture<?> task;

        Waiting(String name) {
            this.name = name;
        }
    }

    private final Settings settings;
    private final ScheduledExecutorService timer;
    private final Consumer<String> broadcast;
    private final Map<String, Waiting> waiting = new LinkedHashMap<>();

    public DelayedBroadcast(Settings settings, ScheduledExecutorService timer, Consumer<String> broadcast) {
        this.settings = settings;
        this.timer = timer;
        this.broadcast = broadcast;
    }

    public boolean enabled() {
        return settings.enabled();
    }

    /** Counts a vote by {@code name}; the first in a wait schedules the line. */
    public synchronized void voted(String name) {
        if (!settings.enabled()) return;
        String key = name.toLowerCase(Locale.ROOT);
        Waiting entry = waiting.get(key);
        if (entry == null) {
            entry = new Waiting(name);
            waiting.put(key, entry);
            Waiting scheduled = entry;
            entry.task = timer.schedule(() -> fire(key, scheduled), settings.delaySeconds(), TimeUnit.SECONDS);
        }
        entry.votes++;
    }

    private void fire(String key, Waiting entry) {
        int votes;
        synchronized (this) {
            if (waiting.get(key) != entry) return;
            waiting.remove(key);
            votes = entry.votes;
        }
        broadcast.accept(format(entry.name, votes));
    }

    String format(String name, int votes) {
        String count = String.valueOf(votes);
        return settings.message().replace("%player%", name).replace("%votecount%", count).replace("%votes%", count)
                .replace("%times%", votes == 1 ? settings.once() : settings.several());
    }

    /** Sends every waiting line now, for a reload or shutdown. */
    public void flush() {
        Map<String, Waiting> pending;
        synchronized (this) {
            pending = new LinkedHashMap<>(waiting);
            waiting.clear();
        }
        for (Waiting entry : pending.values()) {
            if (entry.task != null) entry.task.cancel(false);
            broadcast.accept(format(entry.name, entry.votes));
        }
    }

    /** How many voters are waiting for their line, for /votes status. */
    public synchronized int waitingCount() {
        return waiting.size();
    }
}
