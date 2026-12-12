package codes.castled.allium.portable.update;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Downloads a release's JARs, verifies them, and stages them for the next start.
 *
 * <p>Every JAR must match its SHA-256 in the release's {@code SHA256SUMS.txt}, open as a sane ZIP
 * (entry, size and compression-ratio limits, every CRC read), and declare the expected id and
 * version. Nothing is staged unless every file passes. The running JAR is copied to
 * {@code previous/} first, so the update can be rolled back.</p>
 */
public final class UpdateStager {

    public static final String CHECKSUMS = "SHA256SUMS.txt";
    static final long MAX_JAR_BYTES = 64L * 1024 * 1024;
    static final int MAX_CHECKSUM_BYTES = 64 * 1024;
    static final int MAX_ENTRIES = 50_000;
    static final long MAX_EXPANDED_BYTES = 512L * 1024 * 1024;
    static final long RATIO_CHECK_BYTES = 1024L * 1024;
    static final int MAX_RATIO = 200;

    /** Another JAR staged with the main one, such as an installed addon at the same version. */
    public static final class Extra {
        public final String assetName;
        public final String pluginName;
        public final File targetDir;

        public Extra(String assetName, String pluginName, File targetDir) {
            this.assetName = assetName;
            this.pluginName = pluginName;
            this.targetDir = targetDir;
        }
    }

    public static final class Outcome {
        public final boolean ok;
        public final String message;
        public final File staged;
        public final List<String> extras;
        final String sha256;

        Outcome(boolean ok, String message, File staged, List<String> extras) {
            this(ok, message, staged, extras, null);
        }

        Outcome(boolean ok, String message, File staged, List<String> extras, String sha256) {
            this.ok = ok;
            this.message = message;
            this.staged = staged;
            this.extras = extras;
            this.sha256 = sha256;
        }

        static Outcome failed(String message) {
            return new Outcome(false, message, null, new ArrayList<String>());
        }
    }

    private final UpdateHttp http;

    public UpdateStager(UpdateHttp http) {
        this.http = http;
    }

    /**
     * Stages {@code release} for {@code platform}: the main JAR goes to {@code target} (for Bukkit,
     * the update folder under the running JAR's file name), each extra into its own directory.
     * {@code workDir} holds downloads in progress and {@code previous/}.
     */
    public Outcome stage(Release release, UpdatePlatform platform, File runningJar, File target, File workDir,
                         List<Extra> extras, UpdateHttp.Progress progress) {
        String mainName = platform.assetName(release.version);
        Release.Asset main = release.asset(mainName);
        if (main == null) return Outcome.failed("release " + release.tag + " has no " + mainName);
        Release.Asset sums = release.asset(CHECKSUMS);
        if (sums == null) return Outcome.failed("release " + release.tag + " has no " + CHECKSUMS);
        List<Release.Asset> extraAssets = new ArrayList<Release.Asset>();
        for (Extra extra : extras) {
            Release.Asset asset = release.asset(extra.assetName);
            if (asset == null) return Outcome.failed("release " + release.tag + " has no " + extra.assetName);
            extraAssets.add(asset);
        }
        List<File> downloads = new ArrayList<File>();
        try {
            if (!workDir.isDirectory() && !workDir.mkdirs()) return Outcome.failed("could not create " + workDir);
            File sumsFile = new File(workDir, ".download-" + CHECKSUMS);
            downloads.add(sumsFile);
            http.download(sums.url, sumsFile, MAX_CHECKSUM_BYTES, null);
            Map<String, String> digests = parseChecksums(new String(Files.readAllBytes(sumsFile.toPath()), StandardCharsets.UTF_8));

            File mainFile = new File(workDir, ".download-" + mainName);
            downloads.add(mainFile);
            http.download(main.url, mainFile, MAX_JAR_BYTES, progress);
            verify(mainFile, mainName, digests);
            checkDescriptor(mainFile, platform, release.version, "Allium");

            List<File> extraFiles = new ArrayList<File>();
            for (int i = 0; i < extras.size(); i++) {
                Extra extra = extras.get(i);
                File file = new File(workDir, ".download-" + extra.assetName);
                downloads.add(file);
                http.download(extraAssets.get(i).url, file, MAX_JAR_BYTES, null);
                verify(file, extra.assetName, digests);
                checkPluginYml(file, extra.pluginName, release.version);
                extraFiles.add(file);
            }

            backup(runningJar, new File(workDir, "previous"));
            move(mainFile, target);
            List<String> staged = new ArrayList<String>();
            for (int i = 0; i < extras.size(); i++) {
                Extra extra = extras.get(i);
                if (!extra.targetDir.isDirectory() && !extra.targetDir.mkdirs()) throw new IOException("could not create " + extra.targetDir);
                move(extraFiles.get(i), new File(extra.targetDir, extra.assetName));
                staged.add(extra.assetName);
            }
            return new Outcome(true, "staged " + mainName, target, staged, digests.get(mainName));
        } catch (IOException | RuntimeException failure) {
            String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            return Outcome.failed(reason);
        } finally {
            for (File file : downloads) {
                if (file.exists() && !file.delete()) file.deleteOnExit();
            }
        }
    }

    /** Copies the backup of the running JAR into {@code target}, for the next start to swap in. */
    public static Outcome rollback(File workDir, File runningJar, File target) {
        File backup = new File(new File(workDir, "previous"), runningJar.getName());
        if (!backup.isFile()) return Outcome.failed("there is no previous JAR in " + backup.getParentFile());
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("could not create " + parent);
            Files.copy(backup.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return new Outcome(true, "staged " + backup.getName(), target, new ArrayList<String>());
        } catch (IOException failure) {
            return Outcome.failed(failure.getMessage());
        }
    }

    static Map<String, String> parseChecksums(String content) throws IOException {
        Map<String, String> out = new HashMap<String, String>();
        for (String raw : content.split("\r?\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split("\\s+");
            if (parts.length < 2 || !isSha256(parts[0])) throw new IOException("malformed line in " + CHECKSUMS);
            String name = parts[parts.length - 1];
            if (name.startsWith("*")) name = name.substring(1);
            out.put(name, parts[0].toLowerCase(Locale.ROOT));
        }
        return out;
    }

    static boolean isSha256(String value) {
        if (value.length() != 64) return false;
        for (int i = 0; i < 64; i++) if (Character.digit(value.charAt(i), 16) < 0) return false;
        return true;
    }

    private static void verify(File file, String name, Map<String, String> digests) throws IOException {
        String expected = digests.get(name);
        if (expected == null) throw new IOException(CHECKSUMS + " has no entry for " + name);
        String actual = sha256(file);
        if (!expected.equals(actual)) throw new IOException("checksum mismatch for " + name);
        checkZip(file);
    }

    static String sha256(File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IOException("SHA-256 is unavailable");
        }
        InputStream in = new FileInputStream(file);
        try {
            byte[] buffer = new byte[16384];
            int read;
            while ((read = in.read(buffer)) != -1) digest.update(buffer, 0, read);
        } finally {
            in.close();
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest.digest()) hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        return hex.toString();
    }

    /** Reads every entry, so a corrupt or hostile archive fails here rather than at the next start. */
    static void checkZip(File file) throws IOException {
        ZipFile zip = new ZipFile(file);
        try {
            if (zip.size() > MAX_ENTRIES) throw new IOException(file.getName() + " has too many entries");
            long expanded = 0;
            byte[] buffer = new byte[16384];
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith("/") || name.contains("..") || name.contains("\\")) throw new IOException(file.getName() + " has an unsafe entry name");
                if (entry.isDirectory()) continue;
                long size = 0;
                InputStream in = zip.getInputStream(entry);
                try {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        size += read;
                        expanded += read;
                        if (expanded > MAX_EXPANDED_BYTES) throw new IOException(file.getName() + " expands too far");
                    }
                } finally {
                    in.close();
                }
                long compressed = Math.max(1, entry.getCompressedSize());
                if (size > RATIO_CHECK_BYTES && size / compressed > MAX_RATIO) throw new IOException(file.getName() + " has an entry that expands too far");
            }
        } finally {
            zip.close();
        }
    }

    static void checkDescriptor(File jar, UpdatePlatform platform, ReleaseVersion version, String pluginName) throws IOException {
        switch (platform) {
            case PAPER:
            case LEGACY:
                checkPluginYml(jar, pluginName, version);
                return;
            case FABRIC: {
                Map<String, Object> mod = MiniJson.object(MiniJson.parse(readEntry(jar, "fabric.mod.json")));
                expect(jar, "allium".equals(MiniJson.string(mod, "id")), "is not the Allium mod");
                expectVersion(jar, MiniJson.string(mod, "version"), version);
                String bootstrap = "codes.castled.allium.fabric.bootstrap.FabricBootstrap";
                Map<String, Object> entrypoints = mod == null ? null : MiniJson.object(mod.get("entrypoints"));
                List<Object> server = entrypoints == null ? null : MiniJson.array(entrypoints.get("server"));
                expect(jar, server != null && server.contains(bootstrap), "has no Allium Fabric server entrypoint");
                checkMainClass(jar, bootstrap);
                if (mod.containsKey("jars")) checkFabricNestedJars(jar, MiniJson.array(mod.get("jars")));
                return;
            }
            case NEOFORGE: {
                String id = null;
                String declared = null;
                for (String raw : readEntry(jar, platform.descriptor).split("\r?\n")) {
                    String line = raw.trim();
                    if (line.startsWith("[[")) {
                        if ("allium".equals(id) && declared != null) break;
                        id = null;
                        declared = null;
                    } else if (line.startsWith("modId")) {
                        id = tomlString(line);
                    } else if (line.startsWith("version") && !line.startsWith("versionRange")) {
                        declared = tomlString(line);
                    }
                }
                expect(jar, "allium".equals(id), "is not the Allium mod");
                expectVersion(jar, declared, version);
                checkMainClass(jar, "codes.castled.allium.neoforge.bootstrap.NeoForgeBootstrap");
                return;
            }
            default:
                throw new IOException("unknown platform");
        }
    }

    private static void checkFabricNestedJars(File jar, List<Object> nested) throws IOException {
        expect(jar, nested != null, "has an invalid Fabric nested JAR list");
        try (ZipFile zip = new ZipFile(jar)) {
            for (Object item : nested) {
                String path = MiniJson.string(MiniJson.object(item), "file");
                expect(jar, path != null && path.endsWith(".jar"), "has an invalid Fabric nested JAR declaration");
                ZipEntry entry = zip.getEntry(path);
                expect(jar, entry != null && !entry.isDirectory(), "is missing a declared nested JAR");
            }
        }
    }

    static void checkPluginYml(File jar, String pluginName, ReleaseVersion version) throws IOException {
        String name = null;
        String declared = null;
        String main = null;
        for (String raw : readEntry(jar, "plugin.yml").split("\r?\n")) {
            if (raw.startsWith(" ") || raw.startsWith("\t")) continue;
            int colon = raw.indexOf(':');
            if (colon <= 0) continue;
            String key = raw.substring(0, colon).trim();
            String value = unquote(raw.substring(colon + 1).trim());
            if (key.equals("name")) name = value;
            else if (key.equals("version")) declared = value;
            else if (key.equals("main")) main = value;
        }
        expect(jar, name != null && name.equalsIgnoreCase(pluginName), "declares plugin '" + name + "', not '" + pluginName + "'");
        expectVersion(jar, declared, version);
        expect(jar, main != null && !main.isEmpty(), "has no main class");
        checkMainClass(jar, main);
    }

    private static void checkMainClass(File jar, String main) throws IOException {
        ZipFile zip = new ZipFile(jar);
        try {
            expect(jar, zip.getEntry(main.replace('.', '/') + ".class") != null, "is missing its main class");
        } finally {
            zip.close();
        }
    }

    private static void expectVersion(File jar, String declared, ReleaseVersion version) throws IOException {
        ReleaseVersion parsed = ReleaseVersion.parse(declared);
        expect(jar, parsed != null && parsed.equals(version), "declares version '" + declared + "', not " + version);
    }

    private static void expect(File jar, boolean ok, String problem) throws IOException {
        if (!ok) throw new IOException(jar.getName().replace(".download-", "") + " " + problem);
    }

    private static String tomlString(String line) {
        int eq = line.indexOf('=');
        return eq < 0 ? null : unquote(line.substring(eq + 1).trim());
    }

    private static String unquote(String value) {
        int hash = value.indexOf(" #");
        if (hash >= 0) value = value.substring(0, hash).trim();
        if (value.length() >= 2 && (value.charAt(0) == '"' || value.charAt(0) == '\'') && value.charAt(value.length() - 1) == value.charAt(0)) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static String readEntry(File jar, String name) throws IOException {
        ZipFile zip = new ZipFile(jar);
        try {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) throw new IOException(jar.getName().replace(".download-", "") + " has no " + name);
            BufferedReader reader = new BufferedReader(new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8));
            try {
                StringBuilder out = new StringBuilder();
                char[] buffer = new char[8192];
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    out.append(buffer, 0, read);
                    if (out.length() > 1024 * 1024) throw new IOException(name + " is too large");
                }
                return out.toString();
            } finally {
                reader.close();
            }
        } finally {
            zip.close();
        }
    }

    private static void backup(File runningJar, File dir) throws IOException {
        if (runningJar == null || !runningJar.isFile()) return;
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("could not create " + dir);
        File[] old = dir.listFiles();
        if (old != null) for (File file : old) if (file.isFile() && !file.getName().equals(runningJar.getName())) file.delete();
        Files.copy(runningJar.toPath(), new File(dir, runningJar.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void move(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("could not create " + parent);
        File temp = new File(parent, "." + to.getName() + ".part");
        Files.copy(from.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.move(temp.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(temp.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
