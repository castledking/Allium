package codes.castled.allium.brigadier;

import codes.castled.allium.condition.ConditionContext;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativePlayerInfo;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Facts about a broadcast recipient on either native loader. A broadcast has no separate viewer. */
final class NativeConditionContext<S, P> implements ConditionContext {
    private static final Pattern PLACEHOLDERS = Pattern.compile("%(player_name|player_gamemode|allium_(?:world|afk|vanished|ping))%");

    private final NativePlatform<S, P> platform;
    private final P player;
    private final UUID id;
    private final NativePlayerInfo.SessionState players;
    private final NativeModeration.SessionState moderation;

    NativeConditionContext(NativePlatform<S, P> platform, P player, UUID id,
                           NativePlayerInfo.SessionState players, NativeModeration.SessionState moderation) {
        this.platform = platform;
        this.player = player;
        this.id = id;
        this.players = players;
        this.moderation = moderation;
    }

    @Override
    public boolean permission(Side side, String node) {
        return NativePermissions.has(id, node, platform.isGamemasterPlayer(player));
    }

    @Override
    public String world(Side side) {
        return platform.positionOf(player).world;
    }

    @Override
    public String gameMode(Side side) {
        return platform.gameMode(player);
    }

    @Override
    public boolean afk(Side side) {
        return players.isAfk(id);
    }

    @Override
    public boolean vanished(Side side) {
        return moderation.isVanished(id);
    }

    @Override
    public String placeholders(Side side, String text) {
        Matcher tokens = PLACEHOLDERS.matcher(platform.expandPlaceholders(platform.sourceOf(player), text));
        StringBuffer filled = new StringBuffer();
        while (tokens.find()) {
            String token = tokens.group(0);
            String value;
            switch (tokens.group(1)) {
                case "player_name": value = platform.name(player); break;
                case "player_gamemode": value = gameMode(side); break;
                case "allium_world": value = world(side); break;
                case "allium_afk": value = afk(side) ? "yes" : "no"; break;
                case "allium_vanished": value = vanished(side) ? "yes" : "no"; break;
                case "allium_ping": value = Integer.toString(platform.ping(player)); break;
                default: value = token;
            }
            tokens.appendReplacement(filled, Matcher.quoteReplacement(value == null ? token : value));
        }
        return tokens.appendTail(filled).toString();
    }
}
