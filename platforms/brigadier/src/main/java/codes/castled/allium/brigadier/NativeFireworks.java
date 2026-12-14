package codes.castled.allium.brigadier;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /firework <<meta>|power <0-4>|clear|fire [amount|aim]>}, as on Paper (Essentials' syntax):
 * {@code color:}, {@code fade:}, {@code shape:} and {@code effect:} add explosions to the held rocket,
 * each {@code color:} after the first starting another; {@code power} sets its flight; {@code clear}
 * takes the explosions off; {@code fire} launches copies ({@code allium.firework.fire}), and
 * {@code fire aim} one along the player's look with at most power 1. More than one explosion needs
 * {@code allium.firework.multiple}.
 */
public final class NativeFireworks {
    static final String PERMISSION = "allium.firework", FIRE = "allium.firework.fire", MULTIPLE = "allium.firework.multiple";
    static final String USAGE = "/firework <<meta>|power <0-4>|clear|fire [amount]>";
    static final int MIN_POWER = 0, MAX_POWER = 4, MAX_EFFECTS = 16, HARD_FIRE_LIMIT = 50;
    /** Dye colours as fireworks show them, the game's own values. */
    static final Map<String, Integer> DYES = new LinkedHashMap<String, Integer>();

    static {
        DYES.put("white", 0xF0F0F0);
        DYES.put("orange", 0xEB8844);
        DYES.put("magenta", 0xC354CD);
        DYES.put("light_blue", 0x6689D3);
        DYES.put("yellow", 0xDECF2A);
        DYES.put("lime", 0x41CD34);
        DYES.put("pink", 0xD88198);
        DYES.put("gray", 0x434343);
        DYES.put("light_gray", 0xABABAB);
        DYES.put("cyan", 0x287697);
        DYES.put("purple", 0x7B2FBE);
        DYES.put("blue", 0x253192);
        DYES.put("brown", 0x51301A);
        DYES.put("green", 0x3B511A);
        DYES.put("red", 0xB3312C);
        DYES.put("black", 0x1E1B1B);
    }

    /** One firework explosion; the shape is the game's name ({@code small_ball} … {@code burst}). */
    public static final class Explosion {
        public final String shape;
        public final int[] colors, fades;
        public final boolean trail, twinkle;

        Explosion(String shape, int[] colors, int[] fades, boolean trail, boolean twinkle) {
            this.shape = shape;
            this.colors = colors;
            this.fades = fades;
            this.trail = trail;
            this.twinkle = twinkle;
        }
    }

    private NativeFireworks() {}

    static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:firework")
                .requires(platform.operatorPermission(PERMISSION))
                .executes(ctx -> usage(platform, ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("arguments", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
                            int space = typed.lastIndexOf(' ');
                            String word = typed.substring(space + 1);
                            SuggestionsBuilder at = builder.createOffset(builder.getStart() + space + 1);
                            for (String option : suggestions(typed, space < 0,
                                    NativeHelpCommands.permitted(platform, ctx.getSource(), FIRE))) {
                                if (option.startsWith(word)) at.suggest(option);
                            }
                            return at.buildFuture();
                        })
                        .executes(ctx -> run(platform, ctx.getSource(), StringArgumentType.getString(ctx, "arguments"))));
        NativeCommandTree.register(dispatcher, root, "firework");
    }

    static <S, P> int run(NativePlatform<S, P> platform, S source, String arguments) {
        P player = NativeCommands.requirePlayer(platform, source);
        if (player == null) return 0;
        String[] args = arguments.trim().split("\\s+");
        if (args.length == 0 || args[0].isEmpty()) return usage(platform, source);
        Integer existing = platform.heldFireworkEffects(player);
        if (existing == null) {
            say(platform, source, "error.unsupported-version", "{prefix} &cThis feature is not supported on this server version.");
            return 0;
        }
        if (existing < 0) {
            say(platform, source, "utility.firework.hold", "{prefix} &cHold a firework rocket in your main hand.");
            return 0;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("clear")) {
            if (args.length != 1) return usage(platform, source);
            if (!platform.editHeldFirework(player, true, null, Collections.<Explosion>emptyList())) return unsupported(platform, source);
            say(platform, source, "utility.firework.cleared", "{prefix} &aCleared all effects from the held firework.");
            return 1;
        }
        if (sub.equals("power") || sub.equals("p")) {
            if (args.length != 2) return usage(platform, source);
            Integer power = number(args[1]);
            if (power == null || power < MIN_POWER || power > MAX_POWER) {
                say(platform, source, "utility.firework.invalid-power",
                        "{prefix} &cFirework power must be a whole number from &f{min} &cto &f{max}&c.",
                        "{min}", Integer.toString(MIN_POWER), "{max}", Integer.toString(MAX_POWER));
                return 0;
            }
            if (!platform.editHeldFirework(player, false, power, Collections.<Explosion>emptyList())) return unsupported(platform, source);
            say(platform, source, "utility.firework.power-set", "{prefix} &aSet held firework power to &f{power}&a.",
                    "{power}", Integer.toString(power));
            return 1;
        }
        if (sub.equals("fire") || sub.equals("f")) {
            if (!NativeHelpCommands.permitted(platform, source, FIRE)) {
                say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
                return 0;
            }
            if (args.length > 2) return usage(platform, source);
            int amount = 1;
            boolean aimed = false;
            if (args.length == 2) {
                Integer parsed = number(args[1]);
                if (parsed == null) {
                    aimed = true;
                } else if (parsed < 1) {
                    return invalid(platform, source, args[1], "amount");
                } else {
                    int limit = Math.max(1, Math.min(HARD_FIRE_LIMIT, platform.config(source).raw().getInt("spawnmob.limit", 10)));
                    amount = Math.min(parsed, limit);
                    if (parsed > limit) {
                        say(platform, source, "utility.firework.fire-limit",
                                "{prefix} &eClamped firework launch count to the limit of &f{limit}&e.", "{limit}", Integer.toString(limit));
                    }
                }
            }
            if (!platform.launchHeldFirework(player, amount, aimed)) return unsupported(platform, source);
            say(platform, source, "utility.firework.fired", "{prefix} &aLaunched &f{count} &afirework(s).", "{count}", Integer.toString(amount));
            return 1;
        }

        List<Explosion> parsed = new ArrayList<Explosion>();
        Builder builder = new Builder();
        for (String arg : args) {
            int sep = arg.indexOf(':');
            if (sep <= 0 || sep == arg.length() - 1) {
                invalid(platform, source, arg, "meta");
                return usage(platform, source);
            }
            String key = arg.substring(0, sep).toLowerCase(Locale.ROOT);
            String value = arg.substring(sep + 1);
            if (key.equals("color") || key.equals("colour") || key.equals("c")) {
                if (builder.colors != null) {
                    parsed.add(builder.build());
                    builder = new Builder();
                }
                builder.colors = colors(value);
                if (builder.colors == null) return invalid(platform, source, value, key);
            } else if (key.equals("fade") || key.equals("f")) {
                builder.fades = colors(value);
                if (builder.fades == null) return invalid(platform, source, value, key);
            } else if (key.equals("shape") || key.equals("type") || key.equals("s") || key.equals("t")) {
                builder.shape = shape(value);
                if (builder.shape == null) return invalid(platform, source, value, key);
            } else if (key.equals("effect") || key.equals("e")) {
                for (String part : value.split(",", -1)) {
                    String effect = part.trim().toLowerCase(Locale.ROOT);
                    if (effect.equals("twinkle") || effect.equals("flicker")) builder.twinkle = true;
                    else if (effect.equals("trail")) builder.trail = true;
                    else return invalid(platform, source, value, key);
                }
            } else {
                invalid(platform, source, value, key);
                return usage(platform, source);
            }
        }
        if (builder.colors != null) parsed.add(builder.build());
        if (parsed.isEmpty()) {
            say(platform, source, "utility.firework.color-required",
                    "{prefix} &cA firework effect needs at least one colour (e.g. &fcolor:red,blue&c).");
            return usage(platform, source);
        }
        int total = existing + parsed.size();
        if (total > 1 && !NativeHelpCommands.permitted(platform, source, MULTIPLE)) {
            say(platform, source, "utility.firework.no-multiple", "{prefix} &cYou don't have permission to add multiple effects to a firework.");
            return 0;
        }
        if (total > MAX_EFFECTS) {
            say(platform, source, "utility.firework.too-many", "{prefix} &cA firework can hold at most &f{max} &ceffects.",
                    "{max}", Integer.toString(MAX_EFFECTS));
            return 0;
        }
        if (!platform.editHeldFirework(player, false, null, parsed)) return unsupported(platform, source);
        say(platform, source, "utility.firework.added", "{prefix} &aAdded &f{count} &aeffect(s) to the held firework (&f{total} &atotal).",
                "{count}", Integer.toString(parsed.size()), "{total}", Integer.toString(total));
        return 1;
    }

    private static final class Builder {
        String shape = "small_ball";
        int[] colors, fades = new int[0];
        boolean trail, twinkle;

        Explosion build() {
            return new Explosion(shape, colors, fades, trail, twinkle);
        }
    }

    /** {@code red,#00ff00,light-grey}: dye names (Paper's spellings) or hex; null when any is neither. */
    static int[] colors(String raw) {
        String[] parts = raw.split(",", -1);
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            Integer colour = colour(parts[i]);
            if (colour == null) return null;
            out[i] = colour;
        }
        return out.length == 0 ? null : out;
    }

    static Integer colour(String raw) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.startsWith("#")) {
            String hex = trimmed.substring(1);
            return hex.matches("[0-9a-fA-F]{6}") ? Integer.valueOf(Integer.parseInt(hex, 16)) : null;
        }
        String name = trimmed.toLowerCase(Locale.ROOT).replace('-', '_');
        if (name.equals("grey")) name = "gray";
        else if (name.equals("light_grey") || name.equals("silver")) name = "light_gray";
        return DYES.get(name);
    }

    /** Paper's shape names to the game's. */
    static String shape(String raw) {
        String name = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if (name.equals("ball")) return "small_ball";
        if (name.equals("large") || name.equals("ball_large") || name.equals("large_ball")) return "large_ball";
        if (name.equals("star") || name.equals("creeper") || name.equals("burst")) return name;
        return null;
    }

    /** What to offer for the word being typed, as Paper's completer does. */
    static List<String> suggestions(String typed, boolean firstWord, boolean mayFire) {
        String current = typed.substring(typed.lastIndexOf(' ') + 1);
        int colon = current.indexOf(':');
        if (colon > 0) {
            String key = current.substring(0, colon);
            String prefix = current.substring(0, Math.max(colon, current.lastIndexOf(',')) + 1);
            List<String> out = new ArrayList<String>();
            if (Arrays.asList("color", "colour", "c", "fade", "f").contains(key)) {
                for (String dye : DYES.keySet()) out.add(prefix + dye);
            } else if (Arrays.asList("shape", "type", "s", "t").contains(key)) {
                for (String shape : Arrays.asList("ball", "large", "star", "creeper", "burst")) out.add(key + ":" + shape);
            } else if (Arrays.asList("effect", "e").contains(key)) {
                for (String effect : Arrays.asList("trail", "twinkle", "trail,twinkle")) out.add(key + ":" + effect);
            }
            return out;
        }
        if (firstWord) {
            List<String> out = new ArrayList<String>(Arrays.asList("clear", "power", "color:"));
            if (mayFire) out.add("fire");
            return out;
        }
        String first = typed.trim().split("\\s+")[0];
        if (first.equals("clear")) return Collections.emptyList();
        if (first.equals("power") || first.equals("p")) return Arrays.asList("0", "1", "2", "3", "4");
        if (first.equals("fire") || first.equals("f")) return mayFire ? Arrays.asList("1", "3", "5", "aim") : Collections.<String>emptyList();
        return Arrays.asList("color:", "fade:", "shape:", "effect:");
    }

    private static Integer number(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    private static <S, P> int invalid(NativePlatform<S, P> platform, S source, String value, String key) {
        say(platform, source, "utility.firework.invalid-format", "{prefix} &cInvalid firework value &f{value} &cfor &f{key}&c.",
                "{value}", value, "{key}", key);
        return 0;
    }

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.unsupported-version", "{prefix} &cThis feature is not supported on this server version.");
        return 0;
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: {usage}", "{usage}", USAGE);
        return 0;
    }
}
