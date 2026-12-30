package codes.castled.allium.chatshare;

import java.nio.file.Path;
import java.util.function.BiFunction;

/** Optional server mod entry point. No dependency on a particular loader or Minecraft mappings. */
public final class NativeChatBridge {
    private NativeChatBridge() {}

    private static volatile BiFunction<Path, ChatHost, AutoCloseable> factory;
    private static volatile AutoCloseable running;

    public static void register(BiFunction<Path, ChatHost, AutoCloseable> provider) { factory = provider; }
    public static boolean needsHost() { return factory != null && running == null; }

    public static synchronized void start(Path root, ChatHost host) {
        if (!needsHost()) return;
        try {
            running = factory.apply(root, host);
        } catch (RuntimeException failure) {
            factory = null;
            System.err.println("[Allium] Discord startup failed: " + failure.getClass().getSimpleName());
        }
    }

    public static synchronized void stop() {
        try {
            if (running != null) running.close();
        } catch (Exception failure) {
            System.err.println("[Allium] Discord shutdown failed: " + failure.getClass().getSimpleName());
        } finally { running = null; }
    }
}
