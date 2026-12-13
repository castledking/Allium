package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeMods;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeUsageTable;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * {@code /help} on Fabric and NeoForge, as on Paper: a paged list of the commands the sender may
 * use (what {@code hide.yml} hides is left out), {@code /help <command>} with every usable form,
 * {@code /help <plugin>} and {@code /help plugin:<name>} for staff, a search across names and
 * descriptions, and "did you mean" suggestions. Allium replaces the vanilla {@code /help}.
 */
final class NativeHelpCommands {
    static final String PERM_HELP = "allium.help";
    static final String PERM_PLUGINS = "allium.help.plugins";
    static final String PERM_INFO = "allium.help.info";
    static final String ALLIUM = "Allium";
    private static final int PAGE_SIZE = 8;
    private static final int MAX_RELATED = 6;
    private static final int MAX_SUGGESTIONS = 5;

    /** One command as {@code /help} lists it. */
    static final class Entry<S> {
        final String path;
        final String owner;
        final String ownerId;
        final String description;
        final CommandNode<S> node;
        final NativeUsageTable.Family family;

        Entry(String path, String owner, String description, CommandNode<S> node, NativeUsageTable.Family family) {
            this(path, owner, owner, description, node, family);
        }

        Entry(String path, String owner, String ownerId, String description, CommandNode<S> node, NativeUsageTable.Family family) {
            this.path = path;
            this.owner = owner;
            this.ownerId = ownerId;
            this.description = description;
            this.node = node;
            this.family = family;
        }
    }

    private NativeHelpCommands() {}

    static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, NativeCommandTree<S> tree) {
        SuggestionProvider<S> topics = (ctx, builder) -> {
            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
            Set<String> values = new HashSet<String>();
            for (Entry<S> entry : entries(tree, platform, ctx.getSource())) {
                values.add(entry.path);
                if (canSeePlugins(platform, ctx.getSource())) values.add(entry.owner);
            }
            List<String> sorted = new ArrayList<String>(values);
            Collections.sort(sorted, String.CASE_INSENSITIVE_ORDER);
            for (String value : sorted) if (value.toLowerCase(Locale.ROOT).startsWith(typed)) builder.suggest(value);
            return builder.buildFuture();
        };
        CommandNode<S> vanilla = dispatcher.getRoot().getChild("help");
        CommandNode<S> registered = NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:help")
                .executes(ctx -> run(platform, tree, ctx.getSource(), ""))
                .then(RequiredArgumentBuilder.<S, String>argument("command", StringArgumentType.greedyString())
                        .suggests(topics)
                        .executes(ctx -> run(platform, tree, ctx.getSource(), StringArgumentType.getString(ctx, "command")))), "help");
        if (vanilla != null && registered != null) {
            // Brigadier merges matching nodes in place. Keep the original executors for a live disable.
            NativeCommandPolicy.Family family = tree.policy.register("help");
            CommandNode<S> argument = vanilla.getChild("command");
            dispatcher.register(LiteralArgumentBuilder.<S>literal("help")
                    .executes(family.override(vanilla.getCommand(), registered.getCommand()))
                    .then(RequiredArgumentBuilder.<S, String>argument("command", StringArgumentType.greedyString())
                            .executes(family.override(argument == null ? null : argument.getCommand(),
                                    registered.getChild("command").getCommand()))));
            tree.claim("help", "help");
        }
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:mods")
                .requires(platform.operatorPermission("allium.mods"))
                .executes(ctx -> showMods(platform, ctx.getSource(), 1))
                .then(RequiredArgumentBuilder.<S, Integer>argument("page", IntegerArgumentType.integer(1))
                        .executes(ctx -> showMods(platform, ctx.getSource(), IntegerArgumentType.getInteger(ctx, "page")))), "mods");
    }

    private static <S, P> int showMods(NativePlatform<S, P> platform, S source, int requested) {
        List<NativeMods.Mod> mods = NativeMods.loaded().installed();
        int pages = Math.max(1, (mods.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.min(requested, pages);
        NativeMessages.say(platform, source, "help.mods-header", "{prefix} &fInstalled mods &7({count})",
                "{count}", Integer.toString(mods.size()));
        for (NativeMods.Mod mod : mods.subList((page - 1) * PAGE_SIZE, Math.min(page * PAGE_SIZE, mods.size()))) {
            NativeMessages.say(platform, source, "help.mods-entry", "&e{mod} &7({id}) &f{version}",
                    "{mod}", mod.name, "{id}", mod.id, "{version}", mod.version);
        }
        if (pages > 1) footer(platform, source, page, pages, "/mods ");
        return 1;
    }

    /** {@code /allium help [page]}: Allium's own commands. */
    static <S, P> int alliumPage(NativePlatform<S, P> platform, NativeCommandTree<S> tree, S source, int page) {
        List<Entry<S>> own = new ArrayList<Entry<S>>();
        for (Entry<S> entry : entries(tree, platform, source)) if (ALLIUM.equals(entry.owner)) own.add(entry);
        renderPluginMenu(platform, source, ALLIUM, own, page, "/allium help ");
        return 1;
    }

    static <S, P> int run(NativePlatform<S, P> platform, NativeCommandTree<S> tree, S source, String input) {
        P player = platform.playerOrNull(source);
        if (player != null && !NativePermissions.has(platform.id(player), PERM_HELP, true)) {
            NativeMessages.say(platform, source, "no-permission", "{prefix} &cYou don't have permission to use &f/{cmd}&c.",
                    "{cmd}", "help");
            return 0;
        }
        String[] args = input.trim().isEmpty() ? new String[0] : input.trim().split("\\s+");
        int page = 1;
        boolean explicitPage = false;
        String query = "";
        if (args.length == 1) {
            if (isPage(args[0])) {
                page = parsePage(args[0]);
                explicitPage = true;
            } else {
                query = args[0];
            }
        } else if (args.length >= 2) {
            if (args.length == 2 && isPage(args[0])) {
                page = parsePage(args[0]);
                explicitPage = true;
                query = args[1];
            } else if (isPage(args[args.length - 1])) {
                page = parsePage(args[args.length - 1]);
                explicitPage = true;
                query = join(args, args.length - 1);
            } else {
                query = join(args, args.length);
            }
        }

        boolean canSeePlugins = canSeePlugins(platform, source);
        boolean canSeeInfo = permitted(platform, source, PERM_INFO);
        List<Entry<S>> all = entries(tree, platform, source);
        if (query.isEmpty()) {
            renderMainMenu(platform, source, all, page, canSeePlugins);
            return 1;
        }
        if (query.regionMatches(true, 0, "plugin:", 0, 7)) {
            String plugin = query.substring(7).trim();
            List<Entry<S>> commands = byOwner(all, plugin);
            if (canSeePlugins && !commands.isEmpty()) {
                String owner = commands.get(0).owner;
                renderPluginMenu(platform, source, owner, commands, page, "/help plugin:" + owner + " ");
            } else {
                renderUnknown(platform, source, plugin.isEmpty() ? query : plugin, all, canSeePlugins);
            }
            return 1;
        }
        boolean forced = query.startsWith("/");
        String clean = forced ? query.substring(1).trim() : query;
        if (clean.isEmpty()) {
            renderMainMenu(platform, source, all, page, canSeePlugins);
            return 1;
        }
        Entry<S> exact = exact(tree, all, clean);
        if (canSeePlugins && !forced) {
            List<Entry<S>> commands = byOwner(all, clean);
            if (!commands.isEmpty() && (exact == null || explicitPage || commands.size() > 1)) {
                String owner = commands.get(0).owner;
                renderPluginMenu(platform, source, owner, commands, page, "/help plugin:" + owner + " ");
                return 1;
            }
        }
        if (exact != null && !explicitPage) {
            List<Entry<S>> related = new ArrayList<Entry<S>>();
            if (!forced && !canSeeInfo) {
                for (Entry<S> match : search(all, clean)) {
                    if (match != exact && related.size() < MAX_RELATED) related.add(match);
                }
            }
            renderCommand(platform, source, exact, canSeeInfo, clean, related);
            return 1;
        }
        List<Entry<S>> matches = search(all, clean);
        if (!matches.isEmpty()) {
            renderSearch(platform, source, clean, matches, page);
            return 1;
        }
        renderUnknown(platform, source, clean, all, canSeePlugins);
        return 1;
    }

    /**
     * The commands {@code source} may use, one entry per command: an Allium command under its first
     * plain label, other commands under each usable root label. Mirrored namespaced labels are skipped.
     */
    static <S, P> List<Entry<S>> entries(NativeCommandTree<S> tree, NativePlatform<S, P> platform, S source) {
        CommandDispatcher<S> live = tree.dispatcher();
        if (live == null) return new ArrayList<Entry<S>>();
        Collection<CommandNode<S>> roots = live.getRoot().getChildren();
        Map<String, String> namespaces = new HashMap<String, String>();
        for (CommandNode<S> root : roots) {
            String name = root.getName();
            int colon = name.indexOf(':');
            if (colon > 0 && tree.canonicalOf(name) == null) {
                String plain = name.substring(colon + 1).toLowerCase(Locale.ROOT);
                if (!namespaces.containsKey(plain)) namespaces.put(plain, name.substring(0, colon));
            }
        }
        NativeUsageTable table = NativeUsageTable.bundled();
        NativeMods mods = NativeMods.loaded();
        NativeConfig config = platform.config(source);
        String noDescription = config.format("help.no-description", "&7No description");
        TreeMap<String, Entry<S>> out = new TreeMap<String, Entry<S>>(String.CASE_INSENSITIVE_ORDER);
        Set<String> listed = new HashSet<String>();
        for (CommandNode<S> root : roots) {
            if (!(root instanceof LiteralCommandNode)) continue;
            String label = root.getName();
            if (!root.canUse(source)) continue;
            int colon = label.indexOf(':');
            String canonical = tree.canonicalOf(label);
            if (canonical != null) {
                if (colon >= 0) continue;
                if (!listed.add(canonical)) continue;
                NativeUsageTable.Family family = table.family(canonical);
                if (family == null) family = table.family(label);
                String description = family == null || family.description.isEmpty()
                        ? ("mods".equals(canonical) ? config.format("help.mods-description", "Lists the mods loaded on the server") : noDescription)
                        : family.description;
                out.put(label, new Entry<S>(label, ALLIUM, description, root, family));
            } else {
                String ownerId = colon >= 0 ? label.substring(0, colon) : registeredOwner(mods, root, source);
                if (ownerId.isEmpty()) ownerId = namespaces.getOrDefault(label.toLowerCase(Locale.ROOT), "minecraft");
                if (colon >= 0) {
                    CommandNode<S> plain = live.getRoot().getChild(label.substring(colon + 1));
                    if (plain != null && plain.canUse(source) && (ownerId.equals(registeredOwner(mods, plain, source))
                            || plain.getRedirect() == root || root.getRedirect() == plain)) continue;
                }
                NativeMods.Mod mod = mods.byId(ownerId);
                String owner = mod == null ? capitalize(ownerId) : mod.name;
                out.put(label, new Entry<S>(label, owner, ownerId, noDescription, root, null));
            }
        }
        return new ArrayList<Entry<S>>(out.values());
    }

    private static <S> String registeredOwner(NativeMods mods, CommandNode<S> root, S source) {
        if (root.getCommand() != null) {
            String id = mods.ownerOf(NativeCommandSpy.implementation(root.getCommand()));
            if (!id.isEmpty() && !"allium".equals(id)) return id;
        }
        CommandNode<S> redirect = root.getRedirect();
        if (redirect != null && redirect.getCommand() != null) {
            String id = mods.ownerOf(NativeCommandSpy.implementation(redirect.getCommand()));
            if (!id.isEmpty()) return id;
        }
        for (CommandNode<S> child : root.getChildren()) {
            if (!child.canUse(source)) continue;
            String id = registeredOwner(mods, child, source);
            if (!id.isEmpty()) return id;
        }
        return "";
    }

    // -- Rendering, as on Paper --

    private static <S, P> void renderMainMenu(NativePlatform<S, P> platform, S source, List<Entry<S>> entries,
                                              int requested, boolean canSeePlugins) {
        NativeConfig config = platform.config(source);
        List<Object> rows = new ArrayList<Object>();
        if (canSeePlugins) {
            TreeMap<String, String> owners = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
            for (Entry<S> entry : entries) owners.put(entry.owner, entry.owner);
            rows.addAll(owners.values());
        }
        rows.addAll(entries);
        int pages = Math.max(1, (rows.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(1, Math.min(requested, pages));
        border(platform, source);
        NativeMessages.line(platform, source, config.format("help.header", "&6&lHelp Menu &8─ &ePage {page}/{pages}",
                "{page}", Integer.toString(page), "{pages}", Integer.toString(pages)));
        NativeMessages.line(platform, source, config.format("help.subtitle", "&7Commands you have access to:"));
        blank(platform, source);
        if (rows.isEmpty()) {
            NativeMessages.line(platform, source, config.format("help.empty", "&7No commands available."));
        } else {
            for (Object row : rows.subList((page - 1) * PAGE_SIZE, Math.min(page * PAGE_SIZE, rows.size()))) {
                if (row instanceof String) pluginRow(platform, source, (String) row);
                else commandRow(platform, source, castEntry(row));
            }
        }
        blank(platform, source);
        footer(platform, source, page, pages, "/help ");
        border(platform, source);
    }

    private static <S, P> void renderPluginMenu(NativePlatform<S, P> platform, S source, String owner,
                                                List<Entry<S>> entries, int requested, String pageCommand) {
        NativeConfig config = platform.config(source);
        int pages = Math.max(1, (entries.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(1, Math.min(requested, pages));
        border(platform, source);
        NativeMessages.line(platform, source, config.format("help.plugin-header", "&6&lHelp Menu &8─ &e{plugin}",
                "{plugin}", owner));
        NativeMessages.line(platform, source, config.format("help.plugin-subtitle",
                "&7Commands from &c[Plugin] &e{plugin}&7:", "{plugin}", owner));
        blank(platform, source);
        if (entries.isEmpty()) {
            NativeMessages.line(platform, source, config.format("help.empty", "&7No commands available."));
        }
        for (Entry<S> entry : entries.subList(Math.min((page - 1) * PAGE_SIZE, entries.size()),
                Math.min(page * PAGE_SIZE, entries.size()))) {
            commandRow(platform, source, entry);
        }
        blank(platform, source);
        footer(platform, source, page, pages, pageCommand);
        border(platform, source);
    }

    private static <S, P> void renderCommand(NativePlatform<S, P> platform, S source, Entry<S> entry, boolean canSeeInfo,
                                             String query, List<Entry<S>> related) {
        NativeConfig config = platform.config(source);
        border(platform, source);
        NativeMessages.line(platform, source, config.format("help.command-header", "&6&lCommand Help &8─ &e/{command}",
                "{command}", entry.path));
        blank(platform, source);
        if (canSeeInfo) {
            NativeMessages.line(platform, source, config.format("help.command-plugin", "&6Plugin: &f{plugin}",
                    "{plugin}", entry.owner));
        }
        NativeMessages.line(platform, source, config.format("help.command-description", "&6Description: &f{description}",
                "{description}", entry.description));
        NativeUsageCards.sendForms(platform, source, entry.path, entry.family,
                NativeUsageCards.forms(entry.node, source, Collections.<String>emptyList()));
        if (!related.isEmpty()) {
            blank(platform, source);
            NativeMessages.line(platform, source, config.format("help.related-header",
                    "&7Commands matching &e\"{query}\"&7:", "{query}", query));
            for (Entry<S> item : related) commandRow(platform, source, item);
        }
        border(platform, source);
    }

    private static <S, P> void renderSearch(NativePlatform<S, P> platform, S source, String query,
                                            List<Entry<S>> matches, int requested) {
        NativeConfig config = platform.config(source);
        int pages = Math.max(1, (matches.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(1, Math.min(requested, pages));
        border(platform, source);
        NativeMessages.line(platform, source, config.format("help.search-header",
                "&6&lHelp Menu &8─ &eCommands matching &f\"{query}\"", "{query}", query));
        blank(platform, source);
        for (Entry<S> entry : matches.subList((page - 1) * PAGE_SIZE, Math.min(page * PAGE_SIZE, matches.size()))) {
            commandRow(platform, source, entry);
        }
        blank(platform, source);
        footer(platform, source, page, pages, "/help " + query + " ");
        border(platform, source);
    }

    private static <S, P> void renderUnknown(NativePlatform<S, P> platform, S source, String query,
                                             List<Entry<S>> entries, boolean canSeePlugins) {
        NativeConfig config = platform.config(source);
        border(platform, source);
        NativeMessages.line(platform, source, config.format("help.unknown-header", "&6&lHelp Menu &8─ &eHelp for &6{query}",
                "{query}", query));
        blank(platform, source);
        NativeMessages.line(platform, source, canSeePlugins
                ? config.format("help.unknown-plugin", "&cUnknown command or plugin: &e{query}", "{query}", query)
                : config.format("help.unknown", "&cUnknown command: &e{query}", "{query}", query));
        List<String> paths = new ArrayList<String>();
        for (Entry<S> entry : entries) paths.add(entry.path);
        List<String> closest = suggest(query, paths, MAX_SUGGESTIONS);
        if (!closest.isEmpty()) {
            NativeMessages.line(platform, source, config.format("help.did-you-mean", "&7Did you mean one of these?"));
            for (String candidate : closest) {
                NativeMessages.line(platform, source, NativeText.running(
                        config.format("help.suggestion", "&7─ &e/{command}", "{command}", candidate),
                        "/help /" + candidate, "§7Click to view help for §e/" + candidate));
            }
        }
        border(platform, source);
    }

    private static <S, P> void pluginRow(NativePlatform<S, P> platform, S source, String owner) {
        String text = platform.config(source).format("help.mod-entry", "&c▪ [Mod] &e{mod}", "{mod}", owner);
        NativeMessages.line(platform, source, NativeText.running(text, "/help plugin:" + owner,
                "§7Click to view commands for §e" + owner));
    }

    private static <S, P> void commandRow(NativePlatform<S, P> platform, S source, Entry<S> entry) {
        String text = platform.config(source).format("help.entry", "&6▪ &e/{command} &7─ &f{description}",
                "{command}", entry.path, "{description}", entry.description);
        List<String> forms = NativeUsageCards.forms(entry.node, source, Collections.<String>emptyList());
        String usage = "/" + entry.path + (forms.isEmpty() || forms.get(0).isEmpty() ? "" : " " + forms.get(0));
        String hover = "§6Usage: §f" + usage + "\n§6Description: §f" + entry.description
                + "\n§7Click for command help";
        NativeMessages.line(platform, source, NativeText.running(text, "/help /" + entry.path, hover));
    }

    /** {@code « Previous  Page 1/3  Next »}, the arrows running {@code command + page}. */
    static <S, P> void footer(NativePlatform<S, P> platform, S source, int page, int pages, String command) {
        NativeConfig config = platform.config(source);
        NativeText line = new NativeText();
        if (page > 1) {
            line.append(config.format("help.previous", "&6« Previous"), command + (page - 1), true,
                    "§7Go to page §e" + (page - 1));
        } else {
            line.append(config.format("help.previous-disabled", "&8« Previous"));
        }
        line.append(" ").append(config.format("help.page", "&7Page &f{page}/{pages}", "{page}", Integer.toString(page),
                "{pages}", Integer.toString(pages))).append(" ");
        if (page < pages) {
            line.append(config.format("help.next", "&6Next »"), command + (page + 1), true,
                    "§7Go to page §e" + (page + 1));
        } else {
            line.append(config.format("help.next-disabled", "&8Next »"));
        }
        NativeMessages.line(platform, source, line);
    }

    private static <S, P> void border(NativePlatform<S, P> platform, S source) {
        NativeMessages.line(platform, source, platform.config(source).format("help.border",
                "&8&m────────────────"
                        + "────────────────"));
    }

    private static <S, P> void blank(NativePlatform<S, P> platform, S source) {
        NativeMessages.line(platform, source, "");
    }

    // -- Lookups --

    private static <S> Entry<S> exact(NativeCommandTree<S> tree, List<Entry<S>> entries, String query) {
        String wanted = query.toLowerCase(Locale.ROOT);
        String canonical = tree.canonicalOf(wanted);
        for (Entry<S> entry : entries) {
            if (entry.path.equalsIgnoreCase(wanted)) return entry;
        }
        if (canonical != null) {
            // An alias of an Allium command listed under another label (/help tpask finds /tpa).
            for (Entry<S> entry : entries) {
                if (canonical.equals(tree.canonicalOf(entry.path))) return entry;
            }
        }
        return null;
    }

    private static <S> List<Entry<S>> byOwner(List<Entry<S>> entries, String owner) {
        List<Entry<S>> out = new ArrayList<Entry<S>>();
        for (Entry<S> entry : entries) {
            if (entry.owner.equalsIgnoreCase(owner) || entry.ownerId.equalsIgnoreCase(owner)) out.add(entry);
        }
        return out;
    }

    /** Name matches first (exact, prefix, substring), then description matches. */
    static <S> List<Entry<S>> search(List<Entry<S>> entries, String query) {
        final String needle = query.toLowerCase(Locale.ROOT);
        final Map<Entry<S>, Integer> rank = new HashMap<Entry<S>, Integer>();
        List<Entry<S>> out = new ArrayList<Entry<S>>();
        for (Entry<S> entry : entries) {
            String path = entry.path.toLowerCase(Locale.ROOT);
            int score = path.equals(needle) ? 0 : path.startsWith(needle) ? 1 : path.contains(needle) ? 2
                    : entry.description.toLowerCase(Locale.ROOT).contains(needle) ? 3 : -1;
            if (score < 0) continue;
            rank.put(entry, score);
            out.add(entry);
        }
        Collections.sort(out, new Comparator<Entry<S>>() {
            @Override
            public int compare(Entry<S> a, Entry<S> b) {
                int byRank = Integer.compare(rank.get(a), rank.get(b));
                return byRank != 0 ? byRank : String.CASE_INSENSITIVE_ORDER.compare(a.path, b.path);
            }
        });
        return out;
    }

    /** Close spellings (Levenshtein distance up to 2, or 3 for six letters or more), closest first. */
    static List<String> suggest(String input, Collection<String> candidates, int limit) {
        String needle = input.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<String>();
        if (needle.isEmpty() || needle.length() > 64) return out;
        final int max = needle.length() >= 6 ? 3 : 2;
        final Map<String, Integer> scores = new HashMap<String, Integer>();
        for (String candidate : candidates) {
            if (candidate == null || candidate.isEmpty() || candidate.contains(" ")) continue;
            String lower = candidate.toLowerCase(Locale.ROOT);
            if (lower.equals(needle) || Math.abs(lower.length() - needle.length()) > max) continue;
            int distance = levenshtein(needle, lower);
            if (distance <= max && !scores.containsKey(candidate)) {
                scores.put(candidate, distance);
                out.add(candidate);
            }
        }
        Collections.sort(out, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                int byScore = Integer.compare(scores.get(a), scores.get(b));
                return byScore != 0 ? byScore : String.CASE_INSENSITIVE_ORDER.compare(a, b);
            }
        });
        return out.size() > limit ? new ArrayList<String>(out.subList(0, limit)) : out;
    }

    private static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j < prev.length; j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int[] next = new int[prev.length];
            next[0] = i;
            for (int j = 1; j < next.length; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                next[j] = Math.min(Math.min(next[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            prev = next;
        }
        return prev[b.length()];
    }

    private static <S, P> boolean canSeePlugins(NativePlatform<S, P> platform, S source) {
        return permitted(platform, source, PERM_PLUGINS);
    }

    /** A staff permission: LuckPerms decides when it sets it, otherwise the vanilla operator level. */
    static <S, P> boolean permitted(NativePlatform<S, P> platform, S source, String permission) {
        P player = platform.playerOrNull(source);
        if (player == null) return true;
        return NativePermissions.has(platform.id(player), permission, platform.isGamemaster(source));
    }

    private static boolean isPage(String token) {
        return token.matches("[0-9]{1,9}");
    }

    private static int parsePage(String token) {
        try {
            return Math.max(1, Integer.parseInt(token));
        } catch (NumberFormatException overflow) {
            return Integer.MAX_VALUE;
        }
    }

    private static String join(String[] parts, int end) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < end; i++) {
            if (i > 0) out.append(' ');
            out.append(parts[i]);
        }
        return out.toString();
    }

    private static String capitalize(String name) {
        return name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    @SuppressWarnings("unchecked")
    private static <S> Entry<S> castEntry(Object row) {
        return (Entry<S>) row;
    }
}
