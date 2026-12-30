package codes.castled.allium.brigadier;

import codes.castled.allium.item.spec.GiveItemPolicy;
import codes.castled.allium.item.spec.GiveSpec;
import codes.castled.allium.item.spec.ItemAliases;
import codes.castled.allium.portable.NativePermissions;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/** Native /i and /allium:give. Keep the vanilla give and item roots available for actual delivery. */
public final class NativeGiveCommands<S, P> {
    private final NativePlatform<S, P> platform;
    private final NativeGiveDatabase database;

    private NativeGiveCommands(NativePlatform<S, P> platform) {
        this.platform = platform;
        this.database = new NativeGiveDatabase(platform.config(null), platform.itemIds());
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        var commands = new NativeGiveCommands<>(platform);
        var permission = platform.operatorDefault(source -> platform.config(source).raw().getBoolean("modules.items", true)
                && NativeHelpCommands.permitted(platform, source, "allium.give"));
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:i").requires(permission)
                .then(commands.items(false)), "i", "allium:item");
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:give").requires(permission)
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers).then(commands.items(true))), "allium:give");
    }

    private RequiredArgumentBuilder<S, String> items(boolean namedTarget) {
        return RequiredArgumentBuilder.<S, String>argument("items", StringArgumentType.greedyString())
                .suggests((ctx, builder) -> {
                    String typed = builder.getRemaining();
                    if (typed.contains(" ")) {
                        var tail = builder.createOffset(builder.getStart() + typed.lastIndexOf(' ') + 1);
                        if ("-e".startsWith(tail.getRemaining())) tail.suggest("-e");
                        return tail.buildFuture();
                    }
                    var tail = builder.createOffset(builder.getStart() + typed.lastIndexOf(',') + 1);
                    String prefix = tail.getRemaining().toLowerCase(Locale.ROOT);
                    try {
                        int count = 0;
                        for (String name : database.current().names().tailSet(prefix, true)) {
                            if (!name.startsWith(prefix) || count++ == 64) break;
                            tail.suggest(name);
                        }
                    } catch (IllegalArgumentException invalid) {
                        // The command reports configuration failures.
                    }
                    return tail.buildFuture();
                }).executes(ctx -> {
                    S source = ctx.getSource();
                    P target = namedTarget
                            ? NativeCommands.resolvePlayer(platform, source, StringArgumentType.getString(ctx, "player"))
                            : NativeCommands.requirePlayer(platform, source);
                    if (target == null) return 0;
                    try {
                        var catalog = database.current();
                        GiveSpec spec = catalog.parser().parse(StringArgumentType.getString(ctx, "items"));
                        return give(source, target, catalog, spec);
                    } catch (IllegalArgumentException invalid) {
                        say(platform, source, "item.give.invalid", "{prefix} &cInvalid item spec: {reason}",
                                "{reason}", invalid.getMessage());
                        return 0;
                    }
                });
    }

    private int give(S source, P target, NativeGiveDatabase.Catalog catalog, GiveSpec spec) {
        var items = catalog.aliases().expand(spec);
        if (!allowed(source, items, catalog.policy())) return 0;
        String overflow = spec.overflow().orElse(catalog.overflow()).toLowerCase(Locale.ROOT);
        if (!Set.of("drop", "refuse", "partial").contains(overflow)) {
            throw new IllegalArgumentException("--overflow must be drop, refuse or partial");
        }
        // Vanilla drops excess items. For stricter policies, reserve whole empty slots as kits do.
        int free = overflow.equals("drop") ? Integer.MAX_VALUE : platform.freeSlots(target);
        Set<String> empty = spec.equip() ? new HashSet<>(platform.emptyArmorSlots(target)) : new HashSet<>();
        List<String> commands = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        int requested = 0;
        int given = 0;
        String who = StringArgumentType.escapeIfRequired(platform.name(target));
        for (var item : items) {
            String id = item.reference().key().asString();
            Integer stack = platform.maxStackSize(source, id);
            if (stack == null || stack < 1 || id.equals("minecraft:air")) {
                throw new IllegalArgumentException("unknown item " + id);
            }
            var delivery = NativeKitCommands.delivery(item.reference(), item.tokens(), stack);
            names.add(delivery.displayName);
            int amount = delivery.amount;
            requested += amount;
            String slot = armorSlot(id);
            if (slot != null && empty.remove(slot)) {
                commands.add(command(source, "item replace entity " + who + " armor." + slot + " with ", delivery, 1));
                amount--;
                given++;
            }
            if (amount == 0) continue;
            int fits = (int) Math.min(amount, (long) free * stack);
            if (fits < amount && overflow.equals("refuse")) {
                say(platform, source, "item.give.refused", "{prefix} &c{player}'s inventory cannot hold &f{amount}x {item}&c, so nothing was given.",
                        "{player}", platform.name(target), "{amount}", Integer.toString(delivery.amount), "{item}", delivery.displayName);
                return 0;
            }
            free -= (fits + stack - 1) / stack;
            given += fits;
            // Vanilla /give accepts up to 100 stacks per invocation.
            while (fits > 0) {
                int count = Math.min(fits, 100 * stack);
                commands.add(command(source, "give " + who + " ", delivery, count));
                fits -= count;
            }
        }
        String namesText = String.join(", ", names);
        // Resolve and parse every command before touching the first inventory or equipment slot.
        for (String command : commands) {
            try {
                Integer result = platform.runAsServer(source, command);
                if (result == null || result <= 0) throw new IllegalArgumentException("delivery refused by the game");
            } catch (IllegalArgumentException refused) {
                say(platform, source, "item.give.failed", "{prefix} &cCould not give {item}: {reason}",
                        "{item}", namesText, "{reason}", refused.getMessage());
                return 0;
            }
        }
        String[] values = {"{item}", namesText, "{amount}", String.valueOf(requested), "{given}", String.valueOf(given),
                "{leftover}", String.valueOf(requested - given), "{player}", platform.name(target)};
        if (given < requested) {
            say(platform, source, "item.give.partial", "{prefix} &eGave &f{given}&e of &f{amount}x {item} &eto &f{player}&e.", values);
        } else {
            say(platform, source, "item.give.delivered", "{prefix} &aGave &f{amount} {item} &ato &f{player}&a.", values);
            if (target != platform.playerOrNull(source)) {
                tell(platform, source, target, "item.give.received", "{prefix} &aYou received &f{amount} {item}&a.", values);
            }
        }
        return given > 0 ? 1 : 0;
    }

    private boolean allowed(S source, List<ItemAliases.ResolvedItem> items, GiveItemPolicy policy) {
        P sender = platform.playerOrNull(source);
        if (sender == null || policy.isDefaultPermissive()) return true;
        var uuid = platform.id(sender);
        boolean bypass = NativePermissions.hasExplicit(uuid, GiveItemPolicy.PERMISSION_BYPASS, false);
        for (var item : items) {
            var key = item.reference().key();
            var result = policy.evaluate(key, bypass, node -> NativePermissions.hasExplicit(uuid, node,
                    node.equals("allium.give.item.*") && platform.isGamemaster(source)));
            if (!result.allowed()) {
                say(platform, source, "item.give.policy-denied", "{prefix} &cGiving {item} is blocked by item policy: {reason}",
                        "{item}", key.asString(), "{reason}", result.reason());
                return false;
            }
        }
        return true;
    }

    private String command(S source, String prefix, NativeKitCommands.Delivery delivery, int amount) {
        for (String form : delivery.forms) {
            String command = prefix + form + " " + amount;
            if (Boolean.TRUE.equals(platform.canRun(source, command))) return command;
        }
        throw new IllegalArgumentException("this game cannot read " + delivery.forms.get(0));
    }

    private static String armorSlot(String id) {
        if (id.endsWith("_helmet") || id.endsWith("_head") || id.endsWith("_skull") || id.equals("minecraft:carved_pumpkin")) return "head";
        if (id.endsWith("_chestplate") || id.equals("minecraft:elytra")) return "chest";
        if (id.endsWith("_leggings")) return "legs";
        if (id.endsWith("_boots")) return "feet";
        return null;
    }
}
