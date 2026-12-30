package codes.castled.allium.core;

import codes.castled.allium.PluginStart;
import codes.castled.allium.util.AlliumLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClassPreloaderTest {
    public static class ShutdownOnly {
        static {
            if (System.getProperty("allium.preload.test.forbidInitialization") != null) throw new IllegalStateException();
        }
        public static String report() { return "closed"; }
    }

    @Test void shutdownClassCanBeUsedAfterTheJarDisappears(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("Allium.jar");
        String name = ShutdownOnly.class.getName();
        String entry = name.replace('.', '/') + ".class";
        try (var out = new JarOutputStream(Files.newOutputStream(path));
             var bytes = getClass().getResourceAsStream("/" + entry)) {
            out.putNextEntry(new JarEntry("codes/castled/allium/optional/Unavailable.class"));
            out.closeEntry(); // Simulate an unresolvable optional adapter.
            out.putNextEntry(new JarEntry(entry));
            bytes.transferTo(out);
        }
        try (var loader = new URLClassLoader(new java.net.URL[]{path.toUri().toURL()}, null)) {
            System.setProperty("allium.preload.test.forbidInitialization", "true");
            try (var jar = new JarFile(path.toFile())) {
                assertEquals(1, ClassPreloader.load(jar, loader, Logger.getAnonymousLogger()));
            } finally {
                System.clearProperty("allium.preload.test.forbidInitialization");
            }
            loader.close();
            Files.delete(path);
            assertEquals("closed", Class.forName(name, true, loader).getMethod("report").invoke(null));
        }
    }

    @Test void linkageFailureDoesNotPreventLaterModulesFromClosing() {
        var plugin = mock(PluginStart.class);
        var log = mock(AlliumLogger.class);
        when(plugin.logger()).thenReturn(log);
        var manager = new ModuleManager(plugin);
        var first = mock(AbstractModule.class);
        when(first.getName()).thenReturn("preferences");
        when(first.isEnabled()).thenReturn(true);
        doThrow(new NoClassDefFoundError("PreferenceStore$CloseReport")).when(first).disable();
        var second = mock(AbstractModule.class);
        when(second.getName()).thenReturn("travel");
        when(second.isEnabled()).thenReturn(true);
        manager.registerModule(first);
        manager.registerModule(second);
        manager.unloadModules();
        verify(log).severe(contains("PreferenceStore$CloseReport"));
        verify(second).disable();
    }
}
