package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeYaml;
import codes.castled.allium.portable.update.NativeUpdateInstall;
import codes.castled.allium.portable.update.Release;
import codes.castled.allium.portable.update.ReleaseNotes;
import codes.castled.allium.portable.update.UpdateHttp;
import codes.castled.allium.portable.update.UpdatePlatform;
import codes.castled.allium.portable.update.UpdateService;
import codes.castled.allium.portable.update.UpdateStager;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.regex.Pattern;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Server-thread commands and notices backed by one updater I/O worker. */
public final class NativeUpdates<S, P> {
    private static final String NOTIFY = "allium.update.notify";
    private static final String DOWNLOAD = "allium.update.download";
    private static final String CHANGELOG = "allium.update.changelog";
    private static final String RELEASE_PAGE = "https://github.com/castledking/Allium/releases/tag/";
    private static final Pattern RELEASE_URL = Pattern.compile(Pattern.quote(RELEASE_PAGE) + "v?[0-9][0-9A-Za-z.-]*");
    private static final int MAX_CHANGELOG_LINES = 45;
    private final UpdateService service;
    private final NativeUpdateInstall install;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8), job -> {
                Thread thread = new Thread(job, "Allium-Updates");
                thread.setDaemon(true);
                return thread;
            });
    private final Queue<Runnable> replies = new ConcurrentLinkedQueue<>();
    private long nextCheck = Long.MAX_VALUE;
    private long interval;
    private boolean check;
    private boolean notify;
    private boolean changelog;
    private boolean initialized;
    private volatile boolean autoDownload;

    /** The updater's read-only dialog and its actions, independent of the Minecraft API. */
    public static final class Changelog {
        public final String title;
        public final List<String> notes;
        public final List<Button> buttons;
        public final String close;

        private Changelog(String title, List<String> notes, List<Button> buttons, String close) {
            this.title = title;
            this.notes = Collections.unmodifiableList(notes);
            this.buttons = Collections.unmodifiableList(buttons);
            this.close = close;
        }
    }

    public static final class Button {
        public final String label;
        public final String hover;
        public final String command;
        public final URI link;

        private Button(String label, String hover, String command, URI link) {
            this.label = label;
            this.hover = hover;
            this.command = command;
            this.link = link;
        }
    }

    public NativeUpdates(Path dataFolder, Path mods, Path origin, String version, UpdatePlatform platform) {
        service = new UpdateService(dataFolder.toFile(), version, platform,
                new UpdateHttp("Allium-Updater/" + version + " (" + platform.label + ")", true));
        service.load();
        install = new NativeUpdateInstall(service, origin, mods, NativeUpdates::log);
        install.registerShutdownHook();
    }

    /** A newer release the last check found, or null; for {@code /core status}. */
    public String latestRelease() {
        Release latest = service.latest();
        return latest == null ? null : latest.version.toString();
    }

    /** A downloaded release that installs on the next restart, or null. */
    public String stagedRelease() {
        return install.staged();
    }

    public void configure(NativeConfig config) {
        NativeYaml raw = config.raw();
        check = raw.getBoolean("updates.check", true);
        notify = raw.getBoolean("updates.notify", true);
        changelog = raw.getBoolean("updates.changelog-on-join", true);
        autoDownload = raw.getBoolean("updates.auto-download", false);
        double hours;
        try {
            hours = Double.parseDouble(raw.getString("updates.check-interval-hours", "6"));
        } catch (NumberFormatException invalid) {
            hours = 6;
        }
        interval = (long) (TimeUnit.HOURS.toMillis(1) * Math.max(1, Math.min(168, Double.isFinite(hours) ? hours : 6)));
        service.configure(raw.getString("updates.feed-url", ""), "beta".equalsIgnoreCase(raw.getString("updates.channel", "stable")));
        nextCheck = check ? System.currentTimeMillis() + 5000 : Long.MAX_VALUE;
        initialized = true;
    }

    public void tick(NativePlatform<S, P> platform, S console) {
        if (!initialized) configure(platform.config(console));
        for (int i = 0; i < 16; i++) {
            Runnable reply = replies.poll();
            if (reply == null) break;
            reply.run();
        }
        long now = System.currentTimeMillis();
        if (check && now >= nextCheck) {
            nextCheck = now + interval;
            try {
                worker.execute(() -> refresh(platform, null));
            } catch (RejectedExecutionException busy) {
                nextCheck = now + 5000;
            }
        }
    }

    public void join(NativePlatform<S, P> platform, S source, P player) {
        if (!initialized) configure(platform.config(source));
        String viewer = platform.id(player).toString();
        if (service.isMuted(viewer)) return;
        if (changelog && has(platform, source, CHANGELOG)) {
            UpdateService.Digest read = service.unreviewed(viewer);
            if (!read.isEmpty()) {
                show(platform, source, read, "core.changelog.title-new", "&dWhat's new in Allium {release}", service.current().toString(), true);
                return;
            }
        }
        if (notify && has(platform, source, NOTIFY)) notice(platform, source, false);
    }

    static <S, P> boolean has(NativePlatform<S, P> platform, S source, String node) {
        P player = platform.playerOrNull(source);
        return player == null ? platform.isGamemaster(source)
                : NativePermissions.has(platform.id(player), node, platform.isGamemaster(source));
    }

    void register(LiteralArgumentBuilder<S> root, NativePlatform<S, P> platform) {
        root.then(LiteralArgumentBuilder.<S>literal("update")
                .requires(platform.operatorDefault(source -> has(platform, source, NOTIFY) || has(platform, source, DOWNLOAD)))
                .executes(ctx -> status(platform, ctx.getSource()))
                .then(LiteralArgumentBuilder.<S>literal("status").executes(ctx -> status(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("check").executes(ctx -> {
                    S source = ctx.getSource();
                    say(platform, source, "core.update.checking", "{prefix} &7Checking GitHub for new Allium releases...");
                    return submit(platform, source, () -> refresh(platform, source));
                }))
                .then(LiteralArgumentBuilder.<S>literal("download").requires(platform.operatorDefault(source -> has(platform, source, DOWNLOAD)))
                        .executes(ctx -> submit(platform, ctx.getSource(), () -> download(platform, ctx.getSource()))))
                .then(LiteralArgumentBuilder.<S>literal("rollback").requires(platform.operatorDefault(source -> has(platform, source, DOWNLOAD)))
                        .executes(ctx -> submit(platform, ctx.getSource(), () -> rollback(platform, ctx.getSource())))));
        root.then(LiteralArgumentBuilder.<S>literal("changelog").requires(platform.operatorDefault(source -> has(platform, source, CHANGELOG)))
                .executes(ctx -> changelog(platform, ctx.getSource(), ""))
                .then(LiteralArgumentBuilder.<S>literal("new").executes(ctx -> changelog(platform, ctx.getSource(), "new")))
                .then(LiteralArgumentBuilder.<S>literal("dismiss").executes(ctx -> changelog(platform, ctx.getSource(), "dismiss")))
                .then(LiteralArgumentBuilder.<S>literal("mute").executes(ctx -> changelog(platform, ctx.getSource(), "mute")))
                .then(RequiredArgumentBuilder.<S, String>argument("version", StringArgumentType.word())
                        .executes(ctx -> changelog(platform, ctx.getSource(), StringArgumentType.getString(ctx, "version")))));
    }

    private int submit(NativePlatform<S, P> platform, S source, Runnable task) {
        try {
            worker.execute(task);
            return 1;
        } catch (RejectedExecutionException busy) {
            say(platform, source, "core.update.download-busy", "{prefix} &eThe updater is busy.");
            return 0;
        }
    }

    private void refresh(NativePlatform<S, P> platform, S requester) {
        try {
            boolean changed = service.refresh();
            Release latest = service.latest();
            if (changed && latest != null && install.staged() == null) {
                log("Allium " + latest.version + " is available (running " + service.current() + "). Run /allium changelog new.");
            }
            if (requester != null) replies.add(() -> notice(platform, requester, true));
            if (autoDownload && install.supported() && latest != null && install.staged() == null) download(platform, null);
        } catch (IOException | RuntimeException failed) {
            if (requester == null) log("Could not check for updates: " + failed.getMessage());
            else replies.add(() -> say(platform, requester, "core.update.check-failed", "{prefix} &cCould not check for updates: {reason}", "{reason}", failed.getMessage()));
        }
    }

    private void download(NativePlatform<S, P> platform, S source) {
        Release latest = service.latest();
        if (install.staged() != null) {
            if (source != null) replies.add(() -> staged(platform, source));
            return;
        }
        if (latest == null) {
            if (source != null) replies.add(() -> say(platform, source, "core.update.nothing-newer", "{prefix} &7There is no newer release to download."));
            return;
        }
        if (source != null) replies.add(() -> say(platform, source, "core.update.download-started",
                "{prefix} &7Downloading Allium {release}...", "{release}", latest.version.toString()));
        UpdateStager.Outcome result = install.stage(latest, source == null ? null : progress(platform, source, latest));
        if (source == null) log(result.ok ? installMessage() : "Could not download Allium: " + result.message);
        else if (result.ok) replies.add(() -> staged(platform, source));
        else replies.add(() -> say(platform, source, "core.update.download-failed", "{prefix} &cThe download failed: {reason}", "{reason}", result.message));
    }

    private UpdateHttp.Progress progress(NativePlatform<S, P> platform, S source, Release release) {
        String version = release.version.toString();
        Release.Asset asset = release.asset(service.platform().assetName(release.version));
        long declaredSize = asset == null ? 0 : asset.size;
        return new UpdateHttp.Progress() {
            private int lastStep = -1;

            @Override
            public void update(long downloaded, long total) {
                long size = total > 0 ? total : declaredSize;
                if (size <= 0) return;
                int percent = (int) Math.min(100, downloaded * 100 / size);
                int step = percent / 5;
                if (step == lastStep) return;
                lastStep = step;
                replies.add(() -> {
                    P player = platform.playerOrNull(source);
                    if (player == null) return;
                    String bar = platform.config(source).actionBar("core.update.download-progress",
                            "&7Downloading Allium {release}: &f{percent}%", "{release}", version, "{percent}", Integer.toString(percent));
                    if (!bar.isEmpty()) platform.sendActionBar(player, bar);
                });
            }
        };
    }

    private void rollback(NativePlatform<S, P> platform, S source) {
        String release = install.staged();
        try {
            if (install.rollback()) replies.add(() -> staged(platform, source));
            else replies.add(() -> say(platform, source, "core.update.cancelled", "{prefix} &aCancelled the staged update.",
                    "{release}", release, "{current}", service.current().toString()));
        } catch (IOException invalid) {
            replies.add(() -> say(platform, source, "core.update.rollback-failed", "{prefix} &cRollback failed: {reason}", "{reason}", invalid.getMessage()));
        }
    }

    private int status(NativePlatform<S, P> platform, S source) {
        Release latest = service.latest();
        say(platform, source, "core.update.status", "{prefix} &7Running Allium {current} ({platform}). Newest release: {latest}.",
                "{current}", service.current().toString(), "{platform}", service.platform().label,
                "{latest}", latest == null ? service.current().toString() : latest.version.toString(),
                "{channel}", platform.config(source).raw().getString("updates.channel", "stable"), "{staged}", "",
                "{checked}", service.lastCheck() == 0 ? "never" : java.time.Instant.ofEpochMilli(service.lastCheck()).toString());
        if (install.staged() != null) staged(platform, source);
        return 1;
    }

    private void notice(NativePlatform<S, P> platform, S source, boolean requested) {
        if (install.staged() != null) {
            staged(platform, source);
            return;
        }
        Release latest = service.latest();
        if (latest == null) {
            if (requested) say(platform, source, "core.update.up-to-date", "{prefix} &aAllium {current} is the latest release.", "{current}", service.current().toString());
            return;
        }
        String authored = platform.config(source).format("core.update.available", "{prefix} &dAllium {latest} &7is available.",
                "{latest}", latest.version.toString(), "{current}", service.current().toString(), "{download}", "");
        int button = authored.indexOf("<click:");
        NativeText line = NativeText.of(button < 0 ? authored : authored.substring(0, button));
        if (has(platform, source, CHANGELOG)) line.append(" §b[What's new]", "/allium changelog new", true, null);
        downloadButton(platform, source, line, latest.version.toString());
        line(platform, source, line);
    }

    private String installMessage() {
        if (install.automatic()) return "Allium " + install.staged() + " is staged for the next restart.";
        return "Allium " + install.staged() + " is staged. With the server stopped, replace " + install.installed() + " with " + install.candidate() + ".";
    }

    private void staged(NativePlatform<S, P> platform, S source) {
        if (install.staged() == null) return;
        NativeText line = NativeText.of("§7" + installMessage());
        for (Button button : restartButtons(platform, source)) appendButton(line, button);
        line(platform, source, line);
    }

    private int changelog(NativePlatform<S, P> platform, S source, String action) {
        P player = platform.playerOrNull(source);
        String viewer = player == null ? "console" : platform.id(player).toString();
        if ("dismiss".equalsIgnoreCase(action)) {
            return submit(platform, source, () -> service.markReviewed(viewer));
        }
        if ("mute".equalsIgnoreCase(action)) {
            return submit(platform, source, () -> {
                service.mute(viewer);
                replies.add(() -> say(platform, source, "core.changelog.muted", "{prefix} &7Update notices are muted until the next feature release."));
            });
        }
        UpdateService.Digest unreviewed = service.unreviewed(viewer);
        if (action.isEmpty() && !unreviewed.isEmpty()) {
            show(platform, source, unreviewed, "core.changelog.title-new", "&dWhat's new in Allium {release}", service.current().toString(), true);
        } else if ((action.isEmpty() || "new".equalsIgnoreCase(action)) && !service.available().isEmpty()) {
            UpdateService.Digest newer = service.available();
            show(platform, source, newer, "core.changelog.title-available", "&dAllium {release} is available", newer.releases.get(0).version.toString(), false);
        } else if ("new".equalsIgnoreCase(action)) {
            notice(platform, source, true);
        } else {
            Release release = service.find(action.isEmpty() ? service.current().toString() : action);
            if (release != null) show(platform, source, UpdateService.single(release), "core.changelog.title-release",
                    "&dAllium {release} release notes", release.version.toString(), false);
            else if (action.isEmpty()) say(platform, source, "core.changelog.none", "{prefix} &7There are no release notes to show yet.");
            else say(platform, source, "core.changelog.unknown", "{prefix} &cNo notes for {release}.", "{release}", action);
        }
        return 1;
    }

    private void show(NativePlatform<S, P> platform, S source, UpdateService.Digest digest,
                      String titleKey, String titleDefault, String version, boolean review) {
        NativeConfig config = platform.config(source);
        String title = config.format(titleKey, titleDefault, "{release}", version);
        List<String> notes = new ArrayList<>();
        for (Release release : digest.releases) {
            if (notes.size() > MAX_CHANGELOG_LINES) break;
            String date = release.date();
            boolean dated = date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}");
            notes.add(config.format(dated ? "core.changelog.release-header" : "core.changelog.release-header-undated",
                    dated ? "&dAllium {release} &7{date}" : "&dAllium {release}",
                    "{release}", release.version.toString(), "{date}", dated ? date : ""));
            for (ReleaseNotes.Block block : ReleaseNotes.parse(release.body, service.platform())) {
                if (notes.size() > MAX_CHANGELOG_LINES) break;
                notes.add(note(block));
            }
        }
        if (notes.size() > MAX_CHANGELOG_LINES) notes.set(MAX_CHANGELOG_LINES, "§7…");
        if (digest.omitted > 0) notes.add(config.format("core.changelog.omitted", "&7{count} older releases are not shown. See them on GitHub.",
                "{count}", Integer.toString(digest.omitted)));
        List<Button> actions = new ArrayList<>();
        actions.addAll(restartButtons(platform, source));
        Release latest = service.latest();
        if (latest != null) {
            Button download = downloadButton(platform, source, latest.version.toString());
            if (download != null) actions.add(download);
        }
        if (review) {
            actions.add(new Button(config.format("core.changelog.button-dismiss", "&fGot it"), null, "/allium changelog dismiss", null));
            actions.add(new Button(config.format("core.changelog.button-mute", "&7Don't show again"),
                    config.format("core.changelog.button-mute-hover", "&7Mute update notices until the next feature release."),
                    "/allium changelog mute", null));
        }
        Release first = digest.releases.get(0);
        if (RELEASE_URL.matcher(first.pageUrl).matches()) {
            actions.add(new Button(config.format("core.changelog.button-notes", "&bFull notes"),
                    config.format("core.changelog.button-notes-hover", "&7Opens the release on GitHub"), null, URI.create(first.pageUrl)));
        }

        P player = platform.playerOrNull(source);
        if (player != null && platform.showUpdateChangelog(player, new Changelog(title, notes, actions,
                config.format("core.changelog.button-close", "&7Close")))) return;

        platform.reply(source, title);
        for (String note : notes) platform.reply(source, note);
        NativeText buttons = NativeText.of("");
        for (Button button : actions) {
            if (button.command != null) appendButton(buttons, button);
            else if (button.link != null) platform.reply(source, button.label + " §7" + button.link);
        }
        if (!buttons.plain().isEmpty()) line(platform, source, buttons);
    }

    private static String note(ReleaseNotes.Block block) {
        String color = block.kind == ReleaseNotes.Kind.HEADING ? "§6" : block.kind == ReleaseNotes.Kind.BULLET ? "§f" : "§7";
        StringBuilder line = new StringBuilder();
        if (block.kind == ReleaseNotes.Kind.BULLET) {
            for (int i = 0; i < block.depth; i++) line.append("  ");
            line.append(block.depth == 0 ? "§8• " : "§8◦ ");
        }
        for (ReleaseNotes.Span span : block.spans) {
            line.append(span.code ? "§b" : color);
            if (span.bold || block.kind == ReleaseNotes.Kind.HEADING) line.append("§l");
            line.append(span.text);
        }
        return line.toString();
    }

    private List<Button> restartButtons(NativePlatform<S, P> platform, S source) {
        String staged = install.staged();
        if (staged == null || !install.automatic() || !platform.isGamemaster(source)) return Collections.emptyList();
        NativeConfig config = platform.config(source);
        String hover = config.format("core.changelog.button-restart-hover", "&7Installs Allium {release} after the restart warnings.", "{release}", staged);
        List<Button> buttons = new ArrayList<>(2);
        buttons.add(new Button(config.format("core.changelog.button-restart-soon", "&eRestart in 1 minute"), hover, "/autorestart now 1m", null));
        buttons.add(new Button(config.format("core.changelog.button-restart-later", "&eRestart in 5 minutes"), hover, "/autorestart now 5m", null));
        return buttons;
    }

    private void downloadButton(NativePlatform<S, P> platform, S source, NativeText line, String version) {
        Button download = downloadButton(platform, source, version);
        if (download != null) appendButton(line, download);
    }

    private Button downloadButton(NativePlatform<S, P> platform, S source, String version) {
        if (!install.supported() || install.staged() != null || !has(platform, source, DOWNLOAD)) return null;
        NativeConfig config = platform.config(source);
        return new Button(config.format("core.changelog.button-download", "&aDownload {release}", "{release}", version),
                config.format("core.changelog.button-download-hover", "&7Downloads and verifies the update."),
                "/allium update download", null);
    }

    private static void appendButton(NativeText line, Button button) {
        line.append(" §7[" + button.label + "§7]", button.command, true, button.hover);
    }

    private static <S, P> void line(NativePlatform<S, P> platform, S source, NativeText text) {
        P player = platform.playerOrNull(source);
        if (player == null) platform.reply(source, text.plain());
        else platform.send(player, text);
    }

    private static <S, P> void say(NativePlatform<S, P> platform, S source, String key, String fallback, String... values) {
        platform.reply(source, platform.config(source).format(key, fallback, values));
    }

    private static void log(String line) { System.out.println("[Allium] " + line); }
}
