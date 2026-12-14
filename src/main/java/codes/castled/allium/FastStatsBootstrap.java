package codes.castled.allium;

import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import com.google.gson.JsonObject;
import dev.faststats.FastStatsContext;
import dev.faststats.SimpleContext;
import dev.faststats.config.SimpleConfig;
import dev.faststats.internal.PlatformLoggerFactory;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * FastStats usage reporting for the Paper runtime, started from {@link PluginStart} alongside the
 * existing bStats reporting in {@code AlliumBootstrap}. The shared config at
 * {@code plugins/faststats/config.properties} carries FastStats' own opt-outs, and the project
 * token is injected at build time ({@code META-INF/faststats/Allium.token}); without one the
 * context stays disabled and nothing is sent. Built-in metrics only: server and player counts,
 * versions and platform, aggregated with the Fabric and NeoForge loaders on one project page.
 */
public final class FastStatsBootstrap {

    private static FastStatsContext context;

    private FastStatsBootstrap() {
    }

    public static void start(PluginStart pluginStart) {
        if (context != null) {
            return;
        }
        Plugin plugin = pluginStart.bukkitPlugin();
        PlatformLoggerFactory loggerFactory = new PlatformLoggerFactory(
                (level, throwable, message) -> plugin.getLogger().log(level.getLevel(), message, throwable));
        SimpleConfig config = SimpleConfig.read(configPath(plugin), loggerFactory);
        FastStatsContext built = new SimpleContext.Builder("bukkit")
                .loggerFactory(loggerFactory)
                .config(config)
                .projectName(plugin.getName())
                .tokenResource(plugin.getClass().getClassLoader(), plugin.getName())
                .scheduler(scheduler(pluginStart.getScheduler()))
                .defaultMetrics((ignored, metrics) -> appendDefaultMetrics(plugin, metrics))
                .metrics(factory -> factory.create())
                .build();
        context = built;
        built.ready();
        if (config.preSubmissionStart(loggerFactory)) {
            ((SimpleContext) built).startSubmission();
        }
    }

    public static void stop() {
        FastStatsContext current = context;
        context = null;
        if (current != null) {
            current.shutdown();
        }
    }

    private static Path configPath(Plugin plugin) {
        File pluginsFolder = pluginsFolder(plugin);
        Path base = pluginsFolder != null ? pluginsFolder.toPath() : plugin.getDataFolder().getParentFile().toPath();
        return base.resolve("faststats").resolve("config.properties");
    }

    // Paper-only Server#getPluginsFolder, called reflectively so Spigot servers use the fallback.
    private static File pluginsFolder(Plugin plugin) {
        try {
            Method method = plugin.getServer().getClass().getMethod("getPluginsFolder");
            Object result = method.invoke(plugin.getServer());
            return result instanceof File ? (File) result : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // FastStats wants a repeating timer; TaskScheduler offers one-shot async delays, so the
    // repeat is a self-rescheduling chain whose pending handle cancellation can stop.
    private static SimpleContext.Scheduler scheduler(TaskScheduler scheduler) {
        return (task, initialDelay, period, unit) -> {
            long periodMillis = Math.max(1L, unit.toMillis(period));
            AtomicBoolean cancelled = new AtomicBoolean(false);
            AtomicReference<TaskHandle> pending = new AtomicReference<>();
            Runnable[] step = new Runnable[1];
            step[0] = () -> {
                if (cancelled.get()) {
                    return;
                }
                try {
                    task.run();
                } catch (Throwable ignored) {
                }
                if (!cancelled.get()) {
                    pending.set(scheduler.runAsyncLater(step[0], periodMillis));
                }
            };
            pending.set(scheduler.runAsyncLater(step[0], Math.max(0L, unit.toMillis(initialDelay))));
            return () -> {
                cancelled.set(true);
                TaskHandle handle = pending.get();
                if (handle != null) {
                    handle.cancel();
                }
            };
        };
    }

    private static void appendDefaultMetrics(Plugin plugin, JsonObject metrics) {
        metrics.addProperty("game_version", minecraftVersion(plugin));
        metrics.addProperty("online_mode", onlineMode(plugin));
        metrics.addProperty("player_count", playerCount(plugin));
        metrics.addProperty("plugin_version", pluginVersion(plugin));
        metrics.addProperty("server_type", serverType(plugin));
        metrics.addProperty("platform_version", serverVersion(plugin));
    }

    private static String serverVersion(Plugin plugin) {
        try {
            String version = plugin.getServer().getVersion();
            String[] parts = version.split("\\(MC: |\\)", 2);
            return parts[0].trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String minecraftVersion(Plugin plugin) {
        // Paper-only Server#getMinecraftVersion, called reflectively with the Bukkit version as fallback.
        try {
            Method method = plugin.getServer().getClass().getMethod("getMinecraftVersion");
            Object result = method.invoke(plugin.getServer());
            if (result instanceof String) {
                return (String) result;
            }
        } catch (Throwable ignored) {
        }
        try {
            return plugin.getServer().getBukkitVersion().split("-", 2)[0];
        } catch (Throwable ignored) {
            return serverVersion(plugin);
        }
    }

    private static String pluginVersion(Plugin plugin) {
        // Paper-only Plugin#getPluginMeta, called reflectively with the description as fallback.
        try {
            Method method = plugin.getClass().getMethod("getPluginMeta");
            Object meta = method.invoke(plugin);
            Object version = meta.getClass().getMethod("getVersion").invoke(meta);
            if (version instanceof String) {
                return (String) version;
            }
        } catch (Throwable ignored) {
        }
        return plugin.getDescription().getVersion();
    }

    private static String serverType(Plugin plugin) {
        try {
            return plugin.getServer().getName();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean onlineMode(Plugin plugin) {
        try {
            return plugin.getServer().getOnlineMode();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static int playerCount(Plugin plugin) {
        try {
            return plugin.getServer().getOnlinePlayers().size();
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
