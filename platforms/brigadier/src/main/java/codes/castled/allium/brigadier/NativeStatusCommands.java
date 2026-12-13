package codes.castled.allium.brigadier;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.math.BigDecimal;

/**
 * {@code /ice [player]}, {@code /rest [player]} and {@code /scale <0..16> [player]} on Fabric and
 * NeoForge, with Paper's permissions, lang keys and {@code -s}. {@code /scale} sets the player's own
 * scale: Paper's selected-mob form needs mob selection, which the native side does not have.
 */
final class NativeStatusCommands {
    static final String ICE = "allium.ice";
    static final String REST = "allium.rest";
    static final String SCALE = "allium.scale";
    static final double MAX_SCALE = 16;

    private NativeStatusCommands() {
    }

    /** One player effect: false when this loader cannot apply it. */
    interface Effect<P> {
        boolean apply(P target);
    }

    static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                SuggestionProvider<S> onlinePlayers) {
        targeted(dispatcher, platform, onlinePlayers, "ice", ICE, platform::freeze,
                "utility.ice.self", "{prefix} &bYou feel a sudden chill.",
                "{prefix} &bYou feel a sudden chill, sent by &f{staff}&b.",
                "utility.ice.other", "{prefix} &bApplied frost to &f{player}&b.");
        targeted(dispatcher, platform, onlinePlayers, "rest", REST, platform::resetRest,
                "utility.rest.self", "{prefix} &aYou feel rested.",
                "{prefix} &aYou feel rested, thanks to &f{staff}&a.",
                "utility.rest.other", "{prefix} &aReset the time since rest for &f{player}&a.");

        LiteralArgumentBuilder<S> scale = LiteralArgumentBuilder.<S>literal("allium:scale")
                .requires(platform.operatorPermission(SCALE))
                .then(RequiredArgumentBuilder.<S, String>argument("scale", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            for (String value : new String[]{"0", "0.1", "0.5", "1", "2", "4", "8", "16"}) {
                                if (value.startsWith(builder.getRemaining())) builder.suggest(value);
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> scale(platform, ctx.getSource(), StringArgumentType.getString(ctx, "scale"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .requires(platform.operatorPermission(SCALE + ".others"))
                                .suggests(onlinePlayers)
                                .executes(ctx -> scale(platform, ctx.getSource(), StringArgumentType.getString(ctx, "scale"),
                                        StringArgumentType.getString(ctx, "player")))));
        NativeCommandTree.register(dispatcher, scale, "scale");
    }

    private static <S, P> void targeted(CommandDispatcher<S> dispatcher, final NativePlatform<S, P> platform,
                                        SuggestionProvider<S> onlinePlayers, final String name, String permission,
                                        final Effect<P> effect, final String selfKey, final String selfText,
                                        final String byText, final String otherKey, final String otherText) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:" + name)
                .requires(platform.operatorPermission(permission))
                .executes(ctx -> {
                    P self = NativeCommands.requirePlayer(platform, ctx.getSource());
                    return self == null ? 0 : apply(platform, ctx.getSource(), self, false, name, effect,
                            selfKey, selfText, byText, otherKey, otherText);
                })
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(platform.operatorPermission(permission + ".others"))
                        .suggests(onlinePlayers)
                        .executes(ctx -> named(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"), false,
                                name, effect, selfKey, selfText, byText, otherKey, otherText))
                        .then(NativeMessages.silentFlag(platform, ctx -> named(platform, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), true,
                                name, effect, selfKey, selfText, byText, otherKey, otherText))));
        NativeCommandTree.register(dispatcher, root, name);
    }

    private static <S, P> int named(NativePlatform<S, P> platform, S source, String query, boolean silent, String name,
                                    Effect<P> effect, String selfKey, String selfText, String byText,
                                    String otherKey, String otherText) {
        P target = NativeCommands.resolvePlayer(platform, source, query);
        return target == null ? 0 : apply(platform, source, target, silent, name, effect, selfKey, selfText, byText,
                otherKey, otherText);
    }

    private static <S, P> int apply(NativePlatform<S, P> platform, S source, P target, boolean silent, String name,
                                    Effect<P> effect, String selfKey, String selfText, String byText,
                                    String otherKey, String otherText) {
        if (!effect.apply(target)) return unsupported(platform, source);
        P actor = platform.playerOrNull(source);
        boolean self = actor != null && platform.id(actor).equals(platform.id(target));
        NativeMessages.notifyTarget(platform, source, target, self, silent, selfKey, selfText, byText);
        if (!self) {
            NativeMessages.say(platform, source, otherKey, otherText, "{player}", platform.name(target));
            audit(platform, source, name, target);
        }
        return 1;
    }

    private static <S, P> int scale(NativePlatform<S, P> platform, S source, String raw, String query) {
        Double scale = parseScale(raw);
        if (scale == null) {
            NativeMessages.say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}",
                    "{usage}", platform.playerOrNull(source) == null ? "/scale <0..16> <player>" : "/scale <0..16> [player]");
            return 0;
        }
        P target = query == null ? NativeCommands.requirePlayer(platform, source) : NativeCommands.resolvePlayer(platform, source, query);
        if (target == null) return 0;
        if (!platform.setScale(target, scale)) {
            NativeMessages.say(platform, source, "player.scale-unavailable",
                    "{prefix} &cThe scale attribute is unavailable for this target or server version.");
            return 0;
        }
        NativeMessages.say(platform, source, "player.scale-set", "{prefix} &aSet &f{target}&a scale to &f{scale}&a.",
                "{target}", platform.name(target), "{scale}", BigDecimal.valueOf(scale).stripTrailingZeros().toPlainString());
        P actor = platform.playerOrNull(source);
        if (actor == null || !platform.id(actor).equals(platform.id(target))) audit(platform, source, "scale", target);
        return 1;
    }

    /** 0..16 as on Paper (0 means the smallest, 0.1); null when it is not a number in range. */
    static Double parseScale(String raw) {
        try {
            double value = Double.parseDouble(raw);
            if (Double.isNaN(value) || Double.isInfinite(value) || value < 0 || value > MAX_SCALE) return null;
            return value == 0 ? 0.1 : value;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        NativeMessages.say(platform, source, "error.unsupported-version",
                "{prefix} &cThat is not available on this server's Minecraft version.");
        return 0;
    }

    private static <S, P> void audit(NativePlatform<S, P> platform, S source, String action, P target) {
        P actor = platform.playerOrNull(source);
        System.out.println("[Allium] [UtilitiesAudit] actor=" + (actor == null ? "CONSOLE" : platform.name(actor))
                + " action=" + action + " target=" + platform.name(target));
    }
}
