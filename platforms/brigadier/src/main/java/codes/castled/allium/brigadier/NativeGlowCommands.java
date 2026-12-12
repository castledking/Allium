package codes.castled.allium.brigadier;

import codes.castled.allium.portable.SilentActions;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeCommands.resolvePlayer;
import static codes.castled.allium.brigadier.NativeMessages.notifyTarget;
import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /glow <colour|rainbow|off|spectator> [player]} on native Fabric and NeoForge, for operators as
 * on Bukkit. The colour reaches every player as a team that exists only in the packets they are sent,
 * so no scoreboard team (another mod's included) is touched. Choices last for the session.
 */
public final class NativeGlowCommands {
    public static final String RAINBOW = "rainbow";
    /** The colours and their formatting codes, as on Paper. */
    public static final Map<String, Character> COLORS;

    static {
        Map<String, Character> map = new LinkedHashMap<String, Character>();
        String[] names = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray",
                "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white"};
        String codes = "0123456789abcdef";
        for (int i = 0; i < names.length; i++) map.put(names[i], codes.charAt(i));
        COLORS = Collections.unmodifiableMap(map);
    }

    /** The colours rainbow steps through. */
    public static final List<String> RAINBOW_COLORS = Arrays.asList("red", "gold", "yellow", "green", "aqua", "blue", "light_purple");

    private NativeGlowCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        SuggestionProvider<S> choices = (ctx, builder) -> {
            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (String colour : COLORS.keySet()) if (colour.startsWith(typed)) builder.suggest(colour);
            for (String other : Arrays.asList(RAINBOW, "off", "spectator")) if (other.startsWith(typed)) builder.suggest(other);
            return builder.buildFuture();
        };
        LiteralArgumentBuilder<S> glow = LiteralArgumentBuilder.<S>literal("allium:glow")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("choice", StringArgumentType.word())
                        .suggests(choices)
                        .executes(ctx -> glow(platform, ctx.getSource(), StringArgumentType.getString(ctx, "choice"), null, false))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .suggests(onlinePlayers)
                                .executes(ctx -> glow(platform, ctx.getSource(), StringArgumentType.getString(ctx, "choice"),
                                        StringArgumentType.getString(ctx, "player"), false))
                                .then(LiteralArgumentBuilder.<S>literal(SilentActions.FLAG)
                                        .requires(platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, SilentActions.PERMISSION)))
                                        .executes(ctx -> glow(platform, ctx.getSource(), StringArgumentType.getString(ctx, "choice"),
                                                StringArgumentType.getString(ctx, "player"), true)))));
        NativeCommandTree.register(dispatcher, glow, "glow");
    }

    private static <S, P> int glow(NativePlatform<S, P> platform, S source, String raw, String name, boolean silent) {
        P target = name == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, name);
        if (target == null) return 0;
        P sender = platform.playerOrNull(source);
        boolean self = sender != null && platform.id(sender).equals(platform.id(target));
        String choice = raw.toLowerCase(Locale.ROOT);
        if (choice.equals("off") || choice.equals("none") || choice.equals("remove")) {
            if (!platform.setGlow(target, null)) return unsupported(platform, source);
            if (self) say(platform, source, "glow.off", "{prefix} &aGlow removed.");
            else {
                say(platform, source, "glow.off-other", "{prefix} &aRemoved &f{player}&a's glow.", "{player}", platform.name(target));
                notifyTarget(platform, source, target, false, silent, "glow.off", "{prefix} &aGlow removed.",
                        "{prefix} &aGlow removed by &f{staff}&a.");
            }
            return 1;
        }
        if (choice.equals("spectator")) {
            Boolean on = platform.toggleGlowSpectatorOnly(target);
            if (on == null) return unsupported(platform, source);
            if (on) notifyTarget(platform, source, target, self, silent, "glow.spectator-on",
                    "{prefix} &aSpectator-only glow &eon&a: your glow shows only while you are in spectator.",
                    "{prefix} &f{staff} &aturned spectator-only glow &eon&a: your glow shows only while you are in spectator.");
            else notifyTarget(platform, source, target, self, silent, "glow.spectator-off",
                    "{prefix} &aSpectator-only glow &coff&a: your glow shows in every gamemode.",
                    "{prefix} &f{staff} &aturned spectator-only glow &coff&a: your glow shows in every gamemode.");
            if (!self) {
                if (on) say(platform, source, "glow.spectator-on-other", "{prefix} &aSpectator-only glow &eon &afor &f{player}&a.",
                        "{player}", platform.name(target));
                else say(platform, source, "glow.spectator-off-other", "{prefix} &aSpectator-only glow &coff &afor &f{player}&a.",
                        "{player}", platform.name(target));
            }
            return 1;
        }
        if (!choice.equals(RAINBOW) && !COLORS.containsKey(choice)) {
            say(platform, source, "glow.invalid", "{prefix} &cUnknown glow colour &f{color}&c. Colours: &f{colors}&c.",
                    "{color}", raw, "{colors}", String.join(", ", COLORS.keySet()));
            return 0;
        }
        if (!platform.setGlow(target, choice)) return unsupported(platform, source);
        String shown = codes.castled.allium.portable.NativePlayerInfo.translateColorCodes(display(choice));
        if (self) say(platform, source, "glow.set", "{prefix} &aGlow set to {color}&a.", "{color}", shown);
        else {
            say(platform, source, "glow.set-other", "{prefix} &aSet &f{player}&a's glow to {color}&a.",
                    "{player}", platform.name(target), "{color}", shown);
            notifyTarget(platform, source, target, false, silent, "glow.set", "{prefix} &aGlow set to {color}&a.",
                    "{prefix} &aGlow set to {color} &aby &f{staff}&a.", "{color}", shown);
        }
        return 1;
    }

    /** {@code &dlight purple}, or rainbow in its colours. */
    public static String display(String choice) {
        if (RAINBOW.equals(choice)) return "&cr&6a&ei&an&bb&9o&dw";
        Character code = COLORS.get(choice);
        return (code == null ? "&f" : "&" + code) + choice.replace('_', ' ');
    }

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
        return 0;
    }
}
