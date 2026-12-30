package codes.castled.allium.discord.bridge;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;

/** Credentials are resolved once, never interpolated into a log message or a player-facing error. */
final class DiscordSettings {
    private final boolean enabled, inbound, commands, linking;
    private final String serverName, token, guildId, channelId, resourcePack;
    private final Path textures;
    private final MinecraftAssets.Mode vanilla;
    private final Map<String, URI> routes = new HashMap<>();
    private final Set<String> publicChannels = new HashSet<>();
    private final Set<String> dedicatedRoutes = new HashSet<>();
    private final Map<String, UUID> links = new HashMap<>();

    static DiscordSettings load(Path folder) throws IOException {
        Files.createDirectories(folder);
        Path config = folder.resolve("config.yml");
        if (Files.notExists(config)) {
            try (var defaults = DiscordSettings.class.getResourceAsStream("/discord-defaults.yml")) {
                Files.copy(Objects.requireNonNull(defaults), config);
            }
        }
        return new DiscordSettings(folder, Files.readString(config), System::getenv);
    }

    DiscordSettings(Path folder, String input, Function<String, String> env) {
        LoaderOptions limits = new LoaderOptions();
        limits.setAllowDuplicateKeys(false);
        limits.setMaxAliasesForCollections(0);
        var root = section(new Yaml(new SafeConstructor(limits)).load(input));
        var bot = section(root.get("bot"));
        enabled = bool(root, "enabled", false);
        serverName = text(root, "server-name", "Allium");
        guildId = text(bot, "guild-id", "");
        channelId = text(bot, "channel-id", "");
        inbound = bool(bot, "discord-to-game", false);
        commands = bool(bot, "commands", true);
        linking = bool(bot, "linking", false);
        String assets = text(root, "vanilla-assets", "auto").toUpperCase(Locale.ROOT);
        vanilla = "FALSE".equals(assets) ? MinecraftAssets.Mode.OFF : MinecraftAssets.Mode.valueOf(assets);
        String file = text(root, "textures", "");
        textures = file.isEmpty() ? null : folder.resolve(file).normalize();
        resourcePack = text(root, "resource-pack", "");
        Object channels = root.get("public-channels");
        for (Object name : channels instanceof List<?> names ? names : List.of("default", "global")) {
            String key = name.toString().trim().toLowerCase(Locale.ROOT);
            if (!key.isEmpty() && !Set.of("staff", "local", "private").contains(key)) publicChannels.add(key);
        }
        for (var link : section(root.get("links")).entrySet())
            links.put(link.getKey().toString(), UUID.fromString(link.getValue().toString()));
        token = enabled ? secret(env, text(bot, "token-env", "ALLIUM_DISCORD_TOKEN")) : "";
        if (enabled) {
            if (!token.isEmpty() && (!guildId.matches("[0-9]{15,20}") || !channelId.matches("[0-9]{15,20}")))
                throw new IllegalArgumentException("Set bot.guild-id and bot.channel-id");
            var overrides = section(root.get("webhooks"));
            for (String key : publicChannels) {
                String name = text(overrides, key, text(root, "webhook-env", "ALLIUM_DISCORD_WEBHOOK"));
                String url = secret(env, name);
                if (!url.isEmpty()) {
                    if (!url.matches("https://(?:discord(?:app)?\\.com)/api/(?:v[0-9]+/)?webhooks/[0-9]+/[A-Za-z0-9_-]+"))
                        throw new IllegalArgumentException("Invalid Discord webhook URL");
                    routes.put(key, URI.create(url + "?wait=true"));
                    if (overrides.containsKey(key)) dedicatedRoutes.add(key);
                }
            }
        }
    }

    private static String secret(Function<String, String> env, String name) {
        if (name.isEmpty()) return "";
        if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("Expected environment variable name");
        return Objects.toString(env.apply(name), "").trim();
    }
    private static Map<?, ?> section(Object value) { return value instanceof Map<?, ?> map ? map : Map.of(); }
    private static String text(Map<?, ?> m, String key, String fallback) { return Objects.toString(m.get(key), fallback).trim(); }
    private static boolean bool(Map<?, ?> m, String key, boolean fallback) { return Boolean.parseBoolean(text(m, key, Boolean.toString(fallback))); }
    boolean enabled() { return enabled; }
    boolean configured() { return !token.isEmpty() || !routes.isEmpty(); }
    String serverName() { return serverName; }
    String guildId() { return guildId; }
    String channelId() { return channelId; }
    String token() { return token; }
    boolean commands() { return commands; }
    boolean linking() { return linking; }
    boolean inbound() { return inbound; }
    String resourcePack() { return resourcePack; }
    MinecraftAssets.Mode vanilla() { return vanilla; }
    Path textures() { return textures; }
    boolean accepts(String channel, boolean primary) {
        return primary ? accepts(channel) : dedicatedRoutes.contains(channel);
    }
    boolean accepts(String channel) { return publicChannels.contains(channel) && (!token.isEmpty() || routes.containsKey(channel)); }
    URI webhook(String channel) { return routes.get(channel); }
    Map<String, UUID> links() { return Map.copyOf(links); }
}
