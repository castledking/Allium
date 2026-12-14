package codes.castled.allium.neoforge;

import com.google.gson.JsonObject;
import dev.faststats.FastStatsContext;
import dev.faststats.SimpleContext;
import dev.faststats.config.SimpleConfig;
import dev.faststats.internal.PlatformLoggerFactory;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * FastStats usage reporting for the NeoForge adapter, started from
 * {@link AlliumNeoForge#initialize(String, Path)} on dedicated servers. Uses the platform-neutral
 * FastStats core directly instead of the per-release NeoForge mod artifact: the staged NeoForge
 * jar serves a whole Minecraft range from one adapter, and the core classes are shaded into it
 * once. The shared {@code config/faststats/config.properties} carries FastStats' opt-outs, and the
 * project token is injected at build time ({@code META-INF/faststats/allium.token}); without one
 * the context stays disabled and nothing is sent.
 */
public final class FastStatsBootstrap {

    private static final AtomicReference<MinecraftServer> SERVER = new AtomicReference<>();

    private FastStatsBootstrap() {
    }

    public static void start() {
        Logger logger = LoggerFactory.getLogger("allium");
        PlatformLoggerFactory loggerFactory = new PlatformLoggerFactory((level, throwable, message) -> {
            switch (level) {
                case INFO -> {
                    if (throwable == null) {
                        logger.info(message);
                    } else {
                        logger.info(message, throwable);
                    }
                }
                case WARN -> {
                    if (throwable == null) {
                        logger.warn(message);
                    } else {
                        logger.warn(message, throwable);
                    }
                }
                case ERROR -> {
                    if (throwable == null) {
                        logger.error(message);
                    } else {
                        logger.error(message, throwable);
                    }
                }
            }
        });
        Path configPath = FMLPaths.CONFIGDIR.get().resolve("faststats").resolve("config.properties");
        SimpleConfig config = SimpleConfig.read(configPath, loggerFactory, false);

        FastStatsContext context = new SimpleContext.Builder("neoforge")
                .loggerFactory(loggerFactory)
                .config(config)
                .projectName("allium")
                .tokenResource(FastStatsBootstrap.class.getClassLoader(), "allium")
                .clientApplication(false)
                .defaultMetrics((ignored, metrics) -> appendPlatformMetrics(metrics))
                .metrics(factory -> factory.create())
                .build();
        context.ready();
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> {
            SERVER.set(event.getServer());
            if (config.preSubmissionStart(loggerFactory)) {
                ((SimpleContext) context).startSubmission();
            }
        });
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> {
            SERVER.set(null);
            context.shutdown();
        });
    }

    private static void appendPlatformMetrics(JsonObject metrics) {
        try {
            version("minecraft").ifPresent(version -> metrics.addProperty("game_version", version));
            version("neoforge").ifPresent(version -> metrics.addProperty("platform_version", version));
            version("allium").ifPresent(version -> metrics.addProperty("plugin_version", version));
            metrics.addProperty("server_type", "NeoForge");
            MinecraftServer server = SERVER.get();
            metrics.addProperty("player_count", server == null ? 0 : server.getPlayerCount());
            metrics.addProperty("online_mode", server != null && server.usesAuthentication());
        } catch (Throwable ignored) {
            // Platform defaults are best-effort; a failure here must never break submission.
        }
    }

    private static Optional<String> version(String modId) {
        ModList modList = ModList.get();
        if (modList == null) {
            return Optional.empty();
        }
        return modList.getModContainerById(modId)
                .map(container -> container.getModInfo().getVersion().toString());
    }
}
