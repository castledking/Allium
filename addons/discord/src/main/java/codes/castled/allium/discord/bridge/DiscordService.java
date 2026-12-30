package codes.castled.allium.discord.bridge;

import codes.castled.allium.chatshare.ChatHost;
import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.chatshare.ChatShares;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** Platform-neutral chat and command handling. Rendering and delivery never run on a game tick. */
public final class DiscordService implements AutoCloseable, ChatShares.Relay {
    private static final Map<String, String> TITLES = Map.of(
            "item", "Held item", "inv", "Inventory", "ender", "Ender Chest", "armor", "Armor", "offhand", "Offhand");
    private final DiscordSettings settings;
    private final ChatHost host;
    private final AccountLinks links;
    private volatile InventoryRenderer renderer;
    private Thread assetLoader;
    private final Consumer<String> log;
    private final ThreadPoolExecutor worker;
    private DiscordWebhook webhook;
    private DiscordBot bot;
    private AutoCloseable registration;
    private volatile boolean closed;

    public static AutoCloseable open(Path folder, ChatHost host, Consumer<String> log, String minecraftVersion) {
        DiscordService service = null;
        try {
            DiscordSettings settings = DiscordSettings.load(folder);
            if (!settings.enabled() || !settings.configured()) {
                log.accept("Discord bridge is inactive. Configure " + folder.resolve("config.yml") + " and the referenced environment variables.");
                return () -> {};
            }
            service = new DiscordService(settings, folder, host, log);
            service.start();
            service.loadAssets(folder, minecraftVersion);
            return service;
        } catch (IOException | RuntimeException | LinkageError failure) {
            if (service != null) service.close();
            log.accept("Discord could not start (" + failure.getClass().getSimpleName() + "). Check the addon configuration.");
            return () -> {};
        }
    }

    DiscordService(DiscordSettings settings, Path folder, ChatHost host, Consumer<String> log) throws IOException {
        this.settings = settings;
        this.host = host;
        this.log = log;
        links = new AccountLinks(folder, settings.links(), System::currentTimeMillis);
        renderer = new InventoryRenderer(settings.textures());
        worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(64), task -> {
            Thread thread = new Thread(task, "Allium-Discord");
            thread.setDaemon(true);
            return thread;
        });
    }

    private void loadAssets(Path folder, String version) {
        if (settings.vanilla() == MinecraftAssets.Mode.OFF) return;
        assetLoader = new Thread(() -> {
            try {
                Path vanilla = MinecraftAssets.forServer(folder, version).resolve(settings.vanilla());
                if (closed) return;
                if (vanilla != null) {
                    renderer = InventoryRenderer.fromPacks(settings.textures() == null
                            ? List.of(vanilla) : List.of(settings.textures(), vanilla));
                    log.accept("Using Minecraft " + version + " assets for Discord previews.");
                    return;
                }
            } catch (IOException | RuntimeException failure) {
                if (closed) return;
                log.accept("Cannot resolve Minecraft " + version + " assets (" + failure.getClass().getSimpleName() + ").");
            }
            log.accept("Vanilla textures unavailable. Using the configured pack and built-in fallback icons.");
        }, "Allium-Discord-Assets");
        assetLoader.setDaemon(true);
        assetLoader.start();
    }

    private void start() {
        if (!settings.token().isEmpty()) {
            bot = new DiscordBot(settings, this, log);
            worker.execute(() -> {
                try { if (!closed) bot.start(); }
                catch (RuntimeException | LinkageError failure) { log.accept("Discord bot startup failed (" + failure.getClass().getSimpleName() + ")."); }
            });
        }
        registration = ChatShares.connect(this);
        log.accept("Discord bridge active for configured public channels.");
    }

    @Override public boolean accepts(String channel, boolean primary) {
        return !closed && settings.accepts(channel.toLowerCase(Locale.ROOT), primary);
    }

    @Override public boolean send(String channel, String name, String text, List<ChatShare> shares) {
        String key = channel.toLowerCase(Locale.ROOT);
        if (closed || !settings.accepts(key)) return false;
        try {
            worker.execute(() -> {
                if (closed) return;
                try {
                    var payload = chat(name, text, shares);
                    var url = settings.webhook(key);
                    if (url != null) {
                        if (webhook == null) webhook = new DiscordWebhook();
                        webhook.send(url, payload);
                    } else if (!bot.send(payload)) log.accept("Discord channel unavailable. Check the guild, channel and bot permissions.");
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                } catch (IOException | RuntimeException | LinkageError failure) {
                    log.accept("Discord message delivery failed (" + failure.getClass().getSimpleName() + ").");
                }
            });
            return true;
        } catch (RejectedExecutionException busy) {
            return false;
        }
    }

    DiscordPayload chat(String player, String message, List<ChatShare> shares) {
        Set<String> seen = new HashSet<>();
        List<DiscordPayload.Image> images = new ArrayList<>();
        for (ChatShare share : shares) {
            if (!share.player.equals(player) || !TITLES.containsKey(share.type) || !seen.add(share.type)) continue;
            images.add(image(share));
        }
        String body = DiscordPayload.limit(message, 2000);
        if (body.isEmpty() && !images.isEmpty()) body = images.get(0).title();
        return new DiscordPayload(player + "  ·  " + settings.serverName(), body, DiscordPayload.LILAC, images, false);
    }

    private DiscordPayload.Image image(ChatShare share) {
        return new DiscordPayload.Image(share.type + ".png", renderer.render(share), share.player + " · " + TITLES.get(share.type));
    }

    void incoming(String author, String content) {
        if (closed || !settings.inbound()) return;
        String body = plain(content, 400);
        if (!body.isEmpty()) host.broadcast("[Discord] " + plain(author, 48) + ": " + body);
    }

    private static String plain(String text, int size) {
        return DiscordPayload.limit(text, size).replaceAll("[\\r\\n§\\p{Cf}]", " ").trim();
    }

    CompletableFuture<DiscordPayload> command(String user, String command, String player, String code) {
        if (closed || !settings.commands()) return completedFuture(null);
        try {
            // The first dispatch includes any file work (links). Continuations render off-thread too.
            return CompletableFuture.supplyAsync(() -> route(user, command, player, code), worker)
                    .thenCompose(response -> response).orTimeout(15, TimeUnit.SECONDS);
        } catch (RejectedExecutionException busy) {
            return completedFuture(DiscordPayload.notice("The server is busy. Try again shortly."));
        }
    }

    private CompletableFuture<DiscordPayload> route(String user, String command, String player, String code) {
        switch (command) {
            case "link":
                return settings.linking() ? links.link(host, user, player, code) : completedFuture(null);
            case "unlink":
                return settings.linking() ? completedFuture(links.unlink(user)) : completedFuture(null);
            case "resourcepack":
                String pack = settings.resourcePack();
                return completedFuture(pack.isEmpty() ? DiscordPayload.notice("No public resource pack is configured.")
                        : new DiscordPayload(settings.serverName() + " · Resource pack", pack, DiscordPayload.LILAC, List.of(), false));
            case "playerlist":
                return host.players().thenApplyAsync(players -> {
                    String title = settings.serverName() + " · " + players.size() + " online";
                    var image = new DiscordPayload.Image("playerlist.png", renderer.playerList(settings.serverName(), players), title);
                    String names = players.isEmpty() ? "Nobody is online right now." : String.join(", ", players.keySet());
                    return new DiscordPayload(title, names, DiscordPayload.MINT, List.of(image), false);
                }, worker);
            case "playerinfo":
                if (player.isBlank()) {
                    UUID id = links.account(user);
                    if (id == null) return completedFuture(DiscordPayload.notice("Enter an online player name."));
                    return host.onlineName(id).thenCompose(name -> name == null
                            ? completedFuture(DiscordPayload.notice("Player unavailable."))
                            : route(user, "playerinfo", name, ""));
                }
                return host.players().thenApply(players -> players.entrySet().stream()
                        .filter(entry -> entry.getKey().equalsIgnoreCase(player))
                        .map(entry -> new DiscordPayload(entry.getKey(), "Online on " + settings.serverName()
                                + "  ·  " + entry.getValue() + " ms", DiscordPayload.MINT, List.of(), false))
                        .findFirst().orElseGet(() -> DiscordPayload.notice("Player unavailable.")));
            default:
                if (!TITLES.containsKey(command)) return completedFuture(null);
                UUID id = links.account(user);
                if (id == null) return completedFuture(DiscordPayload.notice(settings.linking()
                        ? "Use /link with your Minecraft name first." : "This command requires a linked Minecraft account."));
                return host.snapshot(id, command).thenApplyAsync(share -> {
                    if (share == null || !share.type.equals(command)) return DiscordPayload.notice("That preview is unavailable.");
                    var image = image(share);
                    String summary = share.items.isEmpty() ? "Empty" : share.items.size() == 1
                            ? share.items.get(0).name + " × " + share.items.get(0).count : share.items.size() + " occupied slots";
                    return new DiscordPayload(image.title(), summary, DiscordPayload.LILAC, List.of(image), false);
                }, worker);
        }
    }

    @Override public void close() {
        closed = true;
        if (registration != null) {
            try { registration.close(); } catch (Exception ignored) {}
        }
        if (assetLoader != null) assetLoader.interrupt();
        worker.shutdownNow();
        if (bot != null) bot.close();
    }
}
