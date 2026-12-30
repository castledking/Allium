package codes.castled.servermanager.watch;

import codes.castled.allium.api.AddonConnection;
import codes.castled.allium.scheduler.TaskHandle;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Read-only GitHub watches. The addon owns its configuration and notification history only. */
public final class UpstreamWatches implements AutoCloseable {
    private static final String USAGE = "/sm watch status [id] | check [id] | ack <id>";
    private final JavaPlugin plugin;
    private final AddonConnection connection;
    private final Consumer<String> alert;
    private final GitHub github;
    private final Path config;
    private final Path history;
    private final AtomicBoolean checking = new AtomicBoolean();
    private volatile Session session;
    private ThreadPoolExecutor worker;
    private TaskHandle timer = TaskHandle.NONE;
    private boolean closed;

    /** Swapping this object invalidates in-flight replies, comparisons and alert callbacks together. */
    private static final class Session {
        final Map<String, Watch> watches;
        volatile WatchState state;

        Session(Map<String, Watch> watches, WatchState previous) {
            this.watches = watches;
            this.state = previous.configured(watches);
        }
    }

    public UpstreamWatches(JavaPlugin plugin, AddonConnection connection, Consumer<String> alert) {
        this(plugin, connection, alert, GitHub::request);
    }

    UpstreamWatches(JavaPlugin plugin, AddonConnection connection, Consumer<String> alert, GitHub.Fetch fetch) {
        this.plugin = plugin;
        this.connection = connection;
        this.alert = alert;
        this.github = new GitHub(fetch);
        this.config = plugin.getDataFolder().toPath().resolve("watches.yml");
        this.history = config.resolveSibling("watch-state.json");
    }

    public synchronized void start() {
        if (closed || session != null) throw new IllegalStateException("Watch service already started or closed");
        if (Files.notExists(config)) plugin.saveResource("watches.yml", false);
        Session initial = new Session(Watch.load(config), WatchState.read(history));
        worker = connection.scheduler().boundedPool("ServerManager-Watches", 1, 16);
        session = initial;
        try {
            timer = connection.scheduler().repeatOnServer(this::tick, ThreadLocalRandom.current().nextLong(5000, 30001), 30000);
        } catch (RuntimeException failed) {
            session = null;
            worker.shutdownNow();
            throw failed;
        }
    }

    public void reload() {
        reload(() -> false);
    }

    public synchronized boolean reload(java.util.function.BooleanSupplier applySettings) {
        if (session == null) throw new IllegalStateException("Watch service is not running");
        var next = new Session(Watch.load(config), session.state);
        boolean restart = applySettings.getAsBoolean();
        session = next;
        return restart;
    }

    @Override
    public synchronized void close() {
        closed = true;
        session = null;
        timer.cancel();
        if (worker != null) worker.shutdownNow();
    }

    private boolean tick() {
        Session current = session;
        if (current == null) return false;
        long now = System.currentTimeMillis();
        if (current.state.blockedUntil() <= now && current.state.watches().values().stream().anyMatch(e -> e.next() <= now)) {
            check(current, null, null);
        }
        return true;
    }

    public List<String> complete(String[] args) {
        Session current = session;
        if (current == null || args.length > 2) return List.of();
        List<String> verbs = List.of("status", "check", "ack");
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        if (args.length < 2) return verbs.stream().filter(v -> v.startsWith(prefix)).toList();
        if (!verbs.contains(args[0].toLowerCase(Locale.ROOT))) return List.of();
        return current.watches.keySet().stream().filter(id -> id.startsWith(prefix)).toList();
    }

    public void command(CommandSender sender, String[] args) {
        Session current = session;
        if (current == null) return;
        String verb = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        if (args.length > 2 || !List.of("status", "check", "ack").contains(verb) || verb.equals("ack") && args.length != 2) {
            reply(current, sender, USAGE);
            return;
        }
        if (current.watches.isEmpty()) {
            reply(current, sender, "No upstream watches configured. Add mcgit.watches in watches.yml, then use /sm reload.");
            return;
        }
        Watch watch = args.length == 2 ? current.watches.get(args[1].toLowerCase(Locale.ROOT)) : null;
        if (args.length == 2 && watch == null) {
            reply(current, sender, "Unknown watch. Use /sm watch status to list watches.");
            return;
        }
        switch (verb) {
            case "status" -> {
                if (watch == null) current.watches.values().forEach(w -> status(current, sender, w, false));
                else status(current, sender, watch, true);
            }
            case "check" -> check(current, sender, watch);
            case "ack" -> acknowledge(current, sender, watch);
        }
    }

    private void check(Session current, CommandSender sender, Watch selected) {
        long blocked = current.state.blockedUntil();
        if (blocked > System.currentTimeMillis()) {
            reply(current, sender, "GitHub rate limited checks until " + Instant.ofEpochMilli(blocked));
            return;
        }
        if (!checking.compareAndSet(false, true)) {
            reply(current, sender, "A watch check is already running.");
            return;
        }
        try {
            worker.execute(() -> {
                try {
                    for (Watch watch : current.watches.values()) {
                        if (session != current) return;
                        if (selected != null && watch != selected) continue;
                        WatchState.Entry entry = current.state.watches().get(watch.id());
                        if (sender == null && entry.next() > System.currentTimeMillis()) continue;
                        poll(current, watch, entry);
                        if (sender != null) status(current, sender, watch, selected != null);
                        if (current.state.blockedUntil() > System.currentTimeMillis()) {
                            reply(current, sender, "GitHub rate limited checks until " + Instant.ofEpochMilli(current.state.blockedUntil()));
                            break;
                        }
                    }
                } finally {
                    checking.set(false);
                }
            });
            reply(current, sender, "Checking upstream on GitHub…");
        } catch (RejectedExecutionException busy) {
            checking.set(false);
            reply(current, sender, "The watch queue is busy. Try again shortly.");
        }
    }

    private void poll(Session current, Watch watch, WatchState.Entry previous) {
        long blocked = 0;
        WatchState.Entry next;
        String notice = null;
        try {
            Comparison result = github.check(watch, previous.seen());
            if (session != current) return;
            if (previous.needsNotice(result)) notice = result.notice(watch);
            next = previous.success(watch, result, System.currentTimeMillis(), notice != null);
        } catch (IOException failure) {
            long now = System.currentTimeMillis();
            if (failure instanceof GitHub.RateLimited limit) {
                blocked = Math.max(limit.until, now + (60_000L << Math.min(6, previous.failures())));
            }
            next = previous.failed(failure.getMessage() == null ? "Check failed" : failure.getMessage(), now, blocked);
            if (previous.failures() == 0 && session == current) plugin.getLogger().warning("Watch " + watch.id() + " failed: " + next.error());
        }
        save(current, current.state.with(watch.id(), next, blocked), notice);
    }

    private void acknowledge(Session current, CommandSender sender, Watch watch) {
        WatchState.Entry shown = current.state.watches().get(watch.id());
        if (shown.seen() == null || !shown.seen().pending()) {
            reply(current, sender, "There is no pending upstream change for " + watch.id() + ".");
            return;
        }
        try {
            worker.execute(() -> {
                if (session != current) return;
                WatchState.Entry latest = current.state.watches().get(watch.id());
                if (!shown.seen().head().equals(latest.seen().head())) {
                    reply(current, sender, "The upstream head changed. Review /sm watch status " + watch.id() + " again.");
                    return;
                }
                boolean saved = save(current, current.state.with(watch.id(), latest.acknowledge(), current.state.blockedUntil()), null);
                reply(current, sender, saved ? "Acknowledged " + watch.id() + ". The merge remains pending."
                        : "Could not save the acknowledgement. Check the server log.");
            });
        } catch (RejectedExecutionException busy) {
            reply(current, sender, "The watch queue is busy. Try again shortly.");
        }
    }

    // The API accepts plain alerts from any thread and dispatches them on the server.
    // Publish the result and notification together so close/reload cannot race a late callback.
    private synchronized boolean save(Session current, WatchState update, String notice) {
        if (session != current) return false;
        if (notice != null) {
            try {
                alert.accept(notice);
            } catch (RuntimeException failed) {
                plugin.getLogger().warning("Could not deliver watch alert: " + failed.getMessage());
                return false;
            }
        }
        current.state = update;
        try {
            update.write(history);
            return true;
        } catch (IOException error) {
            plugin.getLogger().warning("Cannot save watch-state.json. Using in-memory history: " + error.getMessage());
            return false;
        }
    }

    private void status(Session current, CommandSender sender, Watch watch, boolean details) {
        WatchState.Entry state = current.state.watches().get(watch.id());
        Comparison seen = state.seen();
        String summary = seen == null ? "not checked yet" : seen.summary(watch);
        if (seen == null && watch.fork() == null && watch.incorporated().isEmpty()) summary += " · unknown base";
        if (seen == null && watch.dirty()) summary += " · dirty snapshot";
        if (seen != null && seen.pending()) {
            summary += seen.head().equals(state.acknowledged()) ? " · acknowledged, merge pending" : " · pending";
        }
        if (state.failures() > 0) {
            summary += " · stale (" + state.error() + "), retry " + Instant.ofEpochMilli(state.next());
        }
        reply(current, sender, watch.id() + " · " + summary);
        if (!details) return;
        String origin = watch.source().repo() + " " + watch.source().kind() + " " + watch.source().ref();
        reply(current, sender, origin + (watch.fork() == null ? " · snapshot " + watch.path() + " " + watch.commit()
                : " · fork " + watch.fork().repo() + " " + watch.fork().ref()));
        if (watch.fork() == null && !watch.incorporated().isEmpty()) {
            reply(current, sender, "Incorporated upstream commit " + watch.incorporated());
        }
        if (!watch.notes().isEmpty()) reply(current, sender, "Notes · " + watch.notes());
        if (!state.notified().isEmpty()) reply(current, sender, "Last notified head " + state.notified());
        if (state.next() > 0) reply(current, sender, "Next poll " + Instant.ofEpochMilli(state.next()));
        if (seen == null) return;
        reply(current, sender, "Last good check " + Instant.ofEpochMilli(state.checked()) + " · " + seen.link(watch));
        if (!seen.files().isEmpty()) reply(current, sender, "Changed files (" + seen.fileCount()
                + (seen.fileCount() == 300 ? "+" : "") + ") · " + String.join(", ", seen.files()));
        if (!seen.overlaps().isEmpty()) reply(current, sender, "Overlapping local patches · " + String.join(", ", seen.overlaps()));
    }

    private void reply(Session current, CommandSender sender, String message) {
        if (sender == null || current != session) return;
        connection.onOwner(sender, () -> {
            if (session == current) sender.sendMessage(message);
        });
    }
}
