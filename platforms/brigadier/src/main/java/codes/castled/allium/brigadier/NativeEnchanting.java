package codes.castled.allium.brigadier;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;

import codes.castled.allium.portable.LegacyEnchantments;

import java.util.List;
import java.util.Locale;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /allium:enchant <enchantment> <level> [player]} (or Essentials' {@code <player> <enchantment>
 * <level>}), as on Paper: adds an enchantment to the held item, or stores it on an enchanted book, and
 * level 0 removes it. Without {@code allow-unsafe-enchants} and {@code allium.enchant.unsafe} the game's
 * rules hold: the item must take the enchantment, it may not clash with one already there, and levels
 * above the maximum are lowered to it. Minecraft keeps {@code /enchant}, as it keeps {@code /give}.
 */
public final class NativeEnchanting {
    static final String PERMISSION = "allium.enchant", OTHERS = "allium.enchant.others", UNSAFE = "allium.enchant.unsafe";
    static final String USAGE = "/allium:enchant <enchantment> <level> [player]";
    static final int MAX_LEVEL = 255;

    /** What changing the held item came to. */
    public static final class Outcome {
        public enum Kind { APPLIED, REMOVED, NO_ITEM, UNKNOWN, NOT_APPLICABLE, CONFLICT }

        public final Kind kind;
        /** The level given (lowered to the maximum when {@link #capped}). */
        public final int level;
        public final boolean capped;
        /** The enchantment and item as messages name them, and the clashing enchantment. */
        public final String enchantment, item, other;

        public Outcome(Kind kind, int level, boolean capped, String enchantment, String item, String other) {
            this.kind = kind;
            this.level = level;
            this.capped = capped;
            this.enchantment = enchantment;
            this.item = item;
            this.other = other;
        }

        public static Outcome of(Kind kind, String enchantment, String item) {
            return new Outcome(kind, 0, false, enchantment, item, null);
        }
    }

    private NativeEnchanting() {}

    static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:enchant")
                .requires(platform.operatorPermission(PERMISSION))
                .executes(ctx -> usage(platform, ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("arguments", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
                            int space = typed.lastIndexOf(' ');
                            String word = typed.substring(space + 1);
                            SuggestionsBuilder at = builder.createOffset(builder.getStart() + space + 1);
                            int index = typed.split(" ", -1).length - 1;
                            if (index == 0 || index == 1) {
                                for (String id : platform.enchantmentIds(ctx.getSource())) {
                                    String path = id.startsWith("minecraft:") ? id.substring(10) : id;
                                    if (path.startsWith(word)) at.suggest(path);
                                }
                            }
                            if (index == 0 || index == 2) {
                                for (P player : platform.onlinePlayers(ctx.getSource())) {
                                    if (platform.name(player).toLowerCase(Locale.ROOT).startsWith(word)) at.suggest(platform.name(player));
                                }
                            }
                            return at.buildFuture();
                        })
                        .executes(ctx -> run(platform, ctx.getSource(), StringArgumentType.getString(ctx, "arguments"))));
        NativeCommandTree.register(dispatcher, root, "enchant");
    }

    static <S, P> int run(NativePlatform<S, P> platform, S source, String arguments) {
        String[] words = arguments.trim().split("\\s+");
        String enchantment, targetName = null;
        Integer level;
        if (words.length == 2) {
            enchantment = words[0];
            level = level(words[1]);
        } else if (words.length == 3) {
            // <enchantment> <level> <player>, or Essentials' <player> <enchantment> <level>.
            if (level(words[1]) != null && level(words[2]) == null) {
                enchantment = words[0];
                level = level(words[1]);
                targetName = words[2];
            } else {
                targetName = words[0];
                enchantment = words[1];
                level = level(words[2]);
            }
        } else {
            return usage(platform, source);
        }
        if (level == null) return usage(platform, source);

        P target;
        if (targetName != null) {
            if (!NativeHelpCommands.permitted(platform, source, OTHERS)) {
                say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
                return 0;
            }
            target = NativeCommands.resolvePlayer(platform, source, targetName);
        } else {
            target = platform.playerOrNull(source);
            if (target == null) return usage(platform, source);
        }
        if (target == null) return 0;

        List<String> known = platform.enchantmentIds(source);
        if (known.isEmpty()) {
            say(platform, source, "error.unsupported-version", "{prefix} &cThis feature is not supported on this server version.");
            return 0;
        }
        String id = resolve(known, enchantment);
        if (id == null) {
            say(platform, source, "utility.enchant-unknown", "{prefix} &cUnknown enchantment &f{enchant}&c.", "{enchant}", enchantment);
            return 0;
        }
        boolean unsafe = platform.config(source).raw().getBoolean("allow-unsafe-enchants", false)
                && NativeHelpCommands.permitted(platform, source, UNSAFE);
        Outcome outcome = platform.enchantHeld(target, id, level, unsafe);
        if (outcome == null) {
            say(platform, source, "error.unsupported-version", "{prefix} &cThis feature is not supported on this server version.");
            return 0;
        }
        String name = platform.name(target);
        switch (outcome.kind) {
            case NO_ITEM:
                say(platform, source, "utility.hold-item", "{prefix} &cHold an item in your main hand.");
                return 0;
            case UNKNOWN:
                say(platform, source, "utility.enchant-unknown", "{prefix} &cUnknown enchantment &f{enchant}&c.", "{enchant}", enchantment);
                return 0;
            case NOT_APPLICABLE:
                say(platform, source, "give.unsafe-enchant", "{prefix} &cEnchantment &f{enchant} &ccan't be applied to &f{item}&c!",
                        "{enchant}", outcome.enchantment, "{item}", outcome.item);
                return 0;
            case CONFLICT:
                say(platform, source, "give.conflicting-enchants",
                        "{prefix} &cEnchantment &f{enchant} &ccannot be combined with &f{enchant2} &con &f{item}&c!",
                        "{enchant}", outcome.enchantment, "{enchant2}", outcome.other, "{item}", outcome.item);
                return 0;
            case REMOVED:
                say(platform, source, "utility.enchant-removed", "{prefix} &aRemoved &f{enchant} &afrom &f{player}&a's &f{item}&a.",
                        "{enchant}", outcome.enchantment, "{player}", name, "{item}", outcome.item);
                return 1;
            default:
                if (outcome.capped) {
                    say(platform, source, "give.unsafe-level",
                            "{prefix} &eEnchantment &f{enchant} &eexceeds maximum level. Limiting to &f{maxLevel}&e.",
                            "{enchant}", outcome.enchantment, "{maxLevel}", Integer.toString(outcome.level));
                }
                say(platform, source, "utility.enchant-applied", "{prefix} &aApplied &f{enchant} {level} &ato &f{player}&a's &f{item}&a.",
                        "{enchant}", outcome.enchantment, "{level}", Integer.toString(outcome.level), "{player}", name, "{item}", outcome.item);
                return 1;
        }
    }

    /**
     * The registry id {@code token} names, as Paper reads it: the id itself ({@code minecraft:} when no
     * namespace is given), else a Bukkit name from before 1.20.5 or an EssentialsX alias. Null when unknown.
     */
    static String resolve(List<String> known, String token) {
        String clean = token.trim().toLowerCase(Locale.ROOT);
        String full = clean.contains(":") ? clean : "minecraft:" + clean;
        if (known.contains(full)) return full;
        if (clean.contains(":")) return null;
        for (String key : LegacyEnchantments.keys(clean)) {
            if (known.contains("minecraft:" + key)) return "minecraft:" + key;
        }
        return null;
    }

    /** 0 (remove) to 255, or null. */
    static Integer level(String raw) {
        try {
            int level = Integer.parseInt(raw.trim());
            return level < 0 || level > MAX_LEVEL ? null : level;
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    /** {@code minecraft:fire_aspect} and {@code DIAMOND_SWORD} become {@code Fire Aspect} and {@code Diamond Sword}. */
    public static String title(String id) {
        String path = id.substring(id.indexOf(':') + 1).toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        for (String part : path.split("_")) {
            if (part.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return out.toString();
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: {usage}", "{usage}", USAGE);
        return 0;
    }
}
