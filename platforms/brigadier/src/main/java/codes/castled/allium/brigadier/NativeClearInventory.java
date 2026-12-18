package codes.castled.allium.brigadier;

import codes.castled.allium.essentials.InventoryClearFilter;
import codes.castled.allium.portable.SilentActions;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static codes.castled.allium.brigadier.NativeMessages.notifyTarget;
import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /clearinventory [player|*] [item[,item...]] [maxCount] [-omha] [-<item>[,<item>...]] [-s]}, as on Paper: clears all or only
 * some items, up to a count, for yourself, a player or ({@code allium.clearinventory.all}) everyone
 * online, after the confirmation {@link NativeClearConfirmation} asks for. {@code /ci <item> [maxCount]}
 * clears your own. {@code **} (offline players) stays a Paper feature. Exclusion flags
 * ({@code allium.clearinventory.exclude}) spare inventory slots ({@code o} offhand, {@code m} main hand,
 * {@code h} hotbar, {@code a} armor) or named materials from that clear.
 */
final class NativeClearInventory {
    static final String ALL_PERMISSION = "allium.clearinventory.all";
    static final String EXCLUDE_PERMISSION = "allium.clearinventory.exclude";
    static final String USAGE = "/clearinventory [player|*] [item] [maxCount] [-<exclusions>]";

    private NativeClearInventory() {}

    static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:clearinventory")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> run(platform, ctx.getSource(), null, ""))
                // One greedy argument: Brigadier's words cannot hold "*" or "minecraft:dirt".
                .then(RequiredArgumentBuilder.<S, String>argument("arguments", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
                            int space = typed.lastIndexOf(' ');
                            String word = typed.substring(space + 1);
                            com.mojang.brigadier.suggestion.SuggestionsBuilder at = builder.createOffset(builder.getStart() + space + 1);
                            if (word.startsWith("-") && word.length() > 1) {
                                if (NativeHelpCommands.permitted(platform, ctx.getSource(), EXCLUDE_PERMISSION)) {
                                    for (String literal : new String[]{"-omha", "-o", "-m", "-h", "-a"}) {
                                        if (literal.startsWith(word)) at.suggest(literal);
                                    }
                                    String body = word.substring(1);
                                    for (String id : platform.itemIds()) {
                                        String path = id.startsWith("minecraft:") ? id.substring(10) : id;
                                        if (path.startsWith(body)) at.suggest("-" + path);
                                    }
                                }
                                return at.buildFuture();
                            }
                            if (space < 0) {
                                if (NativeHelpCommands.permitted(platform, ctx.getSource(), ALL_PERMISSION) && "*".startsWith(word)) at.suggest("*");
                                for (P player : platform.onlinePlayers(ctx.getSource())) {
                                    if (platform.name(player).toLowerCase(Locale.ROOT).startsWith(word)) at.suggest(platform.name(player));
                                }
                            }
                            if (typed.split(" ", -1).length <= 2) {
                                for (String id : platform.itemIds()) {
                                    String path = id.startsWith("minecraft:") ? id.substring(10) : id;
                                    if (path.startsWith(word)) at.suggest(path);
                                }
                            }
                            return at.buildFuture();
                        })
                        .executes(ctx -> {
                            String all = StringArgumentType.getString(ctx, "arguments").trim();
                            int space = all.indexOf(' ');
                            return run(platform, ctx.getSource(), space < 0 ? all : all.substring(0, space),
                                    space < 0 ? "" : all.substring(space + 1));
                        }));
        NativeCommandTree.register(dispatcher, root, "clearinventory", "ci", "clean", "clearinvent");
    }

    static <S, P> int run(NativePlatform<S, P> platform, S source, String target, String rest) {
        List<String> words = new ArrayList<String>();
        for (String word : rest.trim().split("\\s+")) if (!word.isEmpty()) words.add(word);
        boolean silent = !words.isEmpty() && words.get(words.size() - 1).equals(SilentActions.FLAG);
        if (silent) {
            words.remove(words.size() - 1);
            if (!NativeHelpCommands.permitted(platform, source, SilentActions.PERMISSION)) {
                say(platform, source, "core.silent.no-permission", "{prefix} &cYou don't have permission to use &f-s&c.");
                return 0;
            }
        }
        // Exclusion flags may appear anywhere (including as the first word, for a self clear).
        List<String> allTokens = new ArrayList<String>();
        if (target != null && !target.isEmpty()) allTokens.add(target);
        allTokens.addAll(words);
        List<String> positional = new ArrayList<String>();
        List<String> excludedMaterialTokens = new ArrayList<String>();
        int excludedSlots = 0;
        for (String token : allTokens) {
            if (!InventoryClearFilter.isExclusionToken(token)) {
                positional.add(token);
                continue;
            }
            if (!NativeHelpCommands.permitted(platform, source, EXCLUDE_PERMISSION)) {
                say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
                return 0;
            }
            if (InventoryClearFilter.isSlotExclusionToken(token)) {
                excludedSlots |= InventoryClearFilter.slotExclusionMask(token);
            } else {
                for (String part : token.substring(1).split(",", -1)) {
                    if (part.trim().isEmpty()) return usage(platform, source);
                    excludedMaterialTokens.add(part.trim());
                }
            }
        }
        target = positional.isEmpty() ? null : positional.get(0);
        words = positional.size() <= 1 ? new ArrayList<String>() : new ArrayList<String>(positional.subList(1, positional.size()));

        if (words.size() > 2) return usage(platform, source);
        P self = platform.playerOrNull(source);
        String item = null;
        String maxText = null;
        List<P> targets = new ArrayList<P>();
        boolean bulk = "*".equals(target);
        if ("**".equals(target)) {
            say(platform, source, "utility.clear-offline-unavailable", "{prefix} &cOffline playerdata editing is unavailable on this server version.");
            return 0;
        }
        if (target == null) {
            if (self == null) {
                say(platform, source, "error.player-only", "{prefix} &cThis command can only be used by players.");
                return 0;
            }
            targets.add(self);
        } else if (bulk) {
            if (!NativeHelpCommands.permitted(platform, source, ALL_PERMISSION)) {
                say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
                return 0;
            }
            targets.addAll(platform.onlinePlayers(source));
            if (!words.isEmpty()) item = words.get(0);
            if (words.size() > 1) maxText = words.get(1);
        } else {
            P named = NativeCommands.findPlayerSilently(platform, source, target);
            // /ci <item> [maxCount] clears your own, as on Paper, when no player has that name.
            if (named == null && self != null && words.size() <= 1
                    && (words.isEmpty() || InventoryClearFilter.parseMaxCount(words.get(0)) != null)
                    && (InventoryClearFilter.isAllToken(target) || ids(platform, target) != null)) {
                targets.add(self);
                item = target;
                if (!words.isEmpty()) maxText = words.get(0);
            } else {
                P resolved = named != null ? named : NativeCommands.resolvePlayer(platform, source, target);
                if (resolved == null) return 0;
                targets.add(resolved);
                if (!words.isEmpty()) item = words.get(0);
                if (words.size() > 1) maxText = words.get(1);
            }
        }
        int max = InventoryClearFilter.UNLIMITED;
        if (maxText != null) {
            Integer parsed = InventoryClearFilter.parseMaxCount(maxText);
            if (parsed == null) {
                say(platform, source, "error.number-invalid", "{prefix} &c'{input}' is not a valid number.", "{input}", maxText);
                return 0;
            }
            max = parsed;
        }
        boolean everything = item == null || InventoryClearFilter.isAllToken(item);
        final Set<String> ids = everything ? null : ids(platform, item);
        if (!everything && ids == null) {
            say(platform, source, "utility.clear-invalid-material", "{prefix} &cUnknown material &f{material}&c.", "{material}", item);
            return 0;
        }
        final Set<String> excludedIds = excludedMaterialTokens.isEmpty() ? null
                : ids(platform, String.join(",", excludedMaterialTokens));
        if (!excludedMaterialTokens.isEmpty() && excludedIds == null) {
            say(platform, source, "utility.clear-invalid-material", "{prefix} &cUnknown material &f{material}&c.", "{material}", String.join(",", excludedMaterialTokens));
            return 0;
        }
        String exclusionSuffix = "";
        if (excludedSlots != 0) exclusionSuffix += " -" + InventoryClearFilter.slotExclusionLetters(excludedSlots);
        if (excludedIds != null) {
            List<String> sorted = new ArrayList<String>(excludedIds);
            java.util.Collections.sort(sorted);
            exclusionSuffix += " -" + String.join(",", sorted);
        }
        String command = (bulk ? "*" : targets.isEmpty() ? "" : platform.id(targets.get(0)).toString())
                + " " + (everything ? "*" : String.join(",", ids)) + " " + max + exclusionSuffix + (silent ? " -s" : "");
        if (!NativeClearConfirmation.confirmed(platform, source, command)) return 0;
        final int excludedSlotMask = excludedSlots;
        for (P player : targets) {
            final int heldSlot = platform.selectedSlot(player);
            java.util.function.BiPredicate<Integer, String> matches = (slot, id) ->
                    !InventoryClearFilter.isSlotExcluded(excludedSlotMask, slot, heldSlot)
                            && (everything || ids.contains(id))
                            && (excludedIds == null || !excludedIds.contains(id));
            Integer removed = platform.clearItems(player, matches, max);
            String count;
            if (removed != null) {
                count = Integer.toString(removed);
            } else if (everything && max == InventoryClearFilter.UNLIMITED && excludedSlotMask == 0 && excludedIds == null) {
                platform.clearInventory(player);
                count = "all";
            } else {
                say(platform, source, "error.unsupported-version", "{prefix} &cThis feature is not supported on this server version.");
                return 0;
            }
            boolean isSelf = self != null && platform.id(self).equals(platform.id(player));
            if (!isSelf) {
                say(platform, source, "utility.clear-other", "{prefix} &aCleared &f{count} &aitem(s) from &f{player}&a's inventory.",
                        "{count}", count, "{player}", platform.name(player));
            }
            notifyTarget(platform, source, player, isSelf, silent, "utility.clear-self",
                    "{prefix} &aCleared &f{count} &aitem(s) from your inventory.",
                    "{prefix} &f{staff} &acleared &f{count} &aitem(s) from your inventory.", "{count}", count);
        }
        return 1;
    }

    /** The namespaced ids a comma list names, or null when one is not an item this server has. */
    static <S, P> Set<String> ids(NativePlatform<S, P> platform, String list) {
        Collection<String> known = platform.itemIds();
        Set<String> ids = new LinkedHashSet<String>();
        for (String entry : list.split(",")) {
            String trimmed = entry.trim().toLowerCase(Locale.ROOT);
            if (trimmed.isEmpty()) return null;
            String id = trimmed.contains(":") && !trimmed.startsWith("minecraft:") ? trimmed
                    : "minecraft:" + InventoryClearFilter.normalizeMaterialToken(trimmed);
            if (!known.contains(id)) return null;
            ids.add(id);
        }
        return ids.isEmpty() ? null : ids;
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: {usage}", "{usage}", USAGE);
        return 0;
    }
}
