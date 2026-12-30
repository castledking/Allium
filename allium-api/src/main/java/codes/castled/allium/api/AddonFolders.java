package codes.castled.allium.api;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSource;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * Where a directory addon keeps its files: {@code plugins/Allium/addons/<Name>/}, beside the addon
 * JARs, rather than the {@code plugins/<Name>/} Bukkit gives every plugin. Bukkit's getter is final, so
 * {@link AlliumAddon} repoints the folder as the addon is constructed, before any of its own code runs,
 * whoever loads it (Allium, or a plugin manager reloading it). An older {@code plugins/<Name>/} moves
 * across once.
 */
final class AddonFolders {
    /** The plugin.yml key that marks an addon for {@code plugins/Allium/addons/}. */
    static final String ADDON_DIR_KEY = "allium-addon-dir";

    private AddonFolders() {
    }

    /** What {@link #migrate} did with the old folder. */
    enum Outcome {
        /** No old folder, or it is the new one. */
        NOTHING,
        /** Renamed into place. */
        MOVED,
        /** Copied into place (another disk); the old folder stays. */
        COPIED,
        /** Both had files: the old folder's other files moved in, and the clashing ones stayed behind. */
        BOTH
    }

    /** {@code plugins/Allium/addons/<name>}, next to the {@code plugins/<name>} Bukkit chose. */
    static File folderFor(File bukkitFolder, String name) {
        File plugins = bukkitFolder.getAbsoluteFile().getParentFile();
        // Spigot already puts a dynamically loaded plugin's data alongside the JAR.
        if (plugins.getName().equals("addons") && plugins.getParentFile() != null
                && plugins.getParentFile().getName().equals("Allium")) return new File(plugins, name);
        return new File(new File(new File(plugins, "Allium"), "addons"), name);
    }

    static Outcome recoverNested(Path target) throws IOException {
        Path nested = target.getParent().resolve("Allium/addons").resolve(target.getFileName());
        return migrate(nested, target);
    }

    /** Repoints a directory addon's data folder and config.yml; logs what moved. Leaves other plugins alone. */
    static void adopt(JavaPlugin plugin, boolean migrateStandalone) {
        File current = plugin.getDataFolder();
        if (current == null || !wantsAddonFolder(plugin)) return;
        File target = folderFor(current, plugin.getName());
        if (same(current, target)) {
            try {
                Outcome recovered = recoverNested(target.toPath());
                if (recovered == Outcome.BOTH) {
                    plugin.getLogger().warning("Kept conflicting files in Allium/addons/Allium/addons/" + plugin.getName()
                            + ". Check that folder for older settings. Using " + shown(target) + ".");
                } else if (recovered != Outcome.NOTHING) {
                    plugin.getLogger().info("Recovered the nested Spigot addon folder into " + shown(target) + ".");
                }
            } catch (IOException failed) {
                throw new IllegalStateException("Could not recover the nested Spigot addon folder for " + plugin.getName(), failed);
            }
            return;
        }
        Field dataFolder;
        Field configFile;
        try {
            dataFolder = field("dataFolder");
            configFile = field("configFile");
        } catch (ReflectiveOperationException | RuntimeException blocked) {
            plugin.getLogger().warning("Keeping " + shown(current) + " as the data folder (" + blocked + ").");
            return;
        }
        Outcome outcome;
        try {
            outcome = migrateStandalone ? migrate(current.toPath(), target.toPath()) : Outcome.NOTHING;
        } catch (IOException failed) {
            plugin.getLogger().warning("Could not move " + shown(current) + " to " + shown(target) + " ("
                    + failed.getMessage() + "); keeping " + shown(current) + " for now.");
            return;
        }
        try {
            dataFolder.set(plugin, target);
            configFile.set(plugin, new File(target, "config.yml"));
        } catch (IllegalAccessException blocked) {
            plugin.getLogger().severe("Could not switch to " + shown(target) + " (" + blocked + ").");
            return;
        }
        switch (outcome) {
            case MOVED:
                plugin.getLogger().info("Moved " + shown(current) + " to " + shown(target) + ".");
                break;
            case COPIED:
                plugin.getLogger().info("Copied " + shown(current) + " to " + shown(target)
                        + "; the old folder is no longer read and can be deleted.");
                break;
            case BOTH:
                plugin.getLogger().warning("Moved " + shown(current) + " into " + shown(target) + " except files both"
                        + " folders have; Allium uses the copies in " + shown(target) + " and no longer reads "
                        + shown(current) + ".");
                break;
            default:
                break;
        }
    }

    /**
     * Moves {@code old} to {@code target} when the target has nothing in it yet. Across disks the copy
     * goes to a sibling folder first and is renamed into place only once complete, so a failed copy
     * never leaves a half-filled target behind.
     */
    static Outcome migrate(Path old, Path target) throws IOException {
        if (!Files.isDirectory(old) || same(old.toFile(), target.toFile())) return Outcome.NOTHING;
        if (Files.isDirectory(target) && !emptyDirectory(target)) return merge(old, target);
        if (Files.exists(target)) Files.delete(target);
        Files.createDirectories(target.getParent());
        try {
            Files.move(old, target);
            return Outcome.MOVED;
        } catch (IOException acrossDisks) {
            Path partial = target.resolveSibling(target.getFileName() + ".partial");
            deleteTree(partial);
            try {
                copyTree(old, partial);
                Files.move(partial, target);
            } catch (IOException failed) {
                deleteTree(partial);
                throw failed;
            }
            return Outcome.COPIED;
        }
    }

    /**
     * Both folders have files (Allium may have written the addon's config.yml first): every file or
     * folder the target lacks moves in, a name both have stays in the old folder, and the old folder
     * goes once it is empty.
     */
    private static Outcome merge(Path old, Path target) throws IOException {
        boolean clash = false;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(old)) {
            for (Path entry : entries) {
                Path into = target.resolve(entry.getFileName().toString());
                if (Files.exists(into)) {
                    clash = true;
                    continue;
                }
                try {
                    Files.move(entry, into);
                } catch (IOException acrossDisks) {
                    if (Files.isDirectory(entry)) copyTree(entry, into);
                    else Files.copy(entry, into, StandardCopyOption.COPY_ATTRIBUTES);
                    deleteTree(entry);
                }
            }
        }
        if (!clash && emptyDirectory(old)) Files.delete(old);
        return clash ? Outcome.BOTH : Outcome.MOVED;
    }

    /** {@code allium-addon-dir: true} in plugin.yml, or a JAR that sits in {@code plugins/Allium/addons/}. */
    private static boolean wantsAddonFolder(JavaPlugin plugin) {
        try (InputStream in = plugin.getResource("plugin.yml")) {
            if (in != null && YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getBoolean(ADDON_DIR_KEY, false)) {
                return true;
            }
        } catch (IOException | RuntimeException unreadable) {
            // Fall back to where the JAR is.
        }
        try {
            CodeSource source = plugin.getClass().getProtectionDomain().getCodeSource();
            URL location = source == null ? null : source.getLocation();
            if (location == null || !"file".equalsIgnoreCase(location.getProtocol())) return false;
            Path jar = Path.of(location.toURI()).toAbsolutePath().normalize();
            Path parent = jar.getParent();
            return parent != null && parent.getFileName() != null && parent.getFileName().toString().equals("addons")
                    && parent.getParent() != null && parent.getParent().getFileName() != null
                    && parent.getParent().getFileName().toString().equals("Allium");
        } catch (Exception unknown) {
            return false;
        }
    }

    private static Field field(String name) throws NoSuchFieldException {
        Field field = JavaPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static boolean same(File a, File b) {
        return a.getAbsoluteFile().toPath().normalize().equals(b.getAbsoluteFile().toPath().normalize());
    }

    /** {@code plugins/Name/}, or {@code plugins/Allium/addons/Name/}, as an operator sees it. */
    private static String shown(File folder) {
        Path path = folder.getAbsoluteFile().toPath().normalize();
        StringBuilder shown = new StringBuilder();
        for (Path part = path; part != null && part.getFileName() != null; part = part.getParent()) {
            shown.insert(0, part.getFileName() + "/");
            if (part.getFileName().toString().equals("plugins")) break;
        }
        return shown.toString();
    }

    private static boolean emptyDirectory(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return false;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
            return !entries.iterator().hasNext();
        }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, to.resolve(from.relativize(file).toString()), StandardCopyOption.COPY_ATTRIBUTES);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteTree(Path folder) throws IOException {
        if (!Files.exists(folder)) return;
        try (Stream<Path> walk = Files.walk(folder)) {
            for (Path path : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
        }
    }
}
