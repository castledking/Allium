package codes.castled.allium;

import org.bstats.bukkit.Metrics;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.logging.Level;

/**
 * The Java 8 {@link JavaPlugin} entry point of both Bukkit-family JARs: {@code Allium-Paper}
 * (Minecraft 1.20–26.3, the full runtime) and {@code Allium-Legacy} (1.12.2–1.19.4, the
 * compatibility runtime). It starts the runtime the JAR contains, or tells the server owner which
 * JAR to install instead.
 *
 * <p>Compiled with {@code --release 8} against the Spigot 1.12.2 API and with no direct reference
 * to either runtime, so a Java 8 server can load it and read its advice without touching Java 17
 * bytecode. Runtime classes are looked up as resources first, never loaded just to test for them.
 */
public final class AlliumBootstrap extends JavaPlugin {

    static final String MODERN_RUNTIME_CLASS = "codes.castled.allium.PluginStart";
    static final String LEGACY_RUNTIME_CLASS = "codes.castled.allium.legacy.LegacyBukkitRuntime";
    static final String DOWNLOADS = "https://modrinth.com/plugin/allium-essentials/versions";
    /** Allium's id on bStats: https://bstats.org/plugin/bukkit/Allium */
    static final int BSTATS_PLUGIN_ID = 35813;

    /** What this JAR does on this server. */
    enum Choice {
        MODERN, LEGACY, UNSUPPORTED_VERSION, NEEDS_PAPER_JAR, NEEDS_LEGACY_JAR, NEEDS_NEWER_JAVA
    }

    private AlliumRuntime runtime;
    private String refusal;

    /**
     * The runtime to start: the full one on Minecraft 1.20+ with Java 17+, the compatibility one on
     * 1.12.2–1.19.4, provided this JAR contains it.
     */
    static Choice choose(ServerVersion version, int javaMajor, boolean hasModern, boolean hasLegacy) {
        if (!version.isSupported()) return Choice.UNSUPPORTED_VERSION;
        if (hasModern && version.supportsModernRuntime(javaMajor)) return Choice.MODERN;
        if (!version.isAtLeast(1, 20, 0)) return hasLegacy ? Choice.LEGACY : Choice.NEEDS_LEGACY_JAR;
        if (!hasModern) return Choice.NEEDS_PAPER_JAR;
        return hasLegacy ? Choice.LEGACY : Choice.NEEDS_NEWER_JAVA;
    }

    /** The line logged when this JAR cannot run here, or null when it can. */
    static String refusal(Choice choice, ServerVersion parsed, int javaMajor, String pluginVersion) {
        String version = parsed.patch == 0 ? parsed.major + "." + parsed.minor
                : parsed.major + "." + parsed.minor + "." + parsed.patch;
        switch (choice) {
            case UNSUPPORTED_VERSION:
                return "Allium requires Minecraft 1.12.2 or newer (detected " + parsed.raw + "). Disabling plugin.";
            case NEEDS_LEGACY_JAR:
                return "This Allium JAR runs Minecraft 1.20 to 26.3. For Minecraft " + version
                        + ", install Allium-Legacy-" + pluginVersion + ".jar instead: " + DOWNLOADS;
            case NEEDS_PAPER_JAR:
                return "This is Allium-Legacy, for Minecraft 1.12.2 to 1.19.4. For Minecraft " + version
                        + ", install Allium-Paper-" + pluginVersion + ".jar instead: " + DOWNLOADS;
            case NEEDS_NEWER_JAVA:
                return "Allium needs Java 17 or newer on Minecraft " + version + " (this server runs Java "
                        + javaMajor + ").";
            default:
                return null;
        }
    }

    private AlliumRuntime resolveRuntime() {
        if (runtime != null || refusal != null) {
            return runtime;
        }
        ServerVersion version = ServerVersion.parse(getServer().getBukkitVersion());
        int javaMajor = ServerVersion.currentJavaMajor();
        boolean hasLegacy = contains(LEGACY_RUNTIME_CLASS);
        Choice choice = choose(version, javaMajor, contains(MODERN_RUNTIME_CLASS), hasLegacy);
        if (choice == Choice.MODERN) {
            try {
                Class<?> modernClass = Class.forName(MODERN_RUNTIME_CLASS, true, getClass().getClassLoader());
                Constructor<?> ctor = modernClass.getConstructor(JavaPlugin.class);
                runtime = (AlliumRuntime) ctor.newInstance(this);
                return runtime;
            } catch (Throwable failure) {
                getLogger().log(Level.SEVERE, "Failed to initialize the Allium runtime on Minecraft " + version
                        + " (Java " + javaMajor + ")" + (hasLegacy ? "; falling back to the compatibility runtime." : "."),
                        failure);
                if (!hasLegacy) {
                    refusal = "Allium could not start; see the error above.";
                    return null;
                }
                choice = Choice.LEGACY;
            }
        }
        if (choice == Choice.LEGACY) {
            try {
                Class<?> legacyClass = Class.forName(LEGACY_RUNTIME_CLASS, true, getClass().getClassLoader());
                Constructor<?> ctor = legacyClass.getConstructor(JavaPlugin.class, ServerVersion.class, int.class);
                runtime = (AlliumRuntime) ctor.newInstance(this, version, javaMajor);
                return runtime;
            } catch (Throwable failure) {
                getLogger().log(Level.SEVERE, "Failed to initialize the Allium compatibility runtime on Minecraft "
                        + version + " (Java " + javaMajor + ").", failure);
                refusal = "Allium could not start; see the error above.";
                return null;
            }
        }
        refusal = refusal(choice, version, javaMajor, getDescription().getVersion());
        return null;
    }

    /** Whether this JAR carries the class, found as a resource so it is never loaded. */
    private boolean contains(String className) {
        ClassLoader loader = getClass().getClassLoader();
        return loader != null && loader.getResource(className.replace('.', '/') + ".class") != null;
    }

    @Override
    public void onLoad() {
        codes.castled.allium.console.ConsoleColors.install(getLogger(), org.bukkit.Bukkit.class.getClassLoader(),
                () -> getConfig().getBoolean("settings.console-colors", true), getName(), org.bukkit.Bukkit.getLogger());
        AlliumRuntime target = resolveRuntime();
        if (target != null) {
            target.onLoad();
        }
    }

    @Override
    public void onEnable() {
        AlliumRuntime target = resolveRuntime();
        if (target == null) {
            getLogger().severe(refusal != null ? refusal : "Allium could not start on this server.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        target.onEnable();
        startMetrics();
    }

    /**
     * Anonymous usage statistics through bStats: server software, Minecraft and Java versions and
     * player counts, nothing about players. Server owners turn it off for every plugin in
     * {@code plugins/bStats/config.yml}.
     */
    private void startMetrics() {
        try {
            new Metrics(this, BSTATS_PLUGIN_ID);
        } catch (Throwable unavailable) {
            getLogger().fine("bStats metrics are unavailable: " + unavailable);
        }
    }

    @Override
    public void onDisable() {
        if (runtime != null) {
            try {
                runtime.onDisable();
            } finally {
                runtime = null;
            }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return runtime != null && runtime.onCommand(sender, command, label, args);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return runtime != null ? runtime.onTabComplete(sender, command, alias, args)
                : super.onTabComplete(sender, command, alias, args);
    }
}
