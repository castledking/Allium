package codes.castled.allium.alert;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.message.Messages;
import codes.castled.allium.messaging.UntrustedText;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.text.TextSender;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** The shared, server-local staff inbox. Only live notifications retain a session guard. */
public final class StaffAlerts implements AutoCloseable {
    public static final String PERMISSION = "allium.core.alerts";
    private static final int PAGE_SIZE = 8;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private record Notice(AlertHistory.Entry entry, BooleanSupplier active) {}

    private final PluginStart plugin;
    private final TaskScheduler scheduler;
    private final AlertHistory history;
    private final ArrayDeque<Notice> pending = new ArrayDeque<>();
    private volatile boolean closed;

    public StaffAlerts(PluginStart plugin) {
        this.plugin = plugin;
        scheduler = plugin.getScheduler();
        history = new AlertHistory(plugin.getDataFolder().toPath().resolve("staff-alerts.tsv"),
                scheduler.boundedPool("Allium-Alerts", 1, 1), plugin.logger()::warning);
    }

    /** Called on any thread. Persist accepted notices even if the addon disconnects before delivery. */
    public synchronized void post(String source, String message, BooleanSupplier active) {
        if (closed || !active.getAsBoolean()) return;
        var entry = history.record(source, message);
        if (entry == null) return;
        if (pending.size() == AlertHistory.LIMIT) pending.removeFirst();
        pending.addLast(new Notice(entry, active));
        if (pending.size() == 1) {
            try {
                if (scheduler.runOnServer(this::dispatch) == TaskHandle.NONE) pending.clear();
            } catch (IllegalPluginAccessException disabling) {
                pending.clear();
            }
        }
    }

    private void dispatch() {
        List<Notice> batch;
        synchronized (this) {
            if (closed) return;
            batch = List.copyOf(pending);
            pending.clear();
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            UtilitySupport.onOwner(plugin, player, () -> {
                if (closed || !player.isOnline() || !player.hasPermission(PERMISSION)) return;
                var live = batch.stream().filter(n -> n.active.getAsBoolean()).toList();
                if (live.size() > 4) {
                    plugin.getMessageManager().send(player, Messages.STAFF_ALERTS_BATCH, "{count}", Integer.toString(live.size()));
                } else {
                    for (var notice : live) line(player, Messages.STAFF_ALERTS_LIVE, notice.entry);
                }
            });
        }
    }

    public static boolean canRead(CommandSender sender) {
        return (sender instanceof Player || sender instanceof ConsoleCommandSender || sender instanceof RemoteConsoleCommandSender)
                && sender.hasPermission(PERMISSION);
    }

    public int pages() {
        return pages(history.size());
    }

    private static int pages(int size) {
        return Math.max(1, (size + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    /** Called directly from the command on the sender's owner. */
    public void show(CommandSender sender, int page) {
        if (closed || !canRead(sender)) return;
        var messages = plugin.getMessageManager();
        var rows = history.snapshot();
        int pages = pages(rows.size());
        if (page < 1 || page > pages) {
            messages.send(sender, Messages.STAFF_ALERTS_PAGE, "{pages}", Integer.toString(pages));
        } else if (rows.isEmpty()) {
            messages.send(sender, Messages.STAFF_ALERTS_EMPTY);
        } else {
            messages.send(sender, Messages.STAFF_ALERTS_HEADER, "{page}", Integer.toString(page), "{pages}", Integer.toString(pages));
            int start = (page - 1) * PAGE_SIZE;
            for (var row : rows.subList(start, Math.min(rows.size(), start + PAGE_SIZE))) {
                line(sender, Messages.STAFF_ALERTS_ROW, row);
            }
        }
    }

    private void line(CommandSender sender, Messages key, AlertHistory.Entry entry) {
        var messages = plugin.getMessageManager();
        String template = messages.resolveFor(sender, key, "{source}", entry.source(), "{time}", TIME.format(entry.time()));
        TextSender.sendLiteral(sender, UntrustedText.insert(template, UntrustedText.parse(entry.message(), UntrustedText.Allow.NONE)));
        if (sender instanceof Player player) messages.playSoundIfPresent(player, key);
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            pending.clear();
        }
        history.close();
    }
}
