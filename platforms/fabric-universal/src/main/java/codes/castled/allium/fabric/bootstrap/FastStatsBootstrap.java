package codes.castled.allium.fabric.bootstrap;

import com.google.gson.JsonObject;
import dev.faststats.FastStatsContext;
import dev.faststats.SimpleContext;
import dev.faststats.config.SimpleConfig;
import dev.faststats.internal.PlatformLoggerFactory;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Optional;

/**
 * FastStats usage reporting for the Fabric bootstrap, started before the version adapter is
 * dispatched so every adapter (1.14 and newer) is covered by the same code. Uses the
 * platform-neutral FastStats core directly instead of the per-release Fabric mod artifact: the
 * staged Fabric jar serves whole Minecraft ranges from one bootstrap, and the core classes are
 * shaded into it once. On Java 8 runtimes (Fabric 1.14) the shaded Java 17 classes cannot load;
 * {@link FabricBootstrap} calls this reflectively and ignores the failure, so those servers
 * simply send nothing. The shared {@code config/faststats/config.properties} carries FastStats'
 * opt-outs, and the project token is injected at build time
 * ({@code META-INF/faststats/allium.token}); without one the context stays disabled.
 */
public final class FastStatsBootstrap {

    private FastStatsBootstrap() {
    }

    public static void start() {
        Logger logger = LoggerFactory.getLogger("allium");
        PlatformLoggerFactory loggerFactory = new PlatformLoggerFactory((level, throwable, message) -> {
            switch (level) {
                case INFO:
                    if (throwable == null) {
                        logger.info(message);
                    } else {
                        logger.info(message, throwable);
                    }
                    break;
                case WARN:
                    if (throwable == null) {
                        logger.warn(message);
                    } else {
                        logger.warn(message, throwable);
                    }
                    break;
                case ERROR:
                    if (throwable == null) {
                        logger.error(message);
                    } else {
                        logger.error(message, throwable);
                    }
                    break;
                default:
                    break;
            }
        });
        FabricLoader loader = FabricLoader.getInstance();
        Path configPath = loader.getConfigDir().resolve("faststats").resolve("config.properties");
        SimpleConfig config = SimpleConfig.read(configPath, loggerFactory, false);
        boolean quilt = loader.isModLoaded("quilt_loader");
        String serverType = quilt ? "Quilt" : "Fabric";

        FastStatsContext context = new SimpleContext.Builder("fabric")
                .loggerFactory(loggerFactory)
                .config(config)
                .projectName("allium")
                .tokenResource(FastStatsBootstrap.class.getClassLoader(), "allium")
                .clientApplication(false)
                .defaultMetrics((ignored, metrics) -> appendPlatformMetrics(metrics, loader, serverType))
                .metrics(factory -> factory.create())
                .build();
        context.ready();
        if (config.preSubmissionStart(loggerFactory)) {
            ((SimpleContext) context).startSubmission();
        }
    }

    private static void appendPlatformMetrics(JsonObject metrics, FabricLoader loader, String serverType) {
        try {
            version(loader, "minecraft").ifPresent(version -> metrics.addProperty("game_version", version));
            version(loader, loader.isModLoaded("quilt_loader") ? "quilt_loader" : "fabricloader")
                    .ifPresent(version -> metrics.addProperty("platform_version", version));
            version(loader, "allium").ifPresent(version -> metrics.addProperty("plugin_version", version));
            metrics.addProperty("server_type", serverType);
        } catch (Throwable ignored) {
            // Platform defaults are best-effort; a failure here must never break submission.
        }
    }

    private static Optional<String> version(FabricLoader loader, String modId) {
        return loader.getModContainer(modId)
                .map(ModContainer::getMetadata)
                .map(metadata -> metadata.getVersion().getFriendlyString());
    }
}
