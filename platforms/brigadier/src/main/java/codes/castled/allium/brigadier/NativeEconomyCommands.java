package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeEconomyBackend;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.NativeWorth;
import codes.castled.allium.portable.PlayerNameSearch;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * Shared Brigadier economy commands for native Fabric (1.14–26.3) and NeoForge (1.20.2–26.3):
 * {@code /balance}, {@code /pay}, {@code /paytoggle}, {@code /payon}, {@code /payoff},
 * {@code /payconfirmtoggle}, {@code /payconfirmon}, {@code /payconfirmoff},
 * {@code /eco}, {@code /baltop}, {@code /worth}, {@code /setworth}, and {@code /sell}.
 */
public final class NativeEconomyCommands {
    private static final int BALTOP_PAGE_SIZE = 10;

    private static final class ResolvedAccount<P> {
        final UUID id;
        final String name;
        final P online;

        ResolvedAccount(UUID id, String name, P online) {
            this.id = id;
            this.name = name;
            this.online = online;
        }
    }

    private NativeEconomyCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       NativeEconomy.PendingConfirmations confirmations,
                                       SuggestionProvider<S> onlinePlayers,
                                       SuggestionProvider<S> onOff) {
        SuggestionProvider<S> knownPlayers = (ctx, builder) -> {
            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
            Set<String> names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for (P online : platform.onlinePlayers(ctx.getSource())) {
                String n = platform.name(online);
                if (n != null) names.add(n);
            }
            names.addAll(new NativeEconomy(platform.dataDirectory(ctx.getSource())).knownNames());
            for (String n : names) {
                if (n.toLowerCase(Locale.ROOT).startsWith(rem)) builder.suggest(n);
            }
            return builder.buildFuture();
        };

        SuggestionProvider<S> worthItems = (ctx, builder) -> {
            for (String item : new NativeWorth(platform.dataDirectory(ctx.getSource())).suggestions(builder.getRemaining())) {
                builder.suggest(item);
            }
            return builder.buildFuture();
        };

        registerBalance(dispatcher, platform, knownPlayers);
        registerPay(dispatcher, platform, confirmations, onlinePlayers);
        registerPaymentToggles(dispatcher, platform, confirmations, knownPlayers, onOff);
        registerEco(dispatcher, platform, knownPlayers);
        registerBaltop(dispatcher, platform);
        registerWorthAndSell(dispatcher, platform, worthItems);
    }

    // ==================== /balance ====================

    private static <S, P> void registerBalance(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                               SuggestionProvider<S> knownPlayers) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:balance")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    NativeEconomyBackend eco = platform.economyBackend(source);
                    BigDecimal bal = eco.balance(platform.id(player));
                    say(platform, source, "economy.balance", "{prefix} &fBalance: &a{amount}", "{amount}", eco.formatMoney(bal));
                    return 1;
                })
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            ResolvedAccount<P> target = resolveAccount(platform, source,
                                    StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            NativeEconomyBackend eco = platform.economyBackend(source);
                            say(platform, source, "economy.balance-other", "{prefix} &f{player}&f's balance: &a{amount}",
                                    "{player}", target.name, "{amount}", eco.formatMoney(eco.balance(target.id)));
                            return 1;
                        }));
        registerAliases(dispatcher, root, "balance", "bal");
    }

    // ==================== /pay ====================

    private static <S, P> void registerPay(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                           NativeEconomy.PendingConfirmations confirmations,
                                           SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:pay")
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .then(RequiredArgumentBuilder.<S, String>argument("amount", StringArgumentType.word())
                                .executes(ctx -> executePay(platform, confirmations, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player"),
                                        StringArgumentType.getString(ctx, "amount")))));
        registerAliases(dispatcher, root, "pay");
    }

    private static <S, P> int executePay(NativePlatform<S, P> platform,
                                         NativeEconomy.PendingConfirmations confirmations,
                                         S source, String targetQuery, String rawAmount) {
        P payer = requirePlayer(platform, source);
        if (payer == null) return 0;
        P target = resolveOnline(platform, source, targetQuery);
        if (target == null) return 0;
        UUID payerId = platform.id(payer);
        UUID targetId = platform.id(target);
        if (payerId.equals(targetId)) {
            say(platform, source, "economy.pay-self", "{prefix} &cYou can't pay yourself.");
            return 0;
        }
        BigDecimal amount = NativeEconomy.parseAmount(rawAmount);
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            say(platform, source, "economy.invalid-arguments", "{prefix} &cInvalid amount &f{input}&c.", "{input}", rawAmount);
            return 0;
        }
        NativeEconomyBackend backend = platform.economyBackend(source);
        if (!backend.supportsDecimals()) {
            amount = amount.setScale(0, RoundingMode.HALF_UP).setScale(2, RoundingMode.HALF_UP);
            if (amount.compareTo(BigDecimal.ONE) < 0) {
                say(platform, source, "economy.below-minimum", "{prefix} &c{provider} needs whole amounts of at least 1.",
                        "{provider}", backend.providerName());
                return 0;
            }
        }
        NativeEconomy prefs = new NativeEconomy(platform.dataDirectory(source));
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        if (!platform.isGamemaster(source)) {
            if (!prefs.acceptsPayments(targetId) || settings.isIgnoring(targetId, payerId)) {
                say(platform, source, "economy.payment-refused", "{prefix} &cThat player can't receive payments right now.",
                        "{player}", platform.name(target));
                return 0;
            }
        }
        if (backend.balance(payerId).compareTo(amount) < 0) {
            say(platform, source, "economy.refused.insufficient-funds", "{prefix} &cYou don't have enough funds for that.",
                    "{balance}", backend.formatMoney(backend.balance(payerId)));
            return 0;
        }
        if (prefs.requiresPayConfirm(payerId) && !confirmations.confirmOrArm(payerId, targetId, amount)) {
            say(platform, source, "economy.pay-confirm",
                    "{prefix} &eConfirm paying &f{amount} &eto &f{player}&e? Type &f/pay {player} {raw_amount} &eagain within &f30s&e.",
                    "{amount}", backend.formatMoney(amount), "{player}", platform.name(target), "{raw_amount}", amount.toPlainString());
            return 1;
        }
        if (!backend.transfer(payerId, platform.name(payer), targetId, platform.name(target), amount)) {
            say(platform, source, "economy.payment-failed", "{prefix} &cThe payment could not be completed.");
            return 0;
        }
        String formatted = backend.formatMoney(amount);
        say(platform, source, "economy.payment-sent", "{prefix} &aPaid &f{amount} &ato &f{player}&a.",
                "{amount}", formatted, "{player}", platform.name(target));
        tell(platform, source, target, "economy.payment-received", "{prefix} &aReceived &f{amount} &afrom &f{player}&a.",
                "{amount}", formatted, "{player}", platform.name(payer));
        return 1;
    }

    // ==================== /paytoggle & /payconfirmtoggle ====================

    private static <S, P> void registerPaymentToggles(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                      NativeEconomy.PendingConfirmations confirmations,
                                                      SuggestionProvider<S> knownPlayers,
                                                      SuggestionProvider<S> onOff) {
        registerPayToggleFamily(dispatcher, platform, confirmations, knownPlayers, onOff, false);
        registerPayToggleFamily(dispatcher, platform, confirmations, knownPlayers, onOff, true);
    }

    private static <S, P> void registerPayToggleFamily(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                       NativeEconomy.PendingConfirmations confirmations,
                                                       SuggestionProvider<S> knownPlayers,
                                                       SuggestionProvider<S> onOff, boolean confirmMode) {
        String base = confirmMode ? "payconfirmtoggle" : "paytoggle";
        String onCmd = confirmMode ? "payconfirmon" : "payon";
        String offCmd = confirmMode ? "payconfirmoff" : "payoff";

        LiteralArgumentBuilder<S> toggle = LiteralArgumentBuilder.<S>literal("allium:" + base)
                .executes(ctx -> setPayPref(platform, confirmations, ctx.getSource(), confirmMode, null, null))
                .then(RequiredArgumentBuilder.<S, String>argument("state", StringArgumentType.word())
                        .suggests(onOff)
                        .executes(ctx -> setPayPref(platform, confirmations, ctx.getSource(), confirmMode,
                                StringArgumentType.getString(ctx, "state"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .requires(platform.gamemasterRequirement())
                                .suggests(knownPlayers)
                                .executes(ctx -> setPayPref(platform, confirmations, ctx.getSource(), confirmMode,
                                        StringArgumentType.getString(ctx, "state"),
                                        StringArgumentType.getString(ctx, "player")))));
        registerAliases(dispatcher, toggle, base);

        LiteralArgumentBuilder<S> forceOn = LiteralArgumentBuilder.<S>literal("allium:" + onCmd)
                .executes(ctx -> setPayPref(platform, confirmations, ctx.getSource(), confirmMode, "on", null))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(platform.gamemasterRequirement())
                        .suggests(knownPlayers)
                        .executes(ctx -> setPayPref(platform, confirmations, ctx.getSource(), confirmMode, "on",
                                StringArgumentType.getString(ctx, "player"))));
        registerAliases(dispatcher, forceOn, onCmd);

        LiteralArgumentBuilder<S> forceOff = LiteralArgumentBuilder.<S>literal("allium:" + offCmd)
                .executes(ctx -> setPayPref(platform, confirmations, ctx.getSource(), confirmMode, "off", null))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(platform.gamemasterRequirement())
                        .suggests(knownPlayers)
                        .executes(ctx -> setPayPref(platform, confirmations, ctx.getSource(), confirmMode, "off",
                                StringArgumentType.getString(ctx, "player"))));
        registerAliases(dispatcher, forceOff, offCmd);
    }

    private static <S, P> int setPayPref(NativePlatform<S, P> platform,
                                         NativeEconomy.PendingConfirmations confirmations,
                                         S source, boolean confirmMode, String rawState, String targetName) {
        Boolean desired = null;
        if (rawState != null) {
            if ("on".equalsIgnoreCase(rawState)) desired = Boolean.TRUE;
            else if ("off".equalsIgnoreCase(rawState)) desired = Boolean.FALSE;
            else {
                say(platform, source, "error.on-off", "{prefix} &cUse &fon &cor &foff&c.");
                return 0;
            }
        }
        ResolvedAccount<P> target;
        if (targetName != null) {
            target = resolveAccount(platform, source, targetName);
            if (target == null) return 0;
        } else {
            P self = requirePlayer(platform, source);
            if (self == null) return 0;
            target = new ResolvedAccount<P>(platform.id(self), platform.name(self), self);
        }
        NativeEconomy eco = new NativeEconomy(platform.dataDirectory(source));
        boolean current = confirmMode ? eco.requiresPayConfirm(target.id) : eco.acceptsPayments(target.id);
        boolean next = desired == null ? !current : desired.booleanValue();
        boolean saved = confirmMode
                ? eco.setRequiresPayConfirm(target.id, target.name, next)
                : eco.setAcceptsPayments(target.id, target.name, next);
        if (!saved) {
            say(platform, source, "economy.preferences-save-failed", "{prefix} &cPayment preference could not be saved.");
            return 0;
        }
        if (confirmMode && !next) confirmations.clear(target.id);
        String label = confirmMode ? "Payment confirmation" : "Payments";
        if (targetName == null) {
            if (confirmMode) {
                if (next) say(platform, source, "economy.pay-confirm-on", "{prefix} &aPayment confirmation enabled.");
                else say(platform, source, "economy.pay-confirm-off", "{prefix} &7Payment confirmation disabled.");
            } else if (next) {
                say(platform, source, "economy.payments-enabled", "{prefix} &aPayments enabled.");
            } else {
                say(platform, source, "economy.payments-disabled", "{prefix} &7Payments disabled.");
            }
        } else {
            say(platform, source, next ? "economy.preference-on-other" : "economy.preference-off-other",
                    next ? "{prefix} &a{setting} enabled for &f{player}&a." : "{prefix} &7{setting} disabled for &f{player}&7.",
                    "{setting}", label, "{player}", target.name);
        }
        return 1;
    }

    // ==================== /eco ====================

    private static <S, P> void registerEco(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                           SuggestionProvider<S> knownPlayers) {
        LiteralArgumentBuilder<S> eco = LiteralArgumentBuilder.<S>literal("allium:eco")
                .requires(platform.gamemasterRequirement())
                .then(ecoAmountBranch(platform, knownPlayers, "give"))
                .then(ecoAmountBranch(platform, knownPlayers, "take"))
                .then(ecoAmountBranch(platform, knownPlayers, "set"))
                .then(LiteralArgumentBuilder.<S>literal("reset")
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .suggests(knownPlayers)
                                .executes(ctx -> executeEco(platform, ctx.getSource(), "reset",
                                        StringArgumentType.getString(ctx, "player"), null))));
        registerAliases(dispatcher, eco, "eco", "economy", "money");
    }

    private static <S, P> LiteralArgumentBuilder<S> ecoAmountBranch(NativePlatform<S, P> platform,
                                                                    SuggestionProvider<S> knownPlayers,
                                                                    String action) {
        return LiteralArgumentBuilder.<S>literal(action)
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(knownPlayers)
                        .then(RequiredArgumentBuilder.<S, String>argument("amount", StringArgumentType.word())
                                .executes(ctx -> executeEco(platform, ctx.getSource(), action,
                                        StringArgumentType.getString(ctx, "player"),
                                        StringArgumentType.getString(ctx, "amount")))));
    }

    private static <S, P> int executeEco(NativePlatform<S, P> platform, S source, String action,
                                         String targetQuery, String rawAmount) {
        ResolvedAccount<P> target = resolveAccount(platform, source, targetQuery);
        if (target == null) return 0;
        NativeEconomyBackend eco = platform.economyBackend(source);
        if ("reset".equals(action)) {
            BigDecimal start = eco.resetBalance(target.id, target.name);
            if (start == null) {
                say(platform, source, "economy.admin-failed", "{prefix} &cCould not change &f{player}&c's balance.",
                        "{player}", target.name);
                return 0;
            }
            say(platform, source, "economy.admin-set", "{prefix} &aBalance for &f{player} &ais now &e{balance}&a.",
                    "{player}", target.name, "{balance}", eco.formatMoney(start));
            return 1;
        }
        BigDecimal amount = NativeEconomy.parseAmount(rawAmount);
        if (amount == null || (!"set".equals(action) && amount.compareTo(BigDecimal.ZERO) <= 0)) {
            say(platform, source, "economy.invalid-arguments", "{prefix} &cInvalid amount &f{input}&c.", "{input}", rawAmount);
            return 0;
        }
        if (!eco.supportsDecimals()) {
            amount = amount.setScale(0, RoundingMode.HALF_UP).setScale(2, RoundingMode.HALF_UP);
            if (!"set".equals(action) && amount.compareTo(BigDecimal.ONE) < 0) {
                say(platform, source, "economy.below-minimum", "{prefix} &c{provider} needs whole amounts of at least 1.",
                        "{provider}", eco.providerName());
                return 0;
            }
        }
        if ("give".equals(action)) {
            BigDecimal next = eco.addBalance(target.id, target.name, amount);
            if (next == null) {
                say(platform, source, "economy.admin-failed", "{prefix} &cCould not change &f{player}&c's balance.",
                        "{player}", target.name);
                return 0;
            }
            say(platform, source, "economy.admin-give", "{prefix} &e{amount} &aadded to &f{player}&a. New balance: &e{balance}",
                    "{amount}", eco.formatMoney(amount), "{player}", target.name, "{balance}", eco.formatMoney(next));
            if (target.online != null) {
                tell(platform, source, target.online, "economy.admin-received", "{prefix} &e{amount} &ahas been added to your account.",
                        "{amount}", eco.formatMoney(amount));
            }
            return 1;
        }
        if ("take".equals(action)) {
            BigDecimal next = eco.takeBalance(target.id, target.name, amount);
            if (next == null) {
                say(platform, source, "economy.refused.insufficient-funds", "{prefix} &c{player} does not have &f{amount}&c.",
                        "{player}", target.name, "{amount}", eco.formatMoney(amount));
                return 0;
            }
            say(platform, source, "economy.admin-take", "{prefix} &e{amount} &aremoved from &f{player}&a. New balance: &e{balance}",
                    "{amount}", eco.formatMoney(amount), "{player}", target.name, "{balance}", eco.formatMoney(next));
            return 1;
        }
        if ("set".equals(action)) {
            if (!eco.setBalance(target.id, target.name, amount)) {
                say(platform, source, "economy.admin-failed", "{prefix} &cCould not change &f{player}&c's balance.",
                        "{player}", target.name);
                return 0;
            }
            say(platform, source, "economy.admin-set", "{prefix} &aBalance for &f{player} &ais now &e{balance}&a.",
                    "{player}", target.name, "{balance}", eco.formatMoney(amount));
            return 1;
        }
        return 0;
    }

    // ==================== /baltop ====================

    private static <S, P> void registerBaltop(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:baltop")
                .executes(ctx -> showBaltop(platform, ctx.getSource(), 1))
                .then(RequiredArgumentBuilder.<S, Integer>argument("page", IntegerArgumentType.integer(1))
                        .executes(ctx -> showBaltop(platform, ctx.getSource(),
                                IntegerArgumentType.getInteger(ctx, "page"))));
        registerAliases(dispatcher, root, "baltop", "balancetop");
    }

    private static <S, P> int showBaltop(NativePlatform<S, P> platform, S source, int requestedPage) {
        NativeEconomyBackend eco = platform.economyBackend(source);
        List<NativeEconomy.AccountEntry> entries = eco.topAccounts();
        if (entries.isEmpty()) {
            say(platform, source, "economy.top-empty", "&7No accounts found.");
            return 1;
        }
        BigDecimal total = NativeEconomy.ZERO;
        for (NativeEconomy.AccountEntry e : entries) {
            total = total.add(e.balance);
        }
        int pages = Math.max(1, (entries.size() + BALTOP_PAGE_SIZE - 1) / BALTOP_PAGE_SIZE);
        int page = Math.max(1, Math.min(requestedPage, pages));
        int start = (page - 1) * BALTOP_PAGE_SIZE;
        int end = Math.min(entries.size(), start + BALTOP_PAGE_SIZE);
        say(platform, source, "economy.top", "{prefix} &fBalancetop &7[{page}/{pages}]",
                "{page}", Integer.toString(page), "{pages}", Integer.toString(pages));
        say(platform, source, "economy.top-total", " &f\u25aa Server Total: &a{total}", "{total}", eco.formatMoney(total));
        for (int i = start; i < end; i++) {
            NativeEconomy.AccountEntry e = entries.get(i);
            say(platform, source, "economy.top-entry", "&e&l#{rank} &f{player} &7\u2500 &a{balance}",
                    "{rank}", Integer.toString(i + 1), "{player}", e.name, "{balance}", eco.formatMoney(e.balance));
        }
        return 1;
    }

    // ==================== /worth, /setworth, /sell ====================

    private static <S, P> void registerWorthAndSell(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                    SuggestionProvider<S> worthItems) {
        LiteralArgumentBuilder<S> worth = LiteralArgumentBuilder.<S>literal("allium:worth")
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    String itemId = platform.heldItemId(player);
                    int count = platform.heldItemCount(player);
                    if (itemId == null || count <= 0) {
                        say(platform, source, "utility.hold-item", "{prefix} &cHold an item in your main hand.");
                        return 0;
                    }
                    return reportWorth(platform, source, itemId, count, platform.heldCustomName(player));
                })
                .then(RequiredArgumentBuilder.<S, String>argument("item", StringArgumentType.word())
                        .suggests(worthItems)
                        .executes(ctx -> reportWorth(platform, ctx.getSource(),
                                StringArgumentType.getString(ctx, "item"), 1, null)));
        registerAliases(dispatcher, worth, "worth", "price");

        LiteralArgumentBuilder<S> setWorth = LiteralArgumentBuilder.<S>literal("allium:setworth")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("price", StringArgumentType.word())
                        .executes(ctx -> {
                            S source = ctx.getSource();
                            P player = requirePlayer(platform, source);
                            if (player == null) return 0;
                            String itemId = platform.heldItemId(player);
                            if (itemId == null) {
                                say(platform, source, "utility.hold-item", "{prefix} &cHold an item in your main hand.");
                                return 0;
                            }
                            return updateWorth(platform, source, itemId, StringArgumentType.getString(ctx, "price"),
                                    platform.heldCustomName(player));
                        })
                        .then(RequiredArgumentBuilder.<S, String>argument("item", StringArgumentType.word())
                                .suggests(worthItems)
                                .executes(ctx -> updateWorth(platform, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "item"),
                                        StringArgumentType.getString(ctx, "price"), null))));
        registerAliases(dispatcher, setWorth, "setworth");

        LiteralArgumentBuilder<S> sell = LiteralArgumentBuilder.<S>literal("allium:sell")
                .executes(ctx -> sellHand(platform, ctx.getSource()))
                .then(LiteralArgumentBuilder.<S>literal("hand").executes(ctx -> sellHand(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("all").executes(ctx -> sellAll(platform, ctx.getSource())));
        registerAliases(dispatcher, sell, "sell");
    }

    private static <S, P> int reportWorth(NativePlatform<S, P> platform, S source, String rawItem, int count, String customName) {
        String id = NativeWorth.normalizeItemId(rawItem);
        if (id.isEmpty()) {
            say(platform, source, "worth.unknown-item", "{prefix} &cUnknown item &f{item}&c.", "{item}", rawItem);
            return 0;
        }
        NativeWorth worth = new NativeWorth(platform.dataDirectory(source));
        BigDecimal unit = worth.priceOf(id);
        String label = NativeNames.item(id, customName);
        if (unit == null) {
            say(platform, source, "worth.not-sellable", "{prefix} &f{item} &ccannot be sold.", "{item}", label);
            return 0;
        }
        if (count > 1) {
            BigDecimal stackTotal = unit.multiply(BigDecimal.valueOf(count)).setScale(2, RoundingMode.HALF_UP);
            say(platform, source, "worth.amount", "{prefix} &f{amount} {item} &7sell for &a{total} &7({each} each).",
                    "{amount}", Integer.toString(count), "{item}", label, "{total}", NativeEconomy.format(stackTotal), "{each}", NativeEconomy.format(unit));
        } else {
            say(platform, source, "worth.each", "{prefix} &f{item} &7is worth &a{each} &7each.", "{item}", label, "{each}", NativeEconomy.format(unit));
        }
        return 1;
    }

    private static <S, P> int updateWorth(NativePlatform<S, P> platform, S source, String rawItem, String rawPrice, String customName) {
        String id = NativeWorth.normalizeItemId(rawItem);
        if (id.isEmpty()) {
            say(platform, source, "worth.unknown-item", "{prefix} &cUnknown item &f{item}&c.", "{item}", rawItem);
            return 0;
        }
        BigDecimal price = NativeEconomy.parseAmount(rawPrice);
        if (price == null) {
            say(platform, source, "worth.invalid-price",
                    "{prefix} &cThe price must be a number such as &f2.50&c; a negative price stops the item selling.");
            return 0;
        }
        NativeWorth worth = new NativeWorth(platform.dataDirectory(source));
        if (!worth.setPrice(id, price)) {
            say(platform, source, "worth.save-failed", "{prefix} &cCould not save worth.yml: {reason}", "{reason}", id);
            return 0;
        }
        String label = NativeNames.item(id, customName);
        if (price.compareTo(BigDecimal.ZERO) == 0) {
            say(platform, source, "worth.removed", "{prefix} &f{item} &eno longer sells.", "{item}", label);
        } else {
            say(platform, source, "worth.set", "{prefix} &aSet the worth of &f{item} &ato &f{price} &aeach.",
                    "{item}", label, "{price}", NativeEconomy.format(price));
        }
        return 1;
    }

    private static <S, P> int sellHand(NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        String itemId = platform.heldItemId(player);
        int count = platform.heldItemCount(player);
        if (itemId == null || count <= 0) {
            say(platform, source, "utility.hold-item", "{prefix} &cHold an item in your main hand.");
            return 0;
        }
        NativeWorth worth = new NativeWorth(platform.dataDirectory(source));
        BigDecimal unit = worth.priceOf(itemId);
        String label = NativeNames.item(itemId, platform.heldCustomName(player));
        if (unit == null) {
            say(platform, source, "worth.not-sellable", "{prefix} &f{item} &ccannot be sold.", "{item}", label);
            return 0;
        }
        NativeEconomyBackend eco = platform.economyBackend(source);
        BigDecimal preview = unit.multiply(BigDecimal.valueOf(count)).setScale(2, RoundingMode.HALF_UP);
        if (!eco.supportsDecimals() && preview.setScale(0, RoundingMode.HALF_UP).compareTo(BigDecimal.ONE) < 0) {
            say(platform, source, "worth.worthless", "{prefix} &f{item} &cis worthless, so it is not sold.", "{item}", label);
            return 0;
        }
        int removed = platform.consumeHeldItem(player);
        if (removed <= 0) {
            say(platform, source, "sell.nothing", "{prefix} &cNothing there can be sold.");
            return 0;
        }
        BigDecimal earned = unit.multiply(BigDecimal.valueOf(removed)).setScale(2, RoundingMode.HALF_UP);
        eco.addBalance(platform.id(player), platform.name(player), earned);
        say(platform, source, "sell.sold", "{prefix} &aSold &f{amount} {item} &afor &f{total} &7({each} each)&a.",
                "{amount}", Integer.toString(removed), "{item}", label, "{total}", eco.formatMoney(earned), "{each}", NativeEconomy.format(unit));
        return 1;
    }

    private static <S, P> int sellAll(NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeWorth worth = new NativeWorth(platform.dataDirectory(source));
        Map<String, Integer> sold = platform.consumeSellableItems(player, id -> worth.priceOf(id) != null);
        if (sold == null || sold.isEmpty()) {
            say(platform, source, "sell.nothing", "{prefix} &cNothing there can be sold.");
            return 0;
        }
        int totalItems = 0;
        BigDecimal totalEarned = NativeEconomy.ZERO;
        for (Map.Entry<String, Integer> entry : sold.entrySet()) {
            int qty = entry.getValue() == null ? 0 : entry.getValue().intValue();
            if (qty <= 0) continue;
            BigDecimal unit = worth.priceOf(entry.getKey());
            if (unit == null) continue;
            totalItems += qty;
            totalEarned = totalEarned.add(unit.multiply(BigDecimal.valueOf(qty)));
        }
        totalEarned = totalEarned.setScale(2, RoundingMode.HALF_UP);
        if (totalItems <= 0 || totalEarned.compareTo(BigDecimal.ZERO) <= 0) {
            say(platform, source, "sell.nothing", "{prefix} &cNothing there can be sold.");
            return 0;
        }
        NativeEconomyBackend eco = platform.economyBackend(source);
        eco.addBalance(platform.id(player), platform.name(player), totalEarned);
        say(platform, source, "sell.sold-bulk", "{prefix} &aSold &f{items} &afor &f{total}&a.",
                "{items}", totalItems + " item(s)", "{total}", eco.formatMoney(totalEarned));
        return 1;
    }

    // ==================== Shared Helpers ====================

    private static <S, P> P requirePlayer(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        if (player == null) {
            say(platform, source, "error.player-only", "{prefix} &cThis command can only be used by players.");
        }
        return player;
    }

    private static <S, P> P resolveOnline(NativePlatform<S, P> platform, S source, String query) {
        P found = findOnline(platform, source, query);
        if (found == null) {
            say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
        }
        return found;
    }

    private static <S, P> P findOnline(NativePlatform<S, P> platform, S source, String query) {
        if (query == null || query.isEmpty()) return null;
        Collection<P> online = platform.onlinePlayers(source);
        for (P p : online) {
            if (query.equalsIgnoreCase(platform.name(p))) return p;
        }
        List<P> ranked = PlayerNameSearch.rankedMatches(online, query,
                p -> true, platform::id, platform::name, platform::name);
        return ranked.isEmpty() ? null : ranked.get(0);
    }

    private static <S, P> ResolvedAccount<P> resolveAccount(NativePlatform<S, P> platform, S source, String query) {
        P online = findOnline(platform, source, query);
        if (online != null) {
            return new ResolvedAccount<P>(platform.id(online), platform.name(online), online);
        }
        NativeEconomy eco = new NativeEconomy(platform.dataDirectory(source));
        UUID known = eco.findKnownId(query);
        if (known != null) {
            return new ResolvedAccount<P>(known, eco.nameOf(known), null);
        }
        say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
        return null;
    }

    private static <S> void registerAliases(CommandDispatcher<S> dispatcher, LiteralArgumentBuilder<S> root,
                                            String... labels) {
        NativeCommandTree.register(dispatcher, root, labels);
    }
}
