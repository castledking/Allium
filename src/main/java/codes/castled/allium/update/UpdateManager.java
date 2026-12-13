package codes.castled.allium.update;

import codes.castled.allium.PluginStart;
import codes.castled.allium.addon.AddonCatalog;
import codes.castled.allium.addon.AddonManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.portable.update.Release;
import codes.castled.allium.portable.update.ReleaseVersion;
import codes.castled.allium.portable.update.UpdateHttp;
import codes.castled.allium.portable.update.UpdatePlatform;
import codes.castled.allium.portable.update.UpdateService;
import codes.castled.allium.portable.update.UpdateStager;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Allium's updater on Paper and Spigot: checks GitHub for releases, tells staff with
 * {@value #NOTIFY} when one is out, opens the changelog once per release after an update, and
 * downloads a new release (with the installed official addons) for the next restart.
 *
 * <p>The new JAR is staged in the server's update folder under the running JAR's file name, which
 * Spigot and Paper swap in at the next start. Addons wait in {@code updates/staged-addons/} and
 * move into {@code addons/} when the new version starts ({@link #installStagedAddons}).</p>
 */
public final class UpdateManager implements Listener, AutoCloseable {

    public static final String NOTIFY = "allium.update.notify";
    public static final String DOWNLOAD = "allium.update.download";
    public static final String CHANGELOG = "allium.update.changelog";
    private static final String RELEASE_PAGE = "https://github\\.com/castledking/Allium/releases/tag/[A-Za-z0-9._+-]+";

    record Settings(boolean check, boolean notifyStaff, boolean changelogOnJoin, boolean beta, long intervalMillis,
                    boolean autoDownload, String feedUrl) {
        static final Settings DEFAULTS = new Settings(true, true, true, false, Duration.ofHours(6).toMillis(), false, null);

        static Settings read(ConfigurationSection root) {
            ConfigurationSection section = root == null ? null : root.getConfigurationSection("updates");
            if (section == null) return DEFAULTS;
            double hours = section.getDouble("check-interval-hours", 6);
            if (!Double.isFinite(hours)) hours = 6;
            long interval = (long) (Math.max(1, Math.min(168, hours)) * 3_600_000L);
            String feed = section.getString("feed-url", "");
            return new Settings(section.getBoolean("check", true), section.getBoolean("notify", true),
                    section.getBoolean("changelog-on-join", true),
                    "beta".equalsIgnoreCase(section.getString("channel", "stable")), interval,
                    section.getBoolean("auto-download", false), feed == null || feed.isBlank() ? null : feed.trim());
        }
    }

    private final PluginStart plugin;
    private final UpdateService service;
    private final ThreadPoolExecutor io;
    private final AtomicBoolean downloading = new AtomicBoolean();
    private final AtomicInteger checkGeneration = new AtomicInteger();
    private volatile Settings settings = Settings.DEFAULTS;
    private volatile TaskHandle nextCheck = TaskHandle.NONE;
    private volatile String lastFailure;
    private volatile boolean closed;

    public UpdateManager(PluginStart plugin) {
        this.plugin = plugin;
        String version = plugin.getDescription().getVersion();
        this.service = new UpdateService(plugin.getDataFolder(), version, UpdatePlatform.PAPER,
                new UpdateHttp("Allium-Updater/" + version + " (Paper)"));
        this.io = plugin.getScheduler().boundedPool("Allium-Updates", 1, 8);
    }

    public UpdateService service() {
        return service;
    }

    /** Loads the cache and schedules the first check a few seconds after startup. */
    public void start() {
        applySettings(Settings.read(plugin.getConfig()));
        service.load();
        // A staged version that is no longer newer was installed by this start (or replaced by hand).
        if (service.staged() == null) service.clearStaged();
        scheduleCheck(5_000L);
    }

    /** Applies {@code updates} from a reloaded config.yml. */
    public void reload(ConfigurationSection root) {
        boolean wasChecking = settings.check();
        applySettings(Settings.read(root));
        if (settings.check() && !wasChecking) scheduleCheck(1_000L);
        else if (!settings.check()) cancelChecks();
    }

    private void applySettings(Settings next) {
        settings = next;
        service.configure(next.feedUrl(), next.beta());
    }

    @Override
    public void close() {
        closed = true;
        cancelChecks();
        io.shutdownNow();
    }

    private void cancelChecks() {
        checkGeneration.incrementAndGet();
        nextCheck.cancel();
        nextCheck = TaskHandle.NONE;
    }

    private void scheduleCheck(long delayMillis) {
        if (closed || !settings.check()) return;
        int generation = checkGeneration.incrementAndGet();
        nextCheck.cancel();
        nextCheck = plugin.getScheduler().runAsyncLater(() -> submit(() -> {
            if (generation != checkGeneration.get() || closed) return;
            try {
                check(null);
            } finally {
                if (generation == checkGeneration.get()) scheduleCheck(settings.intervalMillis());
            }
        }, null), delayMillis);
    }

    /** Runs blocking work on the updater's pool; {@code busy} hears if the pool is full. */
    private void submit(Runnable work, CommandSender busy) {
        if (closed) return;
        try {
            io.execute(work);
        } catch (RejectedExecutionException full) {
            if (busy != null) reply(busy, () -> plugin.getMessageManager().send(busy, Messages.UPDATE_DOWNLOAD_BUSY));
        }
    }

    /** Fetches the feed (blocking). {@code requester}, if any, gets the result. */
    private void check(CommandSender requester) {
        try {
            boolean changed = service.refresh();
            lastFailure = null;
            Release latest = service.latest();
            if (latest != null && (changed || requester != null) && service.staged() == null) {
                plugin.logger().info("Allium " + latest.version + " is available (this server runs " + service.current()
                        + "). Run /allium update download, or use the download button in game.");
            }
            if (requester != null) reply(requester, () -> notice(requester, latest, true));
            if (latest != null && settings.autoDownload() && service.staged() == null) stageLatest(null);
        } catch (IOException | RuntimeException failure) {
            String reason = reason(failure);
            if (requester == null && !reason.equals(lastFailure)) plugin.logger().warning("Could not check for Allium updates: " + reason);
            lastFailure = reason;
            if (requester != null) reply(requester, () -> plugin.getMessageManager().send(requester, Messages.UPDATE_CHECK_FAILED, "{reason}", reason));
        }
    }

    private static String reason(Throwable failure) {
        return failure.getMessage() == null || failure.getMessage().isBlank() ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Settings current = settings;
        if (!current.notifyStaff() && !current.changelogOnJoin()) return;
        if (!player.hasPermission(NOTIFY) && !player.hasPermission(CHANGELOG)) return;
        BukkitServerThread.runFor(plugin.bukkitPlugin(), plugin.getScheduler(), player, () -> greet(player), () -> {}, 3_000L);
    }

    private void greet(Player player) {
        if (!player.isOnline()) return;
        String viewer = player.getUniqueId().toString();
        if (service.isMuted(viewer)) return;
        Settings current = settings;
        if (current.changelogOnJoin() && player.hasPermission(CHANGELOG)) {
            UpdateService.Digest unreviewed = service.unreviewed(viewer);
            if (!unreviewed.isEmpty()) {
                ChangelogScreens.show(player, whatsNew(player, unreviewed), plugin.getLogger());
                return;
            }
        }
        if (current.notifyStaff() && player.hasPermission(NOTIFY)) {
            Release latest = service.latest();
            if (latest != null || service.staged() != null) notice(player, latest, false);
        }
    }

    /** The one-line notice: a downloaded release, a newer one, or (when asked) none. */
    private void notice(CommandSender viewer, Release latest, boolean requested) {
        String staged = service.staged();
        if (staged != null) {
            plugin.getMessageManager().sendInteractive(viewer, Messages.UPDATE_STAGED, "{release}", staged, "{restart}", restartButtons(viewer));
        } else if (latest != null) {
            String download = viewer.hasPermission(DOWNLOAD) ? text(Messages.UPDATE_DOWNLOAD_BUTTON) : "";
            plugin.getMessageManager().sendInteractive(viewer, Messages.UPDATE_AVAILABLE, "{latest}", latest.version.toString(),
                    "{current}", service.current().toString(), "{download}", download);
        } else if (requested) {
            plugin.getMessageManager().send(viewer, Messages.UPDATE_UP_TO_DATE, "{current}", service.current().toString());
        }
    }

    private String restartButtons(CommandSender viewer) {
        return canRestart(viewer) ? text(Messages.UPDATE_RESTART_BUTTONS) : "";
    }

    private boolean canRestart(CommandSender viewer) {
        return viewer instanceof Player && viewer.hasPermission("allium.autorestart.now")
                && !plugin.getCommandManager().getFamilyPolicy().isDisabled("autorestart");
    }

    // --- /allium update ---

    public void updateCommand(CommandSender sender, String[] args) {
        String action = args.length < 2 ? "status" : args[1].toLowerCase(Locale.ROOT);
        boolean manage = action.equals("download") || action.equals("rollback");
        if (!sender.hasPermission(manage ? DOWNLOAD : NOTIFY)) {
            plugin.getMessageManager().send(sender, Messages.NO_PERMISSION);
            return;
        }
        switch (action) {
            case "status" -> status(sender);
            case "check" -> {
                plugin.getMessageManager().send(sender, Messages.UPDATE_CHECKING);
                submit(() -> check(sender), sender);
            }
            case "download" -> stageLatest(sender);
            case "rollback" -> rollback(sender);
            default -> plugin.getMessageManager().send(sender, Messages.INVALID_ARGS, "{usage}", "/allium update [status|check|download|rollback]");
        }
    }

    private void status(CommandSender sender) {
        Release latest = service.latest();
        long checked = service.lastCheck();
        String staged = service.staged();
        plugin.getMessageManager().send(sender, Messages.UPDATE_STATUS,
                "{current}", service.current().toString(),
                "{platform}", service.platform().label,
                "{latest}", latest == null ? service.current().toString() : latest.version.toString(),
                "{channel}", settings.beta() ? "beta" : "stable",
                "{checked}", checked == 0 ? text(Messages.UPDATE_NEVER) : ago(checked),
                "{staged}", staged == null ? "" : text(Messages.UPDATE_STATUS_STAGED, "{release}", staged));
        if (!settings.check()) plugin.getMessageManager().send(sender, Messages.UPDATE_OFF);
    }

    static String ago(long millis) {
        long minutes = Math.max(0, Duration.between(Instant.ofEpochMilli(millis), Instant.now()).toMinutes());
        if (minutes < 1) return "just now";
        if (minutes < 120) return minutes + " min ago";
        if (minutes < 2 * 24 * 60) return (minutes / 60) + " h ago";
        return (minutes / (24 * 60)) + " days ago";
    }

    /** Downloads the newest release; {@code requester} is null for an automatic download. */
    private void stageLatest(CommandSender requester) {
        if (!downloading.compareAndSet(false, true)) {
            if (requester != null) plugin.getMessageManager().send(requester, Messages.UPDATE_DOWNLOAD_BUSY);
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
            if (requester != null) plugin.getMessageManager().send(requester, Messages.UPDATE_DOWNLOAD_BUSY);
        }
    }

    private void download(CommandSender requester) {
        if (service.releases().isEmpty()) {
            try {
                service.refresh();
            } catch (IOException | RuntimeException unreachable) {
                String reason = reason(unreachable);
                tell(requester, () -> plugin.getMessageManager().send(requester, Messages.UPDATE_CHECK_FAILED, "{reason}", reason));
                return;
            }
        }
        Release latest = service.latest();
        if (latest == null) {
            tell(requester, () -> plugin.getMessageManager().send(requester, Messages.UPDATE_NOTHING_NEWER));
            return;
        }
        String staged = service.staged();
        if (staged != null && latest.version.equals(ReleaseVersion.parse(staged))) {
            tell(requester, () -> notice(requester, latest, true));
            return;
        }
        String version = latest.version.toString();
        tell(requester, () -> plugin.getMessageManager().send(requester, Messages.UPDATE_DOWNLOAD_STARTED, "{release}", version));
        UpdateHttp.Progress progress = requester instanceof Player player ? progressBar(player, version) : null;
        File running = runningJar();
        File target = new File(updateFolder(), running.getName());
        UpdateStager.Outcome outcome = service.stage(latest, running, target, addonExtras(latest.version), progress);
        if (outcome.ok) {
            plugin.logger().info("Allium " + version + " is downloaded to " + target + (outcome.extras.isEmpty() ? ""
                    : ", with " + String.join(", ", outcome.extras) + " in " + stagedAddonsDir()) + ". It installs at the next restart.");
            String addons = outcome.extras.isEmpty() ? "" : text(Messages.UPDATE_DOWNLOADED_ADDONS, "{count}", Integer.toString(outcome.extras.size()));
            tell(requester, () -> plugin.getMessageManager().sendInteractive(requester, Messages.UPDATE_DOWNLOADED,
                    "{release}", version, "{addons}", addons, "{restart}", restartButtons(requester)));
        } else {
            plugin.logger().warning("The Allium " + version + " download failed: " + outcome.message);
            tell(requester, () -> plugin.getMessageManager().send(requester, Messages.UPDATE_DOWNLOAD_FAILED, "{reason}", outcome.message));
        }
    }

    private UpdateHttp.Progress progressBar(Player player, String version) {
        AtomicInteger shown = new AtomicInteger(-1);
        return (done, total) -> {
            if (total <= 0) return;
            int percent = (int) Math.min(100, done * 100 / total);
            int step = percent / 5;
            if (shown.getAndSet(step) == step) return;
            reply(player, () -> plugin.getMessageManager().sendActionBarUpdate(player, Messages.UPDATE_DOWNLOAD_PROGRESS,
                    "{release}", version, "{percent}", Integer.toString(percent)));
        };
    }

    /**
     * Before the restart, removes the downloaded release; after it, stages the JAR that ran before
     * the update so the next restart goes back to it.
     */
    private void rollback(CommandSender sender) {
        File running = runningJar();
        File target = new File(updateFolder(), running.getName());
        String staged = service.staged();
        if (staged != null) {
            try {
                Files.deleteIfExists(target.toPath());
            } catch (IOException failure) {
                plugin.getMessageManager().send(sender, Messages.UPDATE_ROLLBACK_FAILED, "{reason}", reason(failure));
                return;
            }
            clearStagedAddons();
            service.clearStaged();
            plugin.getMessageManager().send(sender, Messages.UPDATE_CANCELLED, "{release}", staged, "{current}", service.current().toString());
            return;
        }
        UpdateStager.Outcome outcome = UpdateStager.rollback(service.dir(), running, target);
        if (outcome.ok) {
            plugin.logger().info(sender.getName() + " staged the previous Allium JAR for the next restart: " + target);
            plugin.getMessageManager().send(sender, Messages.UPDATE_ROLLED_BACK, "{file}", running.getName());
        } else {
            plugin.getMessageManager().send(sender, Messages.UPDATE_ROLLBACK_FAILED, "{reason}", outcome.message);
        }
    }

    private void clearStagedAddons() {
        File[] addons = stagedAddonsDir().listFiles();
        if (addons == null) return;
        for (File addon : addons) {
            if (addon.isFile() && !addon.delete()) addon.deleteOnExit();
        }
    }

    /** Every installed official addon, at the new version. */
    private List<UpdateStager.Extra> addonExtras(ReleaseVersion version) {
        List<UpdateStager.Extra> extras = new ArrayList<>();
        AddonManager manager = plugin.getAddonManager();
        if (manager == null) return extras;
        for (AddonManager.InstalledAddon installed : manager.installed().values()) {
            AddonCatalog.find(installed.key()).ifPresent(entry -> extras.add(new UpdateStager.Extra(
                    entry.jarFileName(version.toString()), installed.name(), stagedAddonsDir())));
        }
        return extras;
    }

    File stagedAddonsDir() {
        return new File(service.dir(), "staged-addons");
    }

    private File updateFolder() {
        return plugin.getServer().getUpdateFolderFile();
    }

    /**
     * The JAR in {@code plugins/} this Allium was loaded from. Paper may run a remapped copy from
     * {@code plugins/.paper-remapped/}, so the file of that name in the plugins folder wins.
     */
    File runningJar() {
        File plugins = updateFolder().getParentFile();
        File source;
        try {
            source = new File(PluginStart.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | RuntimeException unknown) {
            return new File(plugins, "Allium.jar");
        }
        File inPlugins = new File(plugins, source.getName());
        return inPlugins.isFile() ? inPlugins : source;
    }

    // --- /allium changelog ---

    public void changelogCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission(CHANGELOG)) {
            plugin.getMessageManager().send(sender, Messages.NO_PERMISSION);
            return;
        }
        String viewer = sender instanceof Player player ? player.getUniqueId().toString() : "console";
        String action = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "dismiss" -> service.markReviewed(viewer);
            case "mute" -> {
                service.mute(viewer);
                plugin.getMessageManager().send(sender, Messages.CHANGELOG_MUTED);
            }
            case "new" -> {
                UpdateService.Digest available = service.available();
                if (available.isEmpty()) plugin.getMessageManager().send(sender, Messages.UPDATE_UP_TO_DATE, "{current}", service.current().toString());
                else ChangelogScreens.show(sender, available(sender, available), plugin.getLogger());
            }
            case "" -> {
                UpdateService.Digest unreviewed = service.unreviewed(viewer);
                UpdateService.Digest available = service.available();
                Release running = service.find(service.current().toString());
                if (!unreviewed.isEmpty()) ChangelogScreens.show(sender, whatsNew(sender, unreviewed), plugin.getLogger());
                else if (!available.isEmpty()) ChangelogScreens.show(sender, available(sender, available), plugin.getLogger());
                else if (running != null) ChangelogScreens.show(sender, single(running), plugin.getLogger());
                else plugin.getMessageManager().send(sender, Messages.CHANGELOG_NONE);
            }
            default -> {
                Release release = service.find(args[1]);
                if (release == null) plugin.getMessageManager().send(sender, Messages.CHANGELOG_UNKNOWN, "{release}", args[1]);
                else ChangelogScreens.show(sender, single(release), plugin.getLogger());
            }
        }
    }

    /** After an update: the releases this viewer has not read, plus a download if there is a newer one. */
    ChangelogView whatsNew(CommandSender viewer, UpdateService.Digest digest) {
        List<ChangelogView.Button> buttons = new ArrayList<>(downloadButtons(viewer));
        buttons.add(new ChangelogView.Button(text(Messages.CHANGELOG_BUTTON_DISMISS), null, "/allium changelog dismiss", null));
        buttons.add(new ChangelogView.Button(text(Messages.CHANGELOG_BUTTON_MUTE), text(Messages.CHANGELOG_BUTTON_MUTE_HOVER), "/allium changelog mute", null));
        notesButton(digest.releases.get(0)).ifPresent(buttons::add);
        return view(text(Messages.CHANGELOG_TITLE_NEW, "{release}", service.current().toString()), digest, buttons);
    }

    /** A newer release: what it changes and a button to download it. */
    ChangelogView available(CommandSender viewer, UpdateService.Digest digest) {
        List<ChangelogView.Button> buttons = new ArrayList<>(downloadButtons(viewer));
        notesButton(digest.releases.get(0)).ifPresent(buttons::add);
        buttons.add(new ChangelogView.Button(text(Messages.CHANGELOG_BUTTON_CLOSE), null, null, null));
        return view(text(Messages.CHANGELOG_TITLE_AVAILABLE, "{release}", digest.releases.get(0).version.toString()), digest, buttons);
    }

    ChangelogView single(Release release) {
        List<ChangelogView.Button> buttons = new ArrayList<>();
        notesButton(release).ifPresent(buttons::add);
        buttons.add(new ChangelogView.Button(text(Messages.CHANGELOG_BUTTON_CLOSE), null, null, null));
        return view(text(Messages.CHANGELOG_TITLE_RELEASE, "{release}", release.version.toString()), UpdateService.single(release), buttons);
    }

    private ChangelogView view(String title, UpdateService.Digest digest, List<ChangelogView.Button> buttons) {
        List<ChangelogView.Line> lines = new ArrayList<>(ChangelogView.releaseLines(digest.releases, service.platform(),
                release -> text(release.date().isEmpty() ? Messages.CHANGELOG_RELEASE_HEADER_UNDATED : Messages.CHANGELOG_RELEASE_HEADER,
                        "{release}", release.version.toString(), "{date}", release.date())));
        if (digest.omitted > 0) {
            lines.add(new ChangelogView.Line(ChangelogView.Style.NOTE, 0, List.of(new ChangelogView.Run(
                    text(Messages.CHANGELOG_OMITTED, "{count}", Integer.toString(digest.omitted)), false, false)), true));
        }
        return new ChangelogView(title, lines, buttons);
    }

    private List<ChangelogView.Button> downloadButtons(CommandSender viewer) {
        String staged = service.staged();
        if (staged != null) {
            if (!canRestart(viewer)) return List.of();
            String hover = text(Messages.CHANGELOG_BUTTON_RESTART_HOVER, "{release}", staged);
            return List.of(new ChangelogView.Button(text(Messages.CHANGELOG_BUTTON_RESTART_SOON), hover, "/autorestart now 1m", null),
                    new ChangelogView.Button(text(Messages.CHANGELOG_BUTTON_RESTART_LATER), hover, "/autorestart now 5m", null));
        }
        Release latest = service.latest();
        if (latest == null || !viewer.hasPermission(DOWNLOAD)) return List.of();
        return List.of(new ChangelogView.Button(text(Messages.CHANGELOG_BUTTON_DOWNLOAD, "{release}", latest.version.toString()),
                text(Messages.CHANGELOG_BUTTON_DOWNLOAD_HOVER), "/allium update download", null));
    }

    /** A link to the release page, only when it is one of Allium's GitHub release pages. */
    private Optional<ChangelogView.Button> notesButton(Release release) {
        if (release.pageUrl == null || !release.pageUrl.matches(RELEASE_PAGE)) return Optional.empty();
        return Optional.of(new ChangelogView.Button(text(Messages.CHANGELOG_BUTTON_NOTES), text(Messages.CHANGELOG_BUTTON_NOTES_HOVER), null, release.pageUrl));
    }

    private String text(Messages message, String... replacements) {
        return plugin.getMessageManager().resolve(message, replacements);
    }

    /** {@link #reply} when there is someone to tell. */
    private void tell(CommandSender requester, Runnable task) {
        if (requester != null) reply(requester, task);
    }

    /** Runs {@code task} on the thread that owns {@code viewer}, if the viewer is still online. */
    private void reply(CommandSender viewer, Runnable task) {
        BukkitServerThread.runFor(plugin.bukkitPlugin(), plugin.getScheduler(), viewer, () -> {
            if (!(viewer instanceof Player player) || player.isOnline()) task.run();
        }, () -> {}, 0L);
    }

    // --- Startup ---

    /**
     * Moves addons staged by a download into {@code addons/} when the matching Allium starts,
     * replacing the older JAR of each. Staged addons for an older version are removed; ones for a
     * newer version (the core JAR was not swapped yet) wait.
     */
    public static void installStagedAddons(File dataFolder, String runningVersion, Consumer<String> log) {
        File staged = new File(new File(dataFolder, "updates"), "staged-addons");
        File[] jars = staged.listFiles((dir, name) -> name.endsWith(".jar"));
        if (jars == null || jars.length == 0) return;
        ReleaseVersion running = ReleaseVersion.parse(runningVersion);
        File addonsDir = new File(dataFolder, "addons");
        Map<String, AddonManager.InstalledAddon> installed = AddonManager.scanInstalled(addonsDir.toPath());
        for (File jar : jars) {
            StagedAddon addon = StagedAddon.parse(jar.getName());
            if (addon == null || running == null || addon.version().compareTo(running) < 0) {
                if (!jar.delete()) jar.deleteOnExit();
                continue;
            }
            if (!addon.version().equals(running)) continue;
            try {
                if (!addonsDir.isDirectory() && !addonsDir.mkdirs()) throw new IOException("could not create " + addonsDir);
                AddonManager.InstalledAddon old = installed.get(addon.key());
                if (old != null && !old.jarPath().getFileName().toString().equals(jar.getName())) Files.deleteIfExists(old.jarPath());
                Files.move(jar.toPath(), new File(addonsDir, jar.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
                log.accept("Installed the updated " + jar.getName() + ".");
            } catch (IOException failure) {
                log.accept("Could not install the updated " + jar.getName() + ": " + failure.getMessage());
            }
        }
    }

    /** An official addon JAR named like {@code Addon-Crops-1.1.0.jar}. */
    record StagedAddon(String key, ReleaseVersion version) {
        static StagedAddon parse(String jarName) {
            if (!jarName.startsWith("Addon-") || !jarName.endsWith(".jar")) return null;
            String rest = jarName.substring("Addon-".length(), jarName.length() - ".jar".length());
            int dash = rest.indexOf('-');
            if (dash <= 0) return null;
            ReleaseVersion version = ReleaseVersion.parse(rest.substring(dash + 1));
            Optional<AddonCatalog.Entry> entry = AddonCatalog.find(rest.substring(0, dash));
            return version == null || entry.isEmpty() ? null : new StagedAddon(entry.get().key(), version);
        }
    }
}
