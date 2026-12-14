package codes.castled.allium.brigadier;

import codes.castled.allium.item.spec.RawItemData;
import codes.castled.allium.xp.Experience;
import codes.castled.allium.xp.XpBottles;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntBinaryOperator;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /xpbottle <amount|amountL|all> [player]}, as on Paper: turns the player's experience into an
 * experience bottle that gives it back when used ({@link NativeXpBottles}), or mints one for another
 * player ({@code allium.xpbottle.other}, which takes {@code min-max} ranges). Registered by reflection
 * where the item library is present.
 */
public final class NativeXpBottleCommands {
    static final String PERMISSION = "allium.xpbottle";
    static final String OTHER = "allium.xpbottle.other";
    static final String OTHERS_ALIAS = "allium.xpbottle.others";
    static final String USAGE = "/xpbottle <amount|amountL|all> [player]";
    private static final String ITEM = "minecraft:experience_bottle";
    /** Picks a value in a {@code min-max} range; replaced in tests. */
    static IntBinaryOperator random = (min, max) -> min == max ? min : ThreadLocalRandom.current().nextInt(min, max + 1);

    private NativeXpBottleCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:xpbottle")
                .requires(NativeCommandTree.permission(platform, PERMISSION, true))
                .executes(ctx -> {
                    say(platform, ctx.getSource(), "error.invalid-args", "{prefix} &cUsage: {usage}", "{usage}", USAGE);
                    return 0;
                })
                .then(RequiredArgumentBuilder.<S, String>argument("amount", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            for (String option : new String[]{"all", "100", "10L"}) {
                                if (option.startsWith(builder.getRemaining().toLowerCase(Locale.ROOT))) builder.suggest(option);
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> withdraw(platform, ctx.getSource(), StringArgumentType.getString(ctx, "amount")))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .requires(platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, OTHER)
                                        || NativeHelpCommands.permitted(platform, source, OTHERS_ALIAS)))
                                .suggests(onlinePlayers)
                                .executes(ctx -> mint(platform, ctx.getSource(), StringArgumentType.getString(ctx, "amount"),
                                        StringArgumentType.getString(ctx, "player")))));
        NativeCommandTree.register(dispatcher, root, "xpbottle", "bottle", "expbottle", "withdrawxp");
    }

    /** Turns the sender's own experience into a bottle. */
    static <S, P> int withdraw(NativePlatform<S, P> platform, S source, String raw) {
        P player = NativeCommands.requirePlayer(platform, source);
        if (player == null) return 0;
        boolean all = raw.equalsIgnoreCase("all");
        OptionalInt parsed = all ? OptionalInt.empty() : XpBottles.parseAmount(raw, false, (min, max) -> min);
        if (!all && !parsed.isPresent()) return invalid(platform, source, raw);
        Experience.State before = platform.experience(player);
        if (before == null) return unsupported(platform, source);
        long available = before.total();
        long requested = all ? Math.min(Integer.MAX_VALUE, available) : parsed.getAsInt();
        if (requested <= 0 || available < requested) {
            say(platform, source, "utility.xpbottle-not-enough", "{prefix} &cYou need &f{points} XP &cbut only have &f{current} XP&c.",
                    "{points}", Long.toString(Math.max(1L, requested)), "{current}", Long.toString(available));
            return 0;
        }
        int amount = (int) requested;
        if (!give(platform, source, player, amount, platform.name(player))) return 0;
        platform.setExperience(player, Experience.fromTotal(available - amount));
        say(platform, source, "utility.xpbottle-created", "{prefix} &aCreated an XP bottle for &f{points} XP&a.",
                "{points}", Integer.toString(amount));
        return 1;
    }

    /** Mints a bottle for another player without taking anyone's experience. */
    static <S, P> int mint(NativePlatform<S, P> platform, S source, String raw, String targetName) {
        OptionalInt parsed = XpBottles.parseAmount(raw, true, random);
        if (!parsed.isPresent()) return invalid(platform, source, raw);
        P target = NativeCommands.resolvePlayer(platform, source, targetName);
        if (target == null) return 0;
        P sender = platform.playerOrNull(source);
        String signer = sender == null ? "Console" : platform.name(sender);
        int amount = parsed.getAsInt();
        if (!give(platform, source, target, amount, signer)) return 0;
        String points = Integer.toString(amount);
        if (sender != null && platform.id(sender).equals(platform.id(target))) {
            say(platform, source, "utility.xpbottle-created", "{prefix} &aCreated an XP bottle for &f{points} XP&a.", "{points}", points);
        } else {
            say(platform, source, "utility.xpbottle-given", "{prefix} &aGave an XP bottle for &f{points} XP &ato &f{player}&a.",
                    "{points}", points, "{player}", platform.name(target));
            NativeMessages.tell(platform, source, target, "utility.xpbottle-received",
                    "{prefix} &aYou received an XP bottle for &f{points} XP &afrom &f{signer}&a.",
                    "{points}", points, "{signer}", signer);
        }
        return 1;
    }

    /** The /give item argument for a bottle in each game version's syntax, newest first. */
    static List<String> forms(int amount, String signer) {
        String safe = signer == null || signer.trim().isEmpty() ? "Console" : signer;
        String quoted = "\"" + safe.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        String values = "PublicBukkitValues:{\"allium:" + XpBottles.KEY_AMOUNT + "\":" + amount
                + ",\"allium:" + XpBottles.KEY_SIGNER + "\":" + quoted + "}";
        String name = "§b§lXP Bottle §7(Right Click)";
        List<String> lore = Arrays.asList("§fExperience: §a" + amount + " XP", "§fSigner: §e" + safe);
        List<String> forms = new ArrayList<String>();
        forms.addAll(NativeKitCommands.forms(ITEM, new RawItemData(RawItemData.Kind.COMPONENTS,
                "[minecraft:custom_data={" + values + "},minecraft:enchantment_glint_override=true]"),
                Collections.<String, Integer>emptyMap(), name, lore, false));
        forms.addAll(NativeKitCommands.forms(ITEM, new RawItemData(RawItemData.Kind.NBT,
                "{" + values + ",Enchantments:[{id:\"minecraft:unbreaking\",lvl:1s}],HideFlags:1}"),
                Collections.<String, Integer>emptyMap(), name, lore, false));
        return forms;
    }

    private static <S, P> boolean give(NativePlatform<S, P> platform, S source, P target, int amount, String signer) {
        Integer free = platform.freeSlots(target);
        if (free == null) {
            unsupported(platform, source);
            return false;
        }
        if (free < 1) {
            say(platform, source, "utility.xpbottle-inventory-full", "{prefix} &c{player}'s inventory is full.",
                    "{player}", platform.name(target));
            return false;
        }
        for (String form : forms(amount, signer)) {
            String command = "give " + platform.name(target) + " " + form + " 1";
            Boolean parses = platform.canRun(source, command);
            if (parses == null) break;
            if (!parses) continue;
            Integer given = platform.runAsServer(source, command);
            if (given != null && given > 0) return true;
            break;
        }
        unsupported(platform, source);
        return false;
    }

    private static <S, P> int invalid(NativePlatform<S, P> platform, S source, String raw) {
        say(platform, source, "utility.xp-invalid",
                "{prefix} &f{input} &cis not an amount: use points like &f100 &cor levels like &f5L &c(up to level &f{max}&c).",
                "{input}", raw, "{max}", Integer.toString(Experience.MAX_LEVEL));
        return 0;
    }

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        say(platform, source, "utility.xpbottle-unavailable", "{prefix} &cXP bottle metadata is unavailable on this server.");
        return 0;
    }
}
