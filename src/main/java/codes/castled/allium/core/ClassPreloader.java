package codes.castled.allium.core;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.logging.Logger;

/** Keep late-loaded Bukkit classes available if an external uploader truncates the live JAR. */
public final class ClassPreloader {
    private static final String ROOT = "codes/castled/allium/";
    private static final Set<String> OTHER_RUNTIMES = Set.of("legacy", "fabric", "neoforge", "minecraft", "brigadier");

    private ClassPreloader() {}

    public static void preload(Logger log) {
        try {
            var source = ClassPreloader.class.getProtectionDomain().getCodeSource();
            if (source == null || !"file".equals(source.getLocation().getProtocol())) return;
            var path = Path.of(source.getLocation().toURI());
            if (!Files.isRegularFile(path)) return; // Unpacked development classes.
            try (var jar = new JarFile(path.toFile())) {
                int count = load(jar, ClassPreloader.class.getClassLoader(), log);
                log.info("Preloaded " + count + " Allium classes for JAR replacement.");
            }
        } catch (IOException | URISyntaxException | RuntimeException e) {
            log.warning("Could not preload Allium classes. Avoid overwriting the running JAR: " + e);
        }
    }

    static int load(JarFile jar, ClassLoader loader, Logger log) {
        int count = 0;
        var entries = jar.entries();
        while (entries.hasMoreElements()) {
            String name = entries.nextElement().getName();
            if (!name.startsWith(ROOT) || !name.endsWith(".class")) continue;
            int slash = name.indexOf('/', ROOT.length());
            if (slash >= 0 && OTHER_RUNTIMES.contains(name.substring(ROOT.length(), slash))) continue;
            try {
                // Defining classes without initialization leaves optional hooks and static state dormant.
                Class.forName(name.substring(0, name.length() - 6).replace('/', '.'), false, loader);
                count++;
            } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
                log.fine("Skipped " + name + " during preload: " + unavailable);
            }
        }
        return count;
    }
}
