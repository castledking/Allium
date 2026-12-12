package codes.castled.allium.portable.update;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Locale;
import java.util.Properties;
import java.util.function.Consumer;

/** The durable staging and shutdown handoff for mod loaders that have no update folder. */
public final class NativeUpdateInstall {
    private final UpdateService service;
    private final Path jar;
    private final Path work;
    private final Path candidate;
    private final Path journal;
    private final Path previous;
    private final Path previousJournal;
    private final boolean automatic;
    private final Consumer<String> log;
    private Pending pending;
    private boolean stopping;

    private static final class Pending {
        final String fromVersion;
        final String toVersion;
        final String fromHash;
        final String toHash;
        final String jarName;

        Pending(String fromVersion, String toVersion, String fromHash, String toHash, String jarName) {
            this.fromVersion = fromVersion;
            this.toVersion = toVersion;
            this.fromHash = fromHash;
            this.toHash = toHash;
            this.jarName = jarName;
        }
    }

    public NativeUpdateInstall(UpdateService service, Path origin, Path mods, Consumer<String> log) {
        this(service, origin, mods, !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"), log);
    }

    NativeUpdateInstall(UpdateService service, Path origin, Path mods, boolean automatic, Consumer<String> log) {
        this.service = service;
        this.log = log;
        this.jar = installedJar(origin, mods);
        this.automatic = automatic;
        Path updates = service.dir().toPath();
        this.work = updates.resolve("native");
        this.candidate = work.resolve("Allium-staged.jar");
        this.journal = work.resolve("pending.properties");
        this.previous = updates.resolve("previous").resolve("Allium-native.jar");
        this.previousJournal = previous.resolveSibling("native.properties");
        if (jar != null) restorePending();
    }

    private static Path installedJar(Path origin, Path mods) {
        if (origin == null || mods == null || !Files.isRegularFile(origin, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            Path real = origin.toRealPath();
            return real.startsWith(mods.toRealPath()) && real.getFileName().toString().endsWith(".jar") ? real : null;
        } catch (IOException unavailable) {
            return null;
        }
    }

    public boolean supported() { return jar != null; }
    public boolean automatic() { return automatic && supported(); }
    public Path candidate() { return candidate; }
    public Path installed() { return jar; }

    public synchronized String staged() {
        return pending == null ? null : pending.toVersion;
    }

    public void registerShutdownHook() {
        if (automatic()) Runtime.getRuntime().addShutdownHook(new Thread(this::installAtShutdown, "Allium-Native-Update"));
    }

    /** Run on the updater worker. The installer sees the new file only after checksum verification and the journal commit. */
    public UpdateStager.Outcome stage(Release release, UpdateHttp.Progress progress) {
        if (!supported()) return UpdateStager.Outcome.failed("Allium is not running from an installed JAR in mods/");
        synchronized (this) {
            if (pending != null || stopping) return UpdateStager.Outcome.failed("an update is already staged or the server is stopping");
        }
        if (!release.version.isNewerThan(service.current())) return UpdateStager.Outcome.failed("release is not newer than the running version");
        try {
            String fromHash = digest(jar);
            UpdateStager.Outcome fetched = new UpdateStager(service.http()).stage(release, service.platform(), jar.toFile(),
                    candidate.toFile(), work.toFile(), Collections.<UpdateStager.Extra>emptyList(), progress);
            if (!fetched.ok) return fetched;
            commit(release.version.toString(), fromHash, fetched.sha256);
            return fetched;
        } catch (IOException unavailable) {
            return UpdateStager.Outcome.failed(unavailable.getMessage());
        }
    }

    /** Cancels a pending replacement or stages the verified backup of the last installed replacement. */
    public synchronized boolean rollback() throws IOException {
        if (!supported() || stopping) throw new IOException("the installed JAR is unavailable or the server is stopping");
        if (pending != null) {
            Files.deleteIfExists(journal);
            pending = null;
            Files.deleteIfExists(candidate);
            return false;
        }
        Pending history = read(previousJournal);
        if (history == null || !history.toVersion.equals(service.current().toString()) || !history.toHash.equals(digest(jar))
                || !history.fromHash.equals(digest(previous))) {
            throw new IOException("there is no verified previous JAR for this installation");
        }
        Path backup = backup(jar.getFileName().toString());
        Files.createDirectories(backup.getParent());
        copyAtomically(jar, backup, history.toHash);
        copyAtomically(previous, candidate, history.fromHash);
        commit(history.fromVersion, history.toHash, history.fromHash);
        return true;
    }

    private synchronized void commit(String version, String fromHash, String toHash) throws IOException {
        if (stopping || pending != null) throw new IOException("the server is stopping or an update is already staged");
        String jarName = jar.getFileName().toString();
        if (!fromHash.equals(digest(jar)) || !fromHash.equals(digest(backup(jarName)))) {
            throw new IOException("the installed JAR changed during staging");
        }
        if (!toHash.equals(digest(candidate))) throw new IOException("the staged JAR changed after verification");
        Pending next = new Pending(service.current().toString(), version, fromHash, toHash, jarName);
        write(journal, next);
        pending = next;
    }

    private void restorePending() {
        try {
            Pending saved = read(journal);
            if (saved == null || !saved.jarName.equals(jar.getFileName().toString())) return;
            String runningHash = digest(jar);
            if (saved.toVersion.equals(service.current().toString()) && saved.toHash.equals(runningHash)) {
                Path backup = backup(saved.jarName);
                if (!saved.fromHash.equals(digest(backup))) throw new IOException("the saved previous JAR no longer matches its checksum");
                Files.createDirectories(previous.getParent());
                copyAtomically(backup, previous, saved.fromHash);
                write(previousJournal, saved);
                Files.deleteIfExists(journal);
                Files.deleteIfExists(candidate);
            } else if (saved.fromVersion.equals(service.current().toString()) && saved.fromHash.equals(runningHash)
                    && saved.toHash.equals(digest(candidate))) {
                pending = saved;
            } else {
                log.accept("The staged Allium update does not match this installation. Download it again to replace the staged copy.");
            }
        } catch (IOException invalid) {
            log.accept("Could not read the staged Allium update: " + invalid.getMessage());
        }
    }

    /** The launcher still loads the same filename. The journal is reconciled after that version starts. */
    synchronized void installAtShutdown() {
        stopping = true;
        if (!automatic() || pending == null) return;
        try {
            if (!pending.fromHash.equals(digest(jar)) || !pending.toHash.equals(digest(candidate))) {
                throw new IOException("the installed or staged JAR changed after verification");
            }
            copyAtomically(candidate, jar, pending.toHash);
            log.accept("Installed Allium " + pending.toVersion + " in " + jar.getFileName() + ".");
        } catch (IOException failure) {
            log.accept("Could not replace " + jar + ": " + failure.getMessage() + ". The update is staged at " + candidate + ".");
        }
    }

    private Path backup(String name) { return work.resolve("previous").resolve(name); }

    private static String digest(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > UpdateStager.MAX_JAR_BYTES) {
            throw new IOException("missing or oversized JAR: " + file.getFileName());
        }
        return UpdateStager.sha256(file.toFile());
    }

    private static void copyAtomically(Path source, Path target, String expectedHash) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), ".allium-update-", ".tmp");
        try {
            Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            if (!expectedHash.equals(digest(temp))) throw new IOException("checksum changed while copying " + source.getFileName());
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static Pending read(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (Files.size(file) > 4096) throw new IOException("update journal is too large");
        Properties values = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            values.load(in);
        } catch (IllegalArgumentException bad) {
            throw new IOException("update journal is invalid", bad);
        }
        String fromVersion = values.getProperty("from-version", "");
        String toVersion = values.getProperty("to-version", "");
        String fromHash = values.getProperty("from-sha256", "");
        String toHash = values.getProperty("to-sha256", "");
        if (ReleaseVersion.parse(fromVersion) == null || ReleaseVersion.parse(toVersion) == null
                || !UpdateStager.isSha256(fromHash) || !UpdateStager.isSha256(toHash)) {
            throw new IOException("update journal is invalid");
        }
        return new Pending(fromVersion, toVersion, fromHash, toHash, values.getProperty("jar", ""));
    }

    private static void write(Path file, Pending pending) throws IOException {
        Properties values = new Properties();
        values.setProperty("from-version", pending.fromVersion);
        values.setProperty("to-version", pending.toVersion);
        values.setProperty("from-sha256", pending.fromHash);
        values.setProperty("to-sha256", pending.toHash);
        values.setProperty("jar", pending.jarName);
        Path temp = Files.createTempFile(file.getParent(), ".allium-update-", ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temp)) {
                values.store(output, null);
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
