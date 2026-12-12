package codes.castled.allium.minecraft;

import codes.castled.allium.brigadier.NativeCommandTree;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativeYaml;
import codes.castled.allium.voting.VoteCommands;
import codes.castled.allium.voting.VotePlatform;
import codes.castled.allium.voting.VoteService;
import codes.castled.allium.voting.VoteSettings;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The optional Voting service in the 26.x server mods. No Bukkit classes or separate plugin loader. */
public final class MinecraftVoting implements MinecraftNativePlatform.Voting, VotePlatform {
    private final Path folder;
    private final Map<String, Voter> players = new ConcurrentHashMap<>();
    private final VoteService service = new VoteService(this);
    private final VoteCommands commands = new VoteCommands(service);
    private volatile MinecraftNativePlatform platform;
    private volatile MinecraftServer server;
    private volatile boolean enabled;

    public MinecraftVoting(Path dataDirectory) {
        folder = dataDirectory.resolve("addons/Voting");
    }

    @Override
    public void register(CommandDispatcher<CommandSourceStack> dispatcher, MinecraftNativePlatform platform) {
        this.platform = platform;
        enabled = platform.config(null).raw().getBoolean("addons.enabled.voting", false);
        if (!enabled) return;
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<CommandSourceStack>literal("allium:vote")
                .requires(source -> new Sender(source).hasPermission("allium.vote"))
                .executes(ctx -> {
                    commands.vote(new Sender(ctx.getSource()));
                    return 1;
                }), "vote");
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<CommandSourceStack>literal("allium:votes")
                .requires(source -> new Sender(source).hasPermission("allium.votes"))
                .executes(ctx -> {
                    commands.votes(new Sender(ctx.getSource()), new String[0]);
                    return 1;
                }).then(RequiredArgumentBuilder.<CommandSourceStack, String>argument("args", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String input = builder.getRemaining();
                            var tail = builder.createOffset(builder.getStart() + input.lastIndexOf(' ') + 1);
                            for (String suggestion : commands.complete(new Sender(ctx.getSource()), input.split(" +", -1))) {
                                if (suggestion.toLowerCase(Locale.ROOT).startsWith(tail.getRemainingLowerCase())) tail.suggest(suggestion);
                            }
                            return tail.buildFuture();
                        }).executes(ctx -> {
                            commands.votes(new Sender(ctx.getSource()), StringArgumentType.getString(ctx, "args").split(" +"));
                            return 1;
                        })), "votes");
    }

    // Command registration also runs on worker threads during datapack reloads. Open sockets only on
    // the first server tick, and keep the service (including active links and broadcasts) across reloads.
    @Override
    public void tick(MinecraftServer current) {
        if (!enabled) {
            if (server != null) stop();
        } else if (server != current) {
            if (server != null) stop();
            server = current;
            service.start();
            for (ServerPlayer player : current.getPlayerList().getPlayers()) join(player);
        }
    }

    @Override
    public void join(ServerPlayer player) {
        if (server == null) return;
        String name = player.getScoreboardName();
        players.put(name.toLowerCase(Locale.ROOT), new Voter(player.getUUID(), name));
        service.joined(player.getUUID(), name);
    }

    @Override
    public void quit(ServerPlayer player) {
        players.remove(player.getScoreboardName().toLowerCase(Locale.ROOT));
    }

    @Override
    public void stop() {
        if (server != null) service.stop();
        server = null;
        players.clear();
    }

    @Override public Path dataFolder() { return folder; }
    @Override public void info(String text) { System.out.println("[Allium/Voting] " + text); }
    @Override public void warn(String text) { System.err.println("[Allium/Voting] " + text); }
    @Override public InputStream resource(String path) { return MinecraftVoting.class.getResourceAsStream("/" + path); }
    @Override public VoteSettings readYaml(Path file) throws IOException { return new VoteSettings(NativeYaml.load(file).root().toMap()); }
    @Override public Voter online(String name) { return players.get(name.toLowerCase(Locale.ROOT)); }
    @Override public Voter known(String name) { return online(name); }

    @Override
    public void onServer(Runnable task) {
        MinecraftServer current = server;
        if (current != null) current.execute(() -> {
            if (server == current) task.run();
        });
    }

    private ServerPlayer player(UUID id) {
        return server == null || id == null ? null : server.getPlayerList().getPlayer(id);
    }

    @Override public boolean isOnline(UUID id) { return player(id) != null; }

    private void execute(CommandSourceStack source, String command) {
        try {
            platform.runCommand(source, command);
        } catch (CommandSyntaxException | RuntimeException failed) {
            warn("Reward command could not run: " + failed.getMessage());
        }
    }

    @Override public void console(String command) { execute(server.createCommandSourceStack(), command); }

    @Override
    public void asPlayer(UUID id, String command) {
        ServerPlayer player = player(id);
        if (player != null) execute(player.createCommandSourceStack(), command);
    }

    @Override
    public String placeholders(UUID id, String text) {
        ServerPlayer player = player(id);
        return player == null ? text : platform.expandPlaceholders(player.createCommandSourceStack(), text);
    }

    private static MutableComponent component(String text) {
        return MinecraftLanguageText.component(NativeConfig.formatColors(text));
    }

    @Override
    public void message(UUID id, String text) {
        ServerPlayer player = player(id);
        if (player != null) player.sendSystemMessage(component(text));
    }

    @Override
    public void broadcast(String text) {
        var message = component(text);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) player.sendSystemMessage(message);
        server.sendSystemMessage(message);
    }

    @Override
    public void sound(UUID id, String sound) {
        ServerPlayer player = player(id);
        if (player != null) platform.playSound(player, sound.contains(":") ? sound : "minecraft:" + sound, 1, 1);
    }

    private final class Sender implements VoteCommands.Sender {
        private final CommandSourceStack source;
        private final ServerPlayer player;

        Sender(CommandSourceStack source) {
            this.source = source;
            player = source.getPlayer();
        }

        public UUID id() { return player == null ? null : player.getUUID(); }
        public String name() { return player == null ? null : player.getScoreboardName(); }
        public boolean hasPermission(String permission) {
            boolean fallback = !permission.equals("allium.votes.admin") || platform.isGamemaster(source);
            return player == null ? fallback : NativePermissions.has(id(), permission, fallback);
        }
        public Iterable<String> visiblePlayers() {
            return platform.onlinePlayers(source).stream().filter(other -> platform.visible(source, other))
                    .map(ServerPlayer::getScoreboardName).toList();
        }
        public void send(String text) { source.sendSuccess(() -> component(text), false); }
        public void link(String label, String url) {
            if (player == null) send(label + " " + url);
            else player.sendSystemMessage(component(label).withStyle(style -> style.withClickEvent(new ClickEvent.OpenUrl(URI.create(url)))));
        }
        public void publicKey(String key) {
            if (player == null) send("Votifier public key: " + key);
            else player.sendSystemMessage(component(service.prefixed("{prefix}&b&n[copy the Votifier public key]"))
                    .withStyle(style -> style.withClickEvent(new ClickEvent.CopyToClipboard(key))));
        }
    }
}
