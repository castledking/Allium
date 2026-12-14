package codes.castled.allium.brigadier;

import codes.castled.allium.item.spec.RawItemData;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeEconomyBackend;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongBinaryOperator;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /cheque <amount>} (everyone, {@code allium.cheque}) writes a money note from your own balance;
 * {@code /cheque <amount|min-max> <player> [signer...]}, or player first ({@code allium.cheque.others},
 * operators and the console), mints one without taking anyone's money, signed by the issuer or, with
 * {@code allium.cheque.signer}, any name. Using the note pays it ({@link NativeCheques}). Registered by
 * reflection where the item library is present.
 */
public final class NativeChequeCommands {
    static final String PERMISSION = "allium.cheque", OTHERS = "allium.cheque.others", SIGNER = "allium.cheque.signer";
    static final String USAGE = "/cheque <amount> [player] [signer]";
    private static final String ITEM = "minecraft:paper";
    /** Picks a whole number of cents in a range; replaced in tests. */
    static LongBinaryOperator random = (min, max) -> min == max ? min : ThreadLocalRandom.current().nextLong(min, max + 1);

    private NativeChequeCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:cheque")
                .requires(NativeCommandTree.permission(platform, PERMISSION, true))
                .executes(ctx -> usage(platform, ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("arguments", StringArgumentType.greedyString())
                        .suggests(onlinePlayers)
                        .executes(ctx -> run(platform, ctx.getSource(), StringArgumentType.getString(ctx, "arguments"))));
        NativeCommandTree.register(dispatcher, root, "cheque", "withdrawmoney");
    }

    static <S, P> int run(NativePlatform<S, P> platform, S source, String arguments) {
        List<String> words = new ArrayList<String>(Arrays.asList(arguments.trim().split("\\s+")));
        if (words.isEmpty() || words.get(0).isEmpty()) return usage(platform, source);
        NativeEconomyBackend economy = platform.economyBackend(source);
        if (words.size() == 1) return own(platform, source, economy, words.get(0));
        if (!NativeHelpCommands.permitted(platform, source, OTHERS)) {
            say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
            return 0;
        }
        String signer = words.size() > 2 ? String.join(" ", words.subList(2, words.size())) : null;
        if (signer != null && !NativeHelpCommands.permitted(platform, source, SIGNER)) {
            say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
            return 0;
        }
        BigDecimal amount = sample(words.get(0));
        String targetName = words.get(1);
        if (amount == null) {
            amount = sample(words.get(1));
            targetName = words.get(0);
        }
        if (amount == null) return invalid(platform, source, words.get(0));
        P target = NativeCommands.resolvePlayer(platform, source, targetName);
        if (target == null) return 0;
        P sender = platform.playerOrNull(source);
        String name = signer != null ? signer : sender == null ? "Console" : platform.name(sender);
        UUID id = UUID.randomUUID();
        if (!deliver(platform, source, economy, target, id, amount, name)) return 0;
        String formatted = economy.formatMoney(amount);
        say(platform, source, "economy.cheque-given",
                "{prefix} &aGave an admin cheque for &e{amount} &ato &f{player}&a, signed by &f{signer}&a.",
                "{amount}", formatted, "{player}", platform.name(target), "{signer}", NativeChequeText.colour(name));
        if (sender == null || !platform.id(sender).equals(platform.id(target))) {
            NativeMessages.tell(platform, source, target, "economy.cheque-received",
                    "{prefix} &aYou received a cheque for &e{amount} &asigned by &f{signer}&a.",
                    "{amount}", formatted, "{signer}", NativeChequeText.colour(name));
        }
        return 1;
    }

    /** A note paid for from the writer's balance. */
    private static <S, P> int own(NativePlatform<S, P> platform, S source, NativeEconomyBackend economy, String raw) {
        P player = NativeCommands.requirePlayer(platform, source);
        if (player == null) return 0;
        BigDecimal amount = amount(raw);
        if (amount == null) return invalid(platform, source, raw);
        UUID self = platform.id(player);
        if (economy.balance(self).compareTo(amount) < 0) {
            say(platform, source, "economy.cheque-funds", "{prefix} &cYou need &e{amount} &cto write this cheque.",
                    "{amount}", economy.formatMoney(amount));
            return 0;
        }
        if (!roomFor(platform, source, player)) return 0;
        if (economy.takeBalance(self, platform.name(player), amount) == null) {
            say(platform, source, "economy.cheque-funds", "{prefix} &cYou need &e{amount} &cto write this cheque.",
                    "{amount}", economy.formatMoney(amount));
            return 0;
        }
        if (!deliver(platform, source, economy, player, UUID.randomUUID(), amount, platform.name(player))) {
            economy.addBalance(self, platform.name(player), amount);
            return 0;
        }
        say(platform, source, "economy.cheque-created", "{prefix} &aCreated a cheque for &e{amount}&a.",
                "{amount}", economy.formatMoney(amount));
        return 1;
    }

    /** Records the note, then gives it; a note that could not be given is taken off the ledger again. */
    private static <S, P> boolean deliver(NativePlatform<S, P> platform, S source, NativeEconomyBackend economy, P target,
                                          UUID id, BigDecimal amount, String signer) {
        if (!roomFor(platform, source, target)) return false;
        if (!NativeCheques.issue(platform.dataDirectory(source), id, amount, signer)) {
            say(platform, source, "economy.payment-failed", "{prefix} &cThe payment could not be completed.");
            return false;
        }
        if (Boolean.TRUE.equals(NativeKitCommands.giveOne(platform, source, target, forms(id, amount, signer, economy.formatMoney(amount))))) {
            return true;
        }
        NativeCheques.cancel(platform.dataDirectory(source), id);
        say(platform, source, "error.unsupported-version", "{prefix} &cThis feature is not supported on this server version.");
        return false;
    }

    private static <S, P> boolean roomFor(NativePlatform<S, P> platform, S source, P target) {
        Integer free = platform.freeSlots(target);
        if (free == null) {
            say(platform, source, "error.unsupported-version", "{prefix} &cThis feature is not supported on this server version.");
            return false;
        }
        if (free < 1) {
            say(platform, source, "economy.cheque-full", "{prefix} &c{player}'s inventory is full.", "{player}", platform.name(target));
            return false;
        }
        return true;
    }

    /** The /give item argument for a note in each game version's syntax, newest first. */
    static List<String> forms(UUID id, BigDecimal amount, String signer, String formatted) {
        String values = "PublicBukkitValues:{\"allium:cheque_id\":" + quote(id.toString())
                + ",\"allium:cheque_amount_minor\":" + amount.movePointRight(2).longValueExact() + "L"
                + ",\"allium:cheque_signer\":" + quote(signer) + "}";
        String name = "§a§lMoney Note §7(Right Click)";
        List<String> lore = Arrays.asList("§fValue: §a" + formatted, "§fSigner: §e" + NativeChequeText.colour(signer));
        List<String> forms = new ArrayList<String>();
        forms.addAll(NativeKitCommands.forms(ITEM, new RawItemData(RawItemData.Kind.COMPONENTS,
                "[minecraft:custom_data={" + values + "},minecraft:enchantment_glint_override=true]"),
                Collections.<String, Integer>emptyMap(), name, lore, false));
        forms.addAll(NativeKitCommands.forms(ITEM, new RawItemData(RawItemData.Kind.NBT,
                "{" + values + ",Enchantments:[{id:\"minecraft:unbreaking\",lvl:1s}],HideFlags:1}"),
                Collections.<String, Integer>emptyMap(), name, lore, false));
        return forms;
    }

    /** A positive amount in cents, or null. */
    static BigDecimal amount(String raw) {
        BigDecimal parsed = NativeEconomy.parseAmount(raw);
        if (parsed == null) return null;
        parsed = parsed.setScale(2, RoundingMode.HALF_UP);
        return parsed.signum() > 0 ? parsed : null;
    }

    /** An amount, or a {@code min-max} range sampled in whole cents; null when it is neither. */
    static BigDecimal sample(String raw) {
        int dash = raw.indexOf('-', 1);
        if (dash < 0) return amount(raw);
        BigDecimal min = amount(raw.substring(0, dash)), max = amount(raw.substring(dash + 1));
        if (min == null || max == null || min.compareTo(max) > 0) return null;
        long cents = random.applyAsLong(min.movePointRight(2).longValueExact(), max.movePointRight(2).longValueExact());
        return BigDecimal.valueOf(cents, 2);
    }

    private static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static <S, P> int invalid(NativePlatform<S, P> platform, S source, String raw) {
        say(platform, source, "economy.invalid-arguments", "{prefix} &cInvalid amount &f{input}&c.", "{input}", raw);
        return 0;
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: {usage}", "{usage}", USAGE);
        return 0;
    }
}
