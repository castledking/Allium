package codes.castled.allium.legacy;

import codes.castled.allium.portable.update.Release;
import codes.castled.allium.portable.update.ReleaseNotes;
import codes.castled.allium.portable.update.ReleaseVersion;
import codes.castled.allium.portable.update.UpdateHttp;
import codes.castled.allium.portable.update.UpdatePlatform;
import codes.castled.allium.portable.update.UpdateService;
import codes.castled.allium.portable.update.UpdateStager;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The updater on Minecraft 1.12.2-1.19.4: the same checks, notices and staging as on Paper, with the
 * changelog in chat. A downloaded {@code Allium-Legacy-<version>.jar} goes into the server's update
 * folder under the running JAR's name, which Spigot and Paper swap in at the next start. Addons are
 * Paper-only, so only the plugin itself is updated here.
 */
final class LegacyUpdates implements Listener {

    static final String NOTIFY = "allium.update.notify";
    static final String DOWNLOAD = "allium.update.download";
    static final String CHANGELOG = "allium.update.changelog";
    private static final String RELEASE_PAGE = "https://github\\.com/castledking/Allium/releases/tag/[A-Za-z0-9._+-]+";
    private static final String BAR = "&8&m                                        ";
    /** Chat keeps 100 lines; leave room for what was there. */
    private static final int MAX_CHAT_LINES = 60;
    private static final Pattern TAG = Pattern.compile(
            "<click:(run_command|suggest_command|open_url):([^>]*)>|</click>|<hover:show_text:'((?:[^'\\\\]|\\\\.)*)'>|</hover>");

    private final JavaPlugin plugin;
    private final LegacyConfigManager config;
    private final LegacyMessageManager messages;
    private final LegacyCommandManager commands;
    private final UpdateService service;
    private final ThreadPoolExecutor io;
    private final AtomicBoolean downloading = new AtomicBoolean();
    private volatile boolean check = true;
    private volatile boolean notifyStaff = true;
    private volatile boolean changelogOnJoin = true;
    private volatile boolean beta;
    private volatile boolean autoDownload;
    private volatile long intervalTicks = 6L * 72_000L;
    private volatile BukkitTask timer;
    private volatile String lastFailure;
    private volatile boolean closed;

    LegacyUpdates(JavaPlugin plugin, LegacyConfigManager config, LegacyMessageManager messages, LegacyCommandManager commands) {
        this.plugin = plugin;
        this.config = config;
        this.messages = messages;
        this.commands = commands;
        String version = plugin.getDescription().getVersion();
        this.service = new UpdateService(plugin.getDataFolder(), version, UpdatePlatform.LEGACY,
                new UpdateHttp("Allium-Updater/" + version + " (Legacy)"));
        this.io = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(8), runnable -> {
            Thread thread = new Thread(runnable, "Allium-Updates");
            thread.setDaemon(true);
            return thread;
        });
    }

    void enable() {
        readSettings();
        service.load();
        if (service.staged() == null) service.clearStaged();
        schedule(100L);
    }

    void reload() {
        boolean wasChecking = check;
        readSettings();
        if (check && !wasChecking) schedule(20L);
        else if (!check) cancel();
    }

    void disable() {
        closed = true;
        cancel();
        io.shutdownNow();
    }

    private void readSettings() {
        ConfigurationSection section = config.raw() == null ? null : config.raw().getConfigurationSection("updates");
        check = section == null || section.getBoolean("check", true);
        notifyStaff = section == null || section.getBoolean("notify", true);
        changelogOnJoin = section == null || section.getBoolean("changelog-on-join", true);
        beta = section != null && "beta".equalsIgnoreCase(section.getString("channel", "stable"));
        autoDownload = section != null && section.getBoolean("auto-download", false);
        double hours = section == null ? 6 : section.getDouble("check-interval-hours", 6);
        if (Double.isNaN(hours) || Double.isInfinite(hours)) hours = 6;
        intervalTicks = (long) (Math.max(1, Math.min(168, hours)) * 72_000L);
        String feed = section == null ? null : section.getString("feed-url", "");
        service.configure(feed == null || feed.trim().isEmpty() ? null : feed.trim(), beta);
    }

    private void cancel() {
        BukkitTask task = timer;
        timer = null;
        if (task != null) task.cancel();
    }

    private void schedule(long delayTicks) {
        cancel();
        BukkitScheduler scheduler = plugin.getServer().getScheduler();
        if (closed || !check || scheduler == null) return;
        timer = scheduler.runTaskTimerAsynchronously(plugin,
                () -> submit(() -> check(null), null), delayTicks, intervalTicks);
    }

    private void submit(Runnable work, CommandSender busy) {
        if (closed) return;
        try {
            io.execute(work);
        } catch (RejectedExecutionException full) {
            if (busy != null) reply(busy, () -> messages.send(busy, "core.update.download-busy", ""));
        }
    }

    private void check(CommandSender requester) {
        try {
            boolean changed = service.refresh();
            lastFailure = null;
            Release latest = service.latest();
            if (latest != null && (changed || requester != null) && service.staged() == null) {
                plugin.getLogger().info("Allium " + latest.version + " is available (this server runs " + service.current()
                        + "). Run /allium update download, or use the download button in game.");
            }
            if (requester != null) reply(requester, () -> notice(requester, latest, true));
            if (latest != null && autoDownload && service.staged() == null) stageLatest(null);
        } catch (IOException | RuntimeException failure) {
            String reason = reason(failure);
            if (requester == null && !reason.equals(lastFailure)) plugin.getLogger().warning("Could not check for Allium updates: " + reason);
            lastFailure = reason;
            if (requester != null) reply(requester, () -> messages.send(requester, "core.update.check-failed", "", "{reason}", reason));
        }
    }

    private static String reason(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.trim().isEmpty() ? failure.getClass().getSimpleName() : message;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        if (!notifyStaff && !changelogOnJoin) return;
        if (!player.hasPermission(NOTIFY) && !player.hasPermission(CHANGELOG)) return;
        BukkitScheduler scheduler = plugin.getServer().getScheduler();
        if (scheduler != null) scheduler.runTaskLater(plugin, () -> greet(player), 60L);
    }

    private void greet(Player player) {
        if (!player.isOnline()) return;
        String viewer = player.getUniqueId().toString();
        if (service.isMuted(viewer)) return;
        if (changelogOnJoin && player.hasPermission(CHANGELOG)) {
            UpdateService.Digest unreviewed = service.unreviewed(viewer);
            if (!unreviewed.isEmpty()) {
                showWhatsNew(player, unreviewed);
                return;
            }
        }
        if (notifyStaff && player.hasPermission(NOTIFY)) {
            Release latest = service.latest();
            if (latest != null || service.staged() != null) notice(player, latest, false);
        }
    }

    private void notice(CommandSender viewer, Release latest, boolean requested) {
        String staged = service.staged();
        if (staged != null) {
            interactive(viewer, "core.update.staged", "{release}", staged, "{restart}", restartButtons(viewer));
        } else if (latest != null) {
            String download = viewer.hasPermission(DOWNLOAD) ? messages.resolve("core.update.download-button", "") : "";
            interactive(viewer, "core.update.available", "{latest}", latest.version.toString(),
                    "{current}", service.current().toString(), "{download}", download);
        } else if (requested) {
            messages.send(viewer, "core.update.up-to-date", "", "{current}", service.current().toString());
        }
    }

    private String restartButtons(CommandSender viewer) {
        return canRestart(viewer) ? messages.resolve("core.update.restart-buttons", "") : "";
    }

    private boolean canRestart(CommandSender viewer) {
        return viewer instanceof Player && (viewer.hasPermission("allium.autorestart.now") || viewer.hasPermission("allium.admin"))
                && !commands.isDisabled("autorestart");
    }

    // --- /allium update ---

    void updateCommand(CommandSender sender, String[] args) {
        String action = args.length < 2 ? "status" : args[1].toLowerCase(Locale.ROOT);
        boolean manage = action.equals("download") || action.equals("rollback");
        if (!sender.hasPermission(manage ? DOWNLOAD : NOTIFY)) {
            messages.send(sender, "no-permission", "{prefix} &cYou don't have permission to use &f/{cmd}&c.", "{cmd}", "allium update");
            return;
        }
        if (action.equals("status")) {
            status(sender);
        } else if (action.equals("check")) {
            messages.send(sender, "core.update.checking", "");
            submit(() -> check(sender), sender);
        } else if (action.equals("download")) {
            stageLatest(sender);
        } else if (action.equals("rollback")) {
            rollback(sender);
        } else {
            LegacyUsageCards.invalid(sender, "/allium update [status|check|download|rollback]");
        }
    }

    private void status(CommandSender sender) {
        Release latest = service.latest();
        long checked = service.lastCheck();
        String staged = service.staged();
        messages.send(sender, "core.update.status", "",
                "{current}", service.current().toString(),
                "{platform}", service.platform().label,
                "{latest}", latest == null ? service.current().toString() : latest.version.toString(),
                "{channel}", beta ? "beta" : "stable",
                "{checked}", checked == 0 ? messages.resolve("core.update.never", "never") : ago(checked),
                "{staged}", staged == null ? "" : messages.resolve("core.update.status-staged", "", "{release}", staged));
        if (!check) messages.send(sender, "core.update.off", "");
    }

    static String ago(long millis) {
        long minutes = Math.max(0, (System.currentTimeMillis() - millis) / 60_000L);
        if (minutes < 1) return "just now";
        if (minutes < 120) return minutes + " min ago";
        if (minutes < 2 * 24 * 60) return (minutes / 60) + " h ago";
        return (minutes / (24 * 60)) + " days ago";
    }

    private void stageLatest(CommandSender requester) {
        if (!downloading.compareAndSet(false, true)) {
            if (requester != null) messages.send(requester, "core.update.download-busy", "");
            return;
        }
        try {
            io.execute(() -> {
                try {
                    download(requester);
                } finally {
                    downloading.set(false);
                }
            });
        } catch (RejectedExecutionException full) {
            downloading.set(false);
            if (requester != null) messages.send(requester, "core.update.download-busy", "");
        }
    }

    private void download(CommandSender requester) {
        if (service.releases().isEmpty()) {
            try {
                service.refresh();
            } catch (IOException | RuntimeException unreachable) {
                String reason = reason(unreachable);
                tell(requester, () -> messages.send(requester, "core.update.check-failed", "", "{reason}", reason));
                return;
            }
        }
        Release latest = service.latest();
        if (latest == null) {
            tell(requester, () -> messages.send(requester, "core.update.nothing-newer", ""));
            return;
        }
        String staged = service.staged();
        if (staged != null && latest.version.equals(ReleaseVersion.parse(staged))) {
            tell(requester, () -> notice(requester, latest, true));
            return;
        }
        String version = latest.version.toString();
        tell(requester, () -> messages.send(requester, "core.update.download-started", "", "{release}", version));
        UpdateHttp.Progress progress = requester instanceof Player ? progressBar((Player) requester, version) : null;
        File running = runningJar();
        File target = new File(updateFolder(), running.getName());
        UpdateStager.Outcome outcome = service.stage(latest, running, target, Collections.<UpdateStager.Extra>emptyList(), progress);
        if (outcome.ok) {
            plugin.getLogger().info("Allium " + version + " is downloaded to " + target + ". It installs at the next restart.");
            tell(requester, () -> interactive(requester, "core.update.downloaded",
                    "{release}", version, "{addons}", "", "{restart}", restartButtons(requester)));
        } else {
            plugin.getLogger().warning("The Allium " + version + " download failed: " + outcome.message);
            tell(requester, () -> messages.send(requester, "core.update.download-failed", "", "{reason}", outcome.message));
        }
    }

    private UpdateHttp.Progress progressBar(Player player, String version) {
        AtomicInteger shown = new AtomicInteger(-1);
        return (done, total) -> {
            if (total <= 0) return;
            int percent = (int) Math.min(100, done * 100 / total);
            int step = percent / 5;
            if (shown.getAndSet(step) == step) return;
            reply(player, () -> messages.sendActionBarUpdate(player, "core.update.download-progress",
                    "{release}", version, "{percent}", Integer.toString(percent)));
        };
    }

    private void rollback(CommandSender sender) {
        File running = runningJar();
        File target = new File(updateFolder(), running.getName());
        String staged = service.staged();
        if (staged != null) {
            try {
                Files.deleteIfExists(target.toPath());
            } catch (IOException failure) {
                messages.send(sender, "core.update.rollback-failed", "", "{reason}", reason(failure));
                return;
            }
            service.clearStaged();
            messages.send(sender, "core.update.cancelled", "", "{release}", staged, "{current}", service.current().toString());
            return;
        }
        UpdateStager.Outcome outcome = UpdateStager.rollback(service.dir(), running, target);
        if (outcome.ok) {
            plugin.getLogger().info(sender.getName() + " staged the previous Allium JAR for the next restart: " + target);
            messages.send(sender, "core.update.rolled-back", "", "{file}", running.getName());
        } else {
            messages.send(sender, "core.update.rollback-failed", "", "{reason}", outcome.message);
        }
    }

    private File updateFolder() {
        return plugin.getServer().getUpdateFolderFile();
    }

    private File runningJar() {
        File plugins = updateFolder().getParentFile();
        File source;
        try {
            source = new File(LegacyUpdates.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | RuntimeException unknown) {
            return new File(plugins, "Allium.jar");
        }
        File inPlugins = new File(plugins, source.getName());
        return inPlugins.isFile() ? inPlugins : source;
    }

    // --- /allium changelog ---

    void changelogCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission(CHANGELOG)) {
            messages.send(sender, "no-permission", "{prefix} &cYou don't have permission to use &f/{cmd}&c.", "{cmd}", "allium changelog");
            return;
        }
        String viewer = sender instanceof Player ? ((Player) sender).getUniqueId().toString() : "console";
        String action = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        if (action.equals("dismiss")) {
            service.markReviewed(viewer);
        } else if (action.equals("mute")) {
            service.mute(viewer);
            messages.send(sender, "core.changelog.muted", "");
        } else if (action.equals("new")) {
            UpdateService.Digest available = service.available();
            if (available.isEmpty()) messages.send(sender, "core.update.up-to-date", "", "{current}", service.current().toString());
            else showAvailable(sender, available);
        } else if (action.isEmpty()) {
            UpdateService.Digest unreviewed = service.unreviewed(viewer);
            UpdateService.Digest available = service.available();
            Release running = service.find(service.current().toString());
            if (!unreviewed.isEmpty()) showWhatsNew(sender, unreviewed);
            else if (!available.isEmpty()) showAvailable(sender, available);
            else if (running != null) showSingle(sender, running);
            else messages.send(sender, "core.changelog.none", "");
        } else {
            Release release = service.find(args[1]);
            if (release == null) messages.send(sender, "core.changelog.unknown", "", "{release}", args[1]);
            else showSingle(sender, release);
        }
    }

    private void showWhatsNew(CommandSender viewer, UpdateService.Digest digest) {
        List<String[]> buttons = downloadButtons(viewer);
        buttons.add(button("core.changelog.button-dismiss", null, "/allium changelog dismiss", null));
        buttons.add(button("core.changelog.button-mute", "core.changelog.button-mute-hover", "/allium changelog mute", null));
        addNotes(digest.releases.get(0), buttons);
        show(viewer, messages.resolve("core.changelog.title-new", "", "{release}", service.current().toString()), digest, buttons);
    }

    private void showAvailable(CommandSender viewer, UpdateService.Digest digest) {
        List<String[]> buttons = downloadButtons(viewer);
        addNotes(digest.releases.get(0), buttons);
        show(viewer, messages.resolve("core.changelog.title-available", "", "{release}", digest.releases.get(0).version.toString()), digest, buttons);
    }

    private void showSingle(CommandSender viewer, Release release) {
        List<String[]> buttons = new ArrayList<String[]>();
        addNotes(release, buttons);
        show(viewer, messages.resolve("core.changelog.title-release", "", "{release}", release.version.toString()),
                UpdateService.single(release), buttons);
    }

    private List<String[]> downloadButtons(CommandSender viewer) {
        List<String[]> out = new ArrayList<String[]>();
        String staged = service.staged();
        if (staged != null) {
            if (canRestart(viewer)) {
                String hover = messages.resolve("core.changelog.button-restart-hover", "", "{release}", staged);
                out.add(new String[]{messages.resolve("core.changelog.button-restart-soon", ""), hover, "/autorestart now 1m", null});
                out.add(new String[]{messages.resolve("core.changelog.button-restart-later", ""), hover, "/autorestart now 5m", null});
            }
            return out;
        }
        Release latest = service.latest();
        if (latest != null && viewer.hasPermission(DOWNLOAD)) {
            out.add(new String[]{messages.resolve("core.changelog.button-download", "", "{release}", latest.version.toString()),
                    messages.resolve("core.changelog.button-download-hover", ""), "/allium update download", null});
        }
        return out;
    }

    private String[] button(String labelKey, String hoverKey, String command, String url) {
        return new String[]{messages.resolve(labelKey, ""), hoverKey == null ? null : messages.resolve(hoverKey, ""), command, url};
    }

    private void addNotes(Release release, List<String[]> buttons) {
        if (release.pageUrl != null && release.pageUrl.matches(RELEASE_PAGE)) {
            buttons.add(new String[]{messages.resolve("core.changelog.button-notes", ""),
                    messages.resolve("core.changelog.button-notes-hover", ""), null, release.pageUrl});
        }
    }

    /** The changelog in chat: a rule, the title, each release's notes, a row of buttons and a rule. */
    private void show(CommandSender viewer, String title, UpdateService.Digest digest, List<String[]> buttons) {
        List<String> lines = new ArrayList<String>();
        for (Release release : digest.releases) {
            if (!lines.isEmpty()) lines.add(" ");
            String header = release.date().isEmpty() ? "core.changelog.release-header-undated" : "core.changelog.release-header";
            lines.add(color(messages.resolve(header, "&dAllium {release}", "{release}", release.version.toString(), "{date}", release.date())));
            String subtitle = subtitle(release.title);
            if (!subtitle.isEmpty()) lines.add(ChatColor.DARK_GRAY + "" + ChatColor.ITALIC + subtitle);
            for (ReleaseNotes.Block block : ReleaseNotes.parse(release.body, UpdatePlatform.LEGACY)) lines.add(line(block));
        }
        if (digest.omitted > 0) {
            lines.add(color(messages.resolve("core.changelog.omitted", "", "{count}", Integer.toString(digest.omitted))));
        }
        if (lines.size() > MAX_CHAT_LINES) {
            lines = new ArrayList<String>(lines.subList(0, MAX_CHAT_LINES));
            lines.add(ChatColor.DARK_GRAY + "…");
        }
        viewer.sendMessage(color(BAR));
        viewer.sendMessage(color(title));
        for (String line : lines) viewer.sendMessage(line);
        StringBuilder row = new StringBuilder();
        for (String[] button : buttons) {
            if (row.length() > 0) row.append(' ');
            String click = button[2] != null ? "<click:run_command:" + button[2] + ">" : "<click:open_url:" + button[3] + ">";
            String hover = button[1] == null ? "" : "<hover:show_text:'" + button[1].replace("'", "\\'") + "'>";
            row.append(click).append(hover).append("&8[").append(button[0]).append("&8]").append(button[1] == null ? "" : "</hover>").append("</click>");
        }
        if (row.length() > 0) sendMarkup(viewer, row.toString());
        viewer.sendMessage(color(BAR));
    }

    static String subtitle(String title) {
        if (title == null) return "";
        for (String dash : new String[]{" — ", " – ", " - "}) {
            int at = title.indexOf(dash);
            if (at >= 0) {
                StringBuilder out = new StringBuilder();
                String rest = title.substring(at + dash.length());
                for (int i = 0; i < rest.length() && out.length() < 160; i++) {
                    char c = rest.charAt(i);
                    if (c != '§' && !Character.isISOControl(c)) out.append(c);
                }
                return out.toString().trim();
            }
        }
        return "";
    }

    /** One block of release notes; its text stays literal (no colour codes from the notes). */
    static String line(ReleaseNotes.Block block) {
        ChatColor base;
        StringBuilder out = new StringBuilder();
        switch (block.kind) {
            case HEADING:
                base = ChatColor.GOLD;
                break;
            case BULLET:
                base = ChatColor.WHITE;
                for (int i = 0; i < block.depth; i++) out.append("  ");
                out.append(ChatColor.DARK_GRAY).append(block.depth == 0 ? "• " : "◦ ");
                break;
            default:
                base = ChatColor.GRAY;
        }
        for (ReleaseNotes.Span span : block.spans) {
            if (span.code) out.append(ChatColor.AQUA);
            else if (span.bold) out.append(ChatColor.YELLOW).append(ChatColor.BOLD);
            else {
                out.append(base);
                if (block.kind == ReleaseNotes.Kind.HEADING) out.append(ChatColor.BOLD);
            }
            out.append(span.text);
        }
        return out.toString();
    }

    private static String color(String text) {
        return LegacyCompat.color(text);
    }

    /** Sends a language line that may carry click and hover tags. */
    private void interactive(CommandSender viewer, String key, String... replacements) {
        String text = messages.resolve(key, "", replacements);
        for (String line : text.split("\n", -1)) sendMarkup(viewer, line);
        if (viewer instanceof Player) messages.playSound((Player) viewer, key);
    }

    private void sendMarkup(CommandSender viewer, String markup) {
        if (!TAG.matcher(markup).find() || !LegacyCompat.sendJson(viewer, json(markup))) {
            viewer.sendMessage(color(TAG.matcher(markup).replaceAll("")));
        }
    }

    /**
     * Turns {@code <click:run_command:...>}, {@code <click:open_url:...>} and
     * {@code <hover:show_text:'...'>} tags into chat JSON; text keeps its colour codes, carried
     * across tags so a closing tag does not reset the colour.
     */
    static String json(String markup) {
        StringBuilder out = new StringBuilder("[\"\"");
        Matcher matcher = TAG.matcher(markup);
        String clickAction = null;
        String clickValue = null;
        String hover = null;
        String carried = "";
        int at = 0;
        while (true) {
            boolean found = matcher.find();
            String text = markup.substring(at, found ? matcher.start() : markup.length());
            if (!text.isEmpty()) {
                String colored = LegacyCompat.color(text);
                if (!colored.startsWith("§")) colored = carried + colored;
                carried = ChatColor.getLastColors(colored);
                out.append(",{\"text\":").append(quote(colored));
                if (clickAction != null) {
                    out.append(",\"clickEvent\":{\"action\":").append(quote(clickAction)).append(",\"value\":").append(quote(clickValue)).append('}');
                }
                if (hover != null) {
                    out.append(",\"hoverEvent\":{\"action\":\"show_text\",\"value\":").append(quote(LegacyCompat.color(hover))).append('}');
                }
                out.append('}');
            }
            if (!found) break;
            String tag = matcher.group();
            if (matcher.group(1) != null) {
                clickAction = matcher.group(1);
                clickValue = matcher.group(2);
            } else if (matcher.group(3) != null) {
                hover = matcher.group(3).replace("\\'", "'");
            } else if (tag.equals("</click>")) {
                clickAction = null;
                clickValue = null;
            } else {
                hover = null;
            }
            at = matcher.end();
        }
        return out.append(']').toString();
    }

    static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c == '\n') out.append("\\n");
            else if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }

    private void tell(CommandSender requester, Runnable task) {
        if (requester != null) reply(requester, task);
    }

    private void reply(CommandSender viewer, Runnable task) {
        BukkitScheduler scheduler = plugin.getServer().getScheduler();
        if (closed || scheduler == null) return;
        try {
            scheduler.runTask(plugin, () -> {
                if (!(viewer instanceof Player) || ((Player) viewer).isOnline()) task.run();
            });
        } catch (IllegalStateException | IllegalArgumentException disabled) {
            // The plugin is disabling; there is no one left to tell.
        }
    }
}
