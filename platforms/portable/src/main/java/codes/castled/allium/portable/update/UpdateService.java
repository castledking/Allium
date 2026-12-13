package codes.castled.allium.portable.update;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * The platform-neutral half of Allium's updater: it reads GitHub's release feed (with ETags, cached
 * in {@code updates/releases.json} so it works offline), decides which releases are newer than the
 * running one, and remembers which release notes each admin has reviewed
 * ({@code updates/state.properties}). Each platform shows the notices and dialogs.
 */
public final class UpdateService {

    public static final String DEFAULT_FEED = "https://api.github.com/repos/castledking/Allium/releases?per_page=30";
    /** Most releases one changelog shows; older ones are counted instead. */
    public static final int MAX_SHOWN = 5;
    static final int MAX_FEED_BYTES = 4 * 1024 * 1024;

    /** Releases to show, newest first, and how many older ones were left out. */
    public static final class Digest {
        public final List<Release> releases;
        public final int omitted;

        Digest(List<Release> releases, int omitted) {
            this.releases = Collections.unmodifiableList(releases);
            this.omitted = omitted;
        }

        public boolean isEmpty() {
            return releases.isEmpty();
        }
    }

    private final File dir;
    private final ReleaseVersion current;
    private final UpdatePlatform platform;
    private final UpdateHttp http;
    private final Release bundledNotes;
    private final Properties state = new Properties();
    private volatile String feedUrl = DEFAULT_FEED;
    private volatile boolean beta;
    private volatile List<Release> feed = Collections.emptyList();
    private volatile long lastCheck;

    public UpdateService(File dataFolder, String currentVersion, UpdatePlatform platform, UpdateHttp http) {
        this.dir = new File(dataFolder, "updates");
        ReleaseVersion parsed = ReleaseVersion.parse(currentVersion);
        this.current = parsed == null ? ReleaseVersion.parse("0") : parsed;
        this.platform = platform;
        this.http = http;
        this.bundledNotes = loadBundledNotes(current);
    }

    public void configure(String feedUrl, boolean beta) {
        this.feedUrl = feedUrl == null || feedUrl.trim().isEmpty() ? DEFAULT_FEED : feedUrl.trim();
        this.beta = beta;
    }

    public File dir() {
        return dir;
    }

    public ReleaseVersion current() {
        return current;
    }

    public UpdatePlatform platform() {
        return platform;
    }

    public UpdateHttp http() {
        return http;
    }

    public long lastCheck() {
        return lastCheck;
    }

    /**
     * Loads the cached feed and the review state. The first time the updater runs, the running
     * release counts as unreviewed, so every admin sees what is new in it once.
     */
    public synchronized void load() {
        File stateFile = new File(dir, "state.properties");
        if (stateFile.isFile()) {
            try {
                InputStream in = new FileInputStream(stateFile);
                try {
                    state.load(in);
                } finally {
                    in.close();
                }
            } catch (IOException ignored) {
                state.clear();
            }
        }
        if (state.getProperty("baseline") == null) {
            state.setProperty("baseline", current.toString());
            state.setProperty("baseline.includes", "true");
            save();
        }
        File cache = new File(dir, "releases.json");
        if (cache.isFile()) {
            try {
                feed = sorted(Release.parseFeed(new String(Files.readAllBytes(cache.toPath()), StandardCharsets.UTF_8)));
            } catch (IOException | RuntimeException unreadable) {
                feed = Collections.emptyList();
            }
        }
    }

    /** Fetches the feed. Returns true when it changed. Blocking: call it off the server thread. */
    public boolean refresh() throws IOException {
        String etag;
        synchronized (this) {
            etag = feed.isEmpty() ? null : state.getProperty("etag");
        }
        UpdateHttp.Text response = http.getText(feedUrl, etag, MAX_FEED_BYTES);
        lastCheck = System.currentTimeMillis();
        if (response.status == 304 || response.body == null) return false;
        List<Release> parsed = sorted(Release.parseFeed(response.body));
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("could not create " + dir);
        writeAtomically(new File(dir, "releases.json"), response.body.getBytes(StandardCharsets.UTF_8));
        synchronized (this) {
            feed = parsed;
            if (response.etag != null) state.setProperty("etag", response.etag);
            else state.remove("etag");
            save();
        }
        return true;
    }

    /** The feed, newest first, in the configured channel. */
    public List<Release> releases() {
        List<Release> out = new ArrayList<Release>();
        for (Release release : feed) if (beta || !release.prerelease) out.add(release);
        return out;
    }

    public Release find(String version) {
        ReleaseVersion wanted = ReleaseVersion.parse(version);
        if (wanted == null) return null;
        for (Release release : feed) if (release.version.equals(wanted)) return withBundledNotes(release);
        return bundledNotes != null && current.equals(wanted) ? bundledNotes : null;
    }

    /** The newest release newer than the running one, or null. */
    public Release latest() {
        for (Release release : releases()) if (release.version.isNewerThan(current)) return release;
        return null;
    }

    /** Every release newer than the running one, newest first, capped at {@link #MAX_SHOWN}. */
    public Digest available() {
        List<Release> newer = new ArrayList<Release>();
        for (Release release : releases()) if (release.version.isNewerThan(current)) newer.add(release);
        return digest(newer);
    }

    /** The releases up to the running one that {@code viewer} has not reviewed, newest first. */
    public synchronized Digest unreviewed(String viewer) {
        String seen = state.getProperty("seen." + viewer);
        ReleaseVersion from = ReleaseVersion.parse(seen != null ? seen : state.getProperty("baseline"));
        boolean inclusive = seen == null && "true".equals(state.getProperty("baseline.includes"));
        List<Release> out = new ArrayList<Release>();
        for (Release release : installedNotes()) {
            ReleaseVersion version = release.version;
            int compare = from == null ? 1 : version.compareTo(from);
            if (compare > 0 || (inclusive && compare == 0)) out.add(release);
        }
        return digest(out);
    }

    /** The releases from {@code fromExclusive} (or the start) up to the running one. */
    public Digest since(ReleaseVersion fromExclusive) {
        List<Release> out = new ArrayList<Release>();
        for (Release release : installedNotes()) {
            if (fromExclusive == null || release.version.compareTo(fromExclusive) > 0) out.add(release);
        }
        return digest(out);
    }

    /** Curated notes belong to the running build. Download metadata still comes from the feed. */
    private Release withBundledNotes(Release release) {
        if (bundledNotes == null || !current.equals(release.version)) return release;
        return new Release(release.tag, release.version, release.title, bundledNotes.body,
                release.prerelease, release.pageUrl, release.publishedAt, release.assets);
    }

    private List<Release> installedNotes() {
        List<Release> out = new ArrayList<Release>();
        boolean includesCurrent = false;
        for (Release release : releases()) {
            if (release.version.compareTo(current) > 0) continue;
            if (current.equals(release.version)) includesCurrent = true;
            out.add(withBundledNotes(release));
        }
        if (!includesCurrent && bundledNotes != null) out.add(0, bundledNotes);
        return out;
    }

    private static Release loadBundledNotes(ReleaseVersion version) {
        String name = "/changelogs/" + version + ".md";
        InputStream resource = UpdateService.class.getResourceAsStream(name);
        if (resource == null) resource = UpdateService.class.getResourceAsStream("/allium-defaults" + name);
        if (resource == null) return null;
        try (InputStream in = resource; ByteArrayOutputStream text = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) text.write(buffer, 0, read);
            String body = new String(text.toByteArray(), StandardCharsets.UTF_8);
            return body.trim().isEmpty() ? null : new Release("v" + version, version, "", body,
                    version.isPrerelease(), "", "", Collections.<Release.Asset>emptyList());
        } catch (IOException unreadable) {
            return null;
        }
    }

    /** {@code viewer} has read the notes up to the running release. */
    public synchronized void markReviewed(String viewer) {
        state.setProperty("seen." + viewer, current.toString());
        save();
    }

    /** Stops automatic notices for {@code viewer} until a release with a newer minor version. */
    public synchronized void mute(String viewer) {
        Release latest = latest();
        state.setProperty("muted." + viewer, (latest != null ? latest.version : current).minorKey());
        state.setProperty("seen." + viewer, current.toString());
        save();
    }

    public synchronized boolean isMuted(String viewer) {
        String muted = state.getProperty("muted." + viewer);
        if (muted == null) return false;
        Release latest = latest();
        ReleaseVersion newest = latest != null ? latest.version : current;
        if (compareMinor(newest.minorKey(), muted) > 0) {
            state.remove("muted." + viewer);
            save();
            return false;
        }
        return true;
    }

    private static int compareMinor(String a, String b) {
        ReleaseVersion left = ReleaseVersion.parse(a);
        ReleaseVersion right = ReleaseVersion.parse(b);
        if (left == null || right == null) return 0;
        return left.compareTo(right);
    }

    /** Downloads, verifies and stages {@code release}; see {@link UpdateStager#stage}. */
    public UpdateStager.Outcome stage(Release release, File runningJar, File target, List<UpdateStager.Extra> extras,
                                      UpdateHttp.Progress progress) {
        if (!release.version.isNewerThan(current)) {
            return UpdateStager.Outcome.failed(release.version + " is not newer than the running " + current);
        }
        UpdateStager.Outcome outcome = new UpdateStager(http).stage(release, platform, runningJar, target, dir, extras, progress);
        if (outcome.ok) {
            synchronized (this) {
                state.setProperty("staged", release.version.toString());
                save();
            }
        }
        return outcome;
    }

    /** The version staged for the next start, if newer than the running one. */
    public synchronized String staged() {
        String staged = state.getProperty("staged");
        ReleaseVersion version = ReleaseVersion.parse(staged);
        return version != null && version.isNewerThan(current) ? staged : null;
    }

    public synchronized void clearStaged() {
        if (state.remove("staged") != null) save();
    }

    /** A digest of just {@code release}. */
    public static Digest single(Release release) {
        List<Release> one = new ArrayList<Release>();
        one.add(release);
        return new Digest(one, 0);
    }

    private Digest digest(List<Release> newestFirst) {
        int shown = Math.min(MAX_SHOWN, newestFirst.size());
        return new Digest(new ArrayList<Release>(newestFirst.subList(0, shown)), newestFirst.size() - shown);
    }

    private static List<Release> sorted(List<Release> releases) {
        List<Release> out = new ArrayList<Release>(releases);
        Collections.sort(out, new Comparator<Release>() {
            @Override
            public int compare(Release a, Release b) {
                return b.version.compareTo(a.version);
            }
        });
        return Collections.unmodifiableList(out);
    }

    private void save() {
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            state.store(bytes, "Allium updater state");
            writeAtomically(new File(dir, "state.properties"), bytes.toByteArray());
        } catch (IOException ignored) {
            // The state is a convenience; a failed save only means a notice may repeat.
        }
    }

    private static void writeAtomically(File target, byte[] bytes) throws IOException {
        File temp = new File(target.getParentFile(), "." + target.getName() + ".tmp");
        OutputStream out = new FileOutputStream(temp);
        try {
            out.write(bytes);
        } finally {
            out.close();
        }
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** A short platform-neutral summary for consoles and logs. */
    public String summary() {
        Release latest = latest();
        String staged = staged();
        if (staged != null) return "Allium " + staged + " is downloaded and is installed at the next restart.";
        if (latest == null) return "Allium " + current + " is the latest release" + (beta ? " (including betas)." : ".");
        return String.format(Locale.ROOT, "Allium %s is available (this server runs %s).", latest.version, current);
    }
}
