package codes.castled.allium.brigadier;

import codes.castled.allium.portable.ConfigLayout;
import codes.castled.allium.hide.HideAdmin;
import codes.castled.allium.hide.HidePolicyEngine;
import codes.castled.allium.portable.NativeHideConfig;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativeYaml;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * {@code hide.yml} on Fabric and NeoForge. Each command node's requirement is wrapped with the
 * player's hide decision, so one rule governs what they may run, what their command list shows and
 * what completes: a hidden command looks like one that does not exist. Console, command blocks and
 * functions are never filtered.
 *
 * <p>Groups come from LuckPerms ({@code group.<name>}) when it is installed, otherwise every
 * player is in {@code default}. {@code allium.hide.bypass} (operators, without LuckPerms) skips
 * the rules. Rules match the root command and any subcommand words ({@code allium hide});
 * {@code tabcompletes} rules are not separate here, since a player's command list is exactly what
 * they may run.
 */
public final class NativeHide {
    public static final String BYPASS = "allium.hide.bypass";
    public static final String ADMIN = "allium.hide.admin";
    private static final long VIEWER_TTL_MS = 2000L;
    private static final int REFRESH_TICKS = 40;
    private static final Field REQUIREMENT = requirementField();

    private volatile NativeHideConfig config = NativeHideConfig.disabled();
    private volatile boolean loaded;
    private volatile int generation;
    private final Map<UUID, Viewer> viewers = new ConcurrentHashMap<UUID, Viewer>();
    private final Set<UUID> changed = ConcurrentHashMap.newKeySet();
    private volatile boolean resendAll;
    private Object wrappedDispatcher;
    private int wrappedRoots = -1;
    private boolean warnedUnavailable;
    private int ticks;

    /** A player's groups and bypass verdict, re-read every two seconds. */
    static final class Viewer {
        final int generation;
        final Boolean bypass;
        final List<HidePolicyEngine.Group> groups;
        final long at;
        @SuppressWarnings("unchecked")
        final Map<Rule<?>, Boolean>[] memo = new Map[4];

        Viewer(int generation, Boolean bypass, List<HidePolicyEngine.Group> groups, long at) {
            this.generation = generation;
            this.bypass = bypass;
            this.groups = groups;
            this.at = at;
            for (int i = 0; i < memo.length; i++) memo[i] = Collections.synchronizedMap(new IdentityHashMap<Rule<?>, Boolean>());
        }

        boolean sameAccess(Viewer other) {
            return other != null && Objects.equals(bypass, other.bypass) && groups.equals(other.groups);
        }
    }

    /** A wrapped requirement: the node's own requirement, then the hide decision for its paths. */
    static final class Rule<S> implements Predicate<S> {
        final Predicate<S> original;
        final Decider<S> decider;
        final boolean root;
        final String label;
        final String canonical;
        /** Normalized command paths this node is reached by, one per label of its command. */
        final List<String> paths;
        final List<Rule<S>> redirectSources = new ArrayList<Rule<S>>();

        Rule(Predicate<S> original, Decider<S> decider, boolean root, String label, String canonical, List<String> paths) {
            this.original = original;
            this.decider = decider;
            this.root = root;
            this.label = label;
            this.canonical = canonical;
            this.paths = paths;
        }

        @Override
        public boolean test(S source) {
            return original.test(source) && decider.allows(this, source);
        }
    }

    interface Decider<S> {
        boolean allows(Rule<S> rule, S source);
    }

    /** The requirement a hide rule wraps, or the requirement itself when hide.yml has not wrapped it. */
    @SuppressWarnings("unchecked")
    public static <S> Predicate<S> unwrap(Predicate<S> requirement) {
        return requirement instanceof Rule ? ((Rule<S>) requirement).original : requirement;
    }

    // -- Settings --

    public NativeHideConfig config() {
        return config;
    }

    /** Reads hide.yml; an unreadable file blocks everything but bypass, as on Paper. Returns the problem, or null. */
    public String reload(Path dataDirectory) {
        String problem = null;
        NativeHideConfig next;
        try {
            next = NativeHideConfig.load(ConfigLayout.featureFile(dataDirectory, NativeHideConfig.FILE));
        } catch (IOException | RuntimeException invalid) {
            problem = invalid.getMessage() == null ? invalid.getClass().getSimpleName() : invalid.getMessage();
            System.err.println("[Allium] Invalid hide.yml (" + problem + "); only players with " + BYPASS
                    + " keep their commands until a valid reload.");
            next = NativeHideConfig.failClosed();
        }
        apply(next);
        loaded = true;
        return problem;
    }

    private void apply(NativeHideConfig next) {
        config = next;
        generation++;
        viewers.clear();
        resendAll = true;
        if (next.enabled) {
            System.out.println("[Allium] Command hiding is on (groups: " + String.join(", ", next.groupNames())
                    + ", permissions: " + (NativePermissions.available() ? "LuckPerms" : "operator level") + ").");
        }
    }

    // -- The server tick: wrap new command nodes, notice changed groups, resend command lists --

    public <S, P> void tick(NativePlatform<S, P> platform, S console) {
        if (!loaded) reload(platform.dataDirectory(console));
        NativeHideConfig current = config;
        if (!current.enabled && wrappedDispatcher == null) {
            resendAll = false;
            return;
        }
        CommandDispatcher<S> dispatcher = platform.commandDispatcher(console);
        if (dispatcher == null) return;
        if (current.enabled && (dispatcher != wrappedDispatcher
                || dispatcher.getRoot().getChildren().size() != wrappedRoots)) {
            if (wrap(dispatcher, platform)) resendAll = true;
        }
        if (++ticks % REFRESH_TICKS == 0 && current.enabled) {
            for (P player : platform.onlinePlayers(console)) viewer(platform, player, current, true);
        }
        if (resendAll) {
            resendAll = false;
            changed.clear();
            for (P player : platform.onlinePlayers(console)) platform.refreshCommands(player);
        } else if (!changed.isEmpty()) {
            for (P player : platform.onlinePlayers(console)) {
                if (changed.remove(platform.id(player))) platform.refreshCommands(player);
            }
        }
    }

    public void forget(UUID player) {
        viewers.remove(player);
        changed.remove(player);
    }

    /** Wraps every root and subcommand word of the tree; false when this Java forbids it. */
    private <S, P> boolean wrap(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        if (REQUIREMENT == null) {
            if (!warnedUnavailable) {
                warnedUnavailable = true;
                System.err.println("[Allium] hide.yml cannot filter commands on this Java version; commands stay visible.");
            }
            return false;
        }
        Decider<S> decider = decider(platform);
        NativeCommandTree<S> tree = NativeCommandTree.of(dispatcher);
        Map<CommandNode<S>, Rule<S>> roots = new IdentityHashMap<CommandNode<S>, Rule<S>>();
        Set<CommandNode<S>> visited = Collections.newSetFromMap(new IdentityHashMap<CommandNode<S>, Boolean>());
        try {
            for (CommandNode<S> root : dispatcher.getRoot().getChildren()) {
                if (!(root instanceof LiteralCommandNode)) continue;
                String label = root.getName().toLowerCase(Locale.ROOT);
                String canonical = tree == null ? null : tree.canonicalOf(label);
                List<String> bases = new ArrayList<String>();
                bases.add(label);
                if (canonical != null) {
                    for (String other : tree.labelsOf(canonical)) if (!bases.contains(other)) bases.add(other);
                }
                Rule<S> rule = wrapNode(root, decider, true, label, canonical, bases);
                rule.redirectSources.clear();
                roots.put(root, rule);
                wrapWords(root, decider, label, canonical, bases, visited);
            }
            for (Map.Entry<CommandNode<S>, Rule<S>> entry : roots.entrySet()) {
                CommandNode<S> target = entry.getKey().getRedirect();
                Rule<S> targetRule = target == null ? null : roots.get(target);
                if (targetRule != null && targetRule != entry.getValue()) targetRule.redirectSources.add(entry.getValue());
            }
        } catch (ReflectiveOperationException | RuntimeException blocked) {
            if (!warnedUnavailable) {
                warnedUnavailable = true;
                System.err.println("[Allium] hide.yml cannot filter commands here (" + blocked + "); commands stay visible.");
            }
            return false;
        }
        wrappedDispatcher = dispatcher;
        wrappedRoots = dispatcher.getRoot().getChildren().size();
        return true;
    }

    /** Subcommand words: every literal reached from {@code node} through literals only. */
    private <S> void wrapWords(CommandNode<S> node, Decider<S> decider, String label, String canonical,
                               List<String> bases, Set<CommandNode<S>> visited) throws ReflectiveOperationException {
        for (CommandNode<S> child : node.getChildren()) {
            if (!(child instanceof LiteralCommandNode) || !visited.add(child)) continue;
            List<String> paths = new ArrayList<String>();
            for (String base : bases) paths.add(base + " " + child.getName().toLowerCase(Locale.ROOT));
            wrapNode(child, decider, false, label, canonical, paths);
            if (child.getRedirect() == null) wrapWords(child, decider, label, canonical, paths, visited);
        }
    }

    @SuppressWarnings("unchecked")
    private <S> Rule<S> wrapNode(CommandNode<S> node, Decider<S> decider, boolean root, String label, String canonical,
                                 List<String> paths) throws ReflectiveOperationException {
        Predicate<S> current = node.getRequirement();
        Predicate<S> original = current instanceof Rule ? ((Rule<S>) current).original : current;
        List<String> normalized = new ArrayList<String>();
        for (String path : paths) normalized.add(HidePolicyEngine.normalizePath(path));
        Rule<S> rule = new Rule<S>(original, decider, root, label, canonical, Collections.unmodifiableList(normalized));
        REQUIREMENT.set(node, rule);
        return rule;
    }

    private <S, P> Decider<S> decider(final NativePlatform<S, P> platform) {
        return new Decider<S>() {
            @Override
            public boolean allows(Rule<S> rule, S source) {
                return NativeHide.this.allows(platform, rule, source);
            }
        };
    }

    private <S, P> boolean allows(NativePlatform<S, P> platform, Rule<S> rule, S source) {
        NativeHideConfig current = config;
        if (!current.enabled) return true;
        P player = platform.playerOrNull(source);
        if (player == null) return true;
        Viewer viewer = viewer(platform, player, current, false);
        boolean gamemaster = platform.isGamemaster(source);
        boolean bypass = viewer.bypass != null ? viewer.bypass : gamemaster;
        Map<Rule<?>, Boolean> memo = viewer.memo[(bypass ? 1 : 0) + (gamemaster ? 2 : 0)];
        Boolean known = memo.get(rule);
        if (known != null) return known;
        boolean allowed = decide(current, viewer, rule, bypass, gamemaster, platform.id(player));
        if (!allowed && rule.root) {
            // A visible alias that redirects here (vanilla /tell to /msg) needs its target in the player's list.
            for (Rule<S> alias : rule.redirectSources) {
                if (decide(current, viewer, alias, bypass, gamemaster, platform.id(player))) {
                    allowed = true;
                    break;
                }
            }
        }
        memo.put(rule, allowed);
        return allowed;
    }

    static boolean decide(NativeHideConfig config, Viewer viewer, Rule<?> rule, boolean bypass, boolean gamemaster, UUID player) {
        if (!rule.root) return bypass || groupsAllow(viewer.groups, rule.paths);
        String label = rule.label;
        if (!config.namespacedVisible(label, bypass)) return false;
        if (bypass) return true;
        if (config.removeUnsafe && rule.canonical == null && config.unsafe.contains(label)) return false;
        if (config.filterSuggestions) {
            for (String prefix : config.suggestionPrefixes) if (label.startsWith(prefix)) return false;
        }
        if (!groupsAllow(viewer.groups, rule.paths)) return false;
        String permission = config.useResolver ? override(config, rule) : null;
        if (permission == null) return true;
        Boolean verdict = NativePermissions.check(player, permission);
        return verdict != null ? verdict : gamemaster;
    }

    private static String override(NativeHideConfig config, Rule<?> rule) {
        String permission = config.overrides.get(rule.label);
        if (permission == null && rule.canonical != null) {
            permission = config.overrides.get(rule.canonical);
            if (permission == null) permission = config.overrides.get("allium:" + rule.canonical);
        }
        return permission;
    }

    /**
     * Whether any of the paths may be run: a blacklist group denying one of them denies it, as on
     * Paper; otherwise a whitelist group must allow one (or one of its subcommands, so the player can
     * reach it).
     */
    static boolean groupsAllow(List<HidePolicyEngine.Group> groups, List<String> paths) {
        boolean whitelists = false;
        for (HidePolicyEngine.Group group : groups) {
            if (group.whitelist()) {
                whitelists = true;
                continue;
            }
            for (String path : paths) {
                if (HidePolicyEngine.matchesNormalized(group.commands(), path, false)) return false;
                if (!group.inheritedAllowed().isEmpty()
                        && !HidePolicyEngine.matchesNormalized(group.inheritedAllowed(), path, true)) return false;
            }
        }
        if (!whitelists) return true;
        for (HidePolicyEngine.Group group : groups) {
            if (!group.whitelist()) continue;
            for (String path : paths) {
                if (HidePolicyEngine.matchesNormalized(group.commands(), path, true)) return true;
            }
        }
        return false;
    }

    private <S, P> Viewer viewer(NativePlatform<S, P> platform, P player, NativeHideConfig current, boolean force) {
        UUID id = platform.id(player);
        Viewer cached = viewers.get(id);
        long now = System.currentTimeMillis();
        if (!force && cached != null && cached.generation == generation && now - cached.at < VIEWER_TTL_MS) return cached;
        List<String> memberships = new ArrayList<String>();
        for (String group : current.policy.groupNames()) {
            if (Boolean.TRUE.equals(NativePermissions.check(id, "group." + group))) memberships.add(group);
        }
        Viewer next = new Viewer(generation, NativePermissions.check(id, BYPASS), current.policy.select(memberships), now);
        if (cached != null && cached.generation == next.generation && next.sameAccess(cached)) {
            // Same access: keep the decisions made so far.
            Viewer kept = new Viewer(cached.generation, cached.bypass, cached.groups, now);
            for (int i = 0; i < kept.memo.length; i++) kept.memo[i].putAll(cached.memo[i]);
            viewers.put(id, kept);
            return kept;
        }
        viewers.put(id, next);
        if (cached != null && cached.generation == next.generation) changed.add(id);
        return next;
    }

    // -- /allium hide --

    <S, P> LiteralArgumentBuilder<S> adminCommand(NativePlatform<S, P> platform,
                                                       NativeModeration.SessionState modState) {
        Predicate<S> admin = platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, ADMIN));
        SuggestionProvider<S> groups = (ctx, builder) -> {
            for (String group : config.groupNames()) if (group.startsWith(builder.getRemaining().toLowerCase(Locale.ROOT))) builder.suggest(group);
            return builder.buildFuture();
        };
        SuggestionProvider<S> players = NativeCommands.onlinePlayers(platform, modState);
        SuggestionProvider<S> labels = (ctx, builder) -> {
            CommandDispatcher<S> dispatcher = platform.commandDispatcher(ctx.getSource());
            if (dispatcher != null) {
                for (CommandNode<S> root : dispatcher.getRoot().getChildren()) {
                    if (root.getName().startsWith(builder.getRemaining().toLowerCase(Locale.ROOT))) builder.suggest(root.getName());
                }
            }
            return builder.buildFuture();
        };
        SuggestionProvider<S> overridden = (ctx, builder) -> {
            for (String label : config.overrides.keySet()) if (label.startsWith(builder.getRemaining())) builder.suggest(label);
            return builder.buildFuture();
        };
        SuggestionProvider<S> inheritanceTargets = (ctx, builder) -> {
            Set<String> choices = new LinkedHashSet<String>(Arrays.asList("commands", "tabcompletes"));
            for (String candidate : config.groupNames()) if (!candidate.equals(group(ctx))) choices.add(candidate);
            String prefix = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (String choice : choices) if (choice.startsWith(prefix)) builder.suggest(choice);
            return builder.buildFuture();
        };
        return LiteralArgumentBuilder.<S>literal("hide").requires(admin)
                .then(LiteralArgumentBuilder.<S>literal("status").executes(ctx -> status(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("reload").executes(ctx -> reloadCommand(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("enabled")
                        .then(LiteralArgumentBuilder.<S>literal("true").executes(ctx -> edit(platform, ctx.getSource(), "enabled",
                                lines -> NativeHideConfig.setEnabled(lines, true))))
                        .then(LiteralArgumentBuilder.<S>literal("false").executes(ctx -> edit(platform, ctx.getSource(), "enabled",
                                lines -> NativeHideConfig.setEnabled(lines, false)))))
                .then(LiteralArgumentBuilder.<S>literal("resolve")
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word()).suggests(players)
                                .then(RequiredArgumentBuilder.<S, String>argument("command", StringArgumentType.greedyString())
                                        .executes(ctx -> inspectPlayer(platform, modState, ctx,
                                                StringArgumentType.getString(ctx, "command"))))))
                .then(LiteralArgumentBuilder.<S>literal("user")
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word()).suggests(players)
                                .then(LiteralArgumentBuilder.<S>literal("info")
                                        .executes(ctx -> inspectPlayer(platform, modState, ctx, null)))))
                .then(LiteralArgumentBuilder.<S>literal("fix")
                        .then(RequiredArgumentBuilder.<S, String>argument("command", StringArgumentType.word()).suggests(labels)
                                .then(RequiredArgumentBuilder.<S, String>argument("permission", StringArgumentType.word())
                                        .executes(ctx -> edit(platform, ctx.getSource(), "permission-map",
                                                lines -> NativeHideConfig.setOverride(lines, StringArgumentType.getString(ctx, "command"),
                                                        StringArgumentType.getString(ctx, "permission")))))))
                .then(LiteralArgumentBuilder.<S>literal("unfix")
                        .then(RequiredArgumentBuilder.<S, String>argument("command", StringArgumentType.word()).suggests(overridden)
                                .executes(ctx -> edit(platform, ctx.getSource(), "permission-unmap",
                                        lines -> NativeHideConfig.removeOverride(lines, StringArgumentType.getString(ctx, "command"))))))
                .then(LiteralArgumentBuilder.<S>literal("creategroup")
                        .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                                .executes(ctx -> createGroup(platform, ctx, true))
                                .then(LiteralArgumentBuilder.<S>literal("whitelist").executes(ctx -> createGroup(platform, ctx, true)))
                                .then(LiteralArgumentBuilder.<S>literal("blacklist").executes(ctx -> createGroup(platform, ctx, false)))))
                .then(LiteralArgumentBuilder.<S>literal("removegroup")
                        .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word()).suggests(groups)
                                .executes(ctx -> edit(platform, ctx.getSource(), "group-delete",
                                        lines -> NativeHideConfig.removeGroup(lines, group(ctx))))))
                .then(LiteralArgumentBuilder.<S>literal("group")
                        .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word()).suggests(groups)
                                .then(LiteralArgumentBuilder.<S>literal("list")
                                        .executes(ctx -> listGroup(platform, ctx.getSource(), group(ctx))))
                                .then(LiteralArgumentBuilder.<S>literal("create")
                                        .then(LiteralArgumentBuilder.<S>literal("whitelist").executes(ctx -> createGroup(platform, ctx, true)))
                                        .then(LiteralArgumentBuilder.<S>literal("blacklist").executes(ctx -> createGroup(platform, ctx, false))))
                                .then(LiteralArgumentBuilder.<S>literal("whitelist")
                                        .then(LiteralArgumentBuilder.<S>literal("true").executes(ctx -> edit(platform, ctx.getSource(),
                                                "group-mode", lines -> NativeHideConfig.setWhitelist(lines, group(ctx), true))))
                                        .then(LiteralArgumentBuilder.<S>literal("false").executes(ctx -> edit(platform, ctx.getSource(),
                                                "group-mode", lines -> NativeHideConfig.setWhitelist(lines, group(ctx), false)))))
                                .then(LiteralArgumentBuilder.<S>literal("inherit")
                                        .then(RequiredArgumentBuilder.<S, String>argument("parentOrScope", StringArgumentType.word())
                                                .suggests(inheritanceTargets)
                                                .executes(ctx -> edit(platform, ctx.getSource(), "group-inherit",
                                                        lines -> NativeHideConfig.addParent(lines, group(ctx),
                                                                StringArgumentType.getString(ctx, "parentOrScope"))))
                                                .then(RequiredArgumentBuilder.<S, String>argument("groups", StringArgumentType.greedyString())
                                                        .suggests(groups)
                                                        .executes(ctx -> edit(platform, ctx.getSource(), "group-inherit",
                                                                lines -> NativeHideConfig.setInherits(lines, group(ctx),
                                                                        StringArgumentType.getString(ctx, "parentOrScope"),
                                                                        commaList(StringArgumentType.getString(ctx, "groups"))))))))
                                .then(LiteralArgumentBuilder.<S>literal("add")
                                        .then(RequiredArgumentBuilder.<S, String>argument("rules", StringArgumentType.greedyString())
                                                .suggests(ruleSuggestions(true))
                                                .executes(ctx -> rules(platform, ctx, true))))
                                .then(LiteralArgumentBuilder.<S>literal("remove")
                                        .then(RequiredArgumentBuilder.<S, String>argument("rules", StringArgumentType.greedyString())
                                                .suggests(ruleSuggestions(false))
                                                .executes(ctx -> rules(platform, ctx, false))))
                                .then(LiteralArgumentBuilder.<S>literal("check")
                                        .then(RequiredArgumentBuilder.<S, String>argument("rules", StringArgumentType.greedyString())
                                                .executes(ctx -> check(platform, ctx))))));
    }

    private static <S> String group(CommandContext<S> ctx) {
        return StringArgumentType.getString(ctx, "name").toLowerCase(Locale.ROOT);
    }

    private <S> SuggestionProvider<S> ruleSuggestions(boolean add) {
        return (ctx, builder) -> {
            String input = builder.getRemaining();
            SuggestionsBuilder word =
                    builder.createOffset(builder.getStart() + input.lastIndexOf(' ') + 1);
            for (String choice : HideAdmin.completeRules(config.policy.definition(group(ctx)), add, input)) {
                word.suggest(choice);
            }
            return word.buildFuture();
        };
    }

    private <S, P> int listGroup(NativePlatform<S, P> platform, S source, String name) {
        HidePolicyEngine.Definition definition = config.policy.definition(name);
        if (definition == null) {
            NativeMessages.say(platform, source, "hide.failed", "{prefix} &cHide configuration was refused. Check console for details.");
            return 0;
        }
        HideAdmin.listGroup(definition, none(platform, source),
                (key, fallback, args) -> NativeMessages.say(platform, source, key, fallback, args));
        return 1;
    }

    private <S, P> int createGroup(NativePlatform<S, P> platform, CommandContext<S> ctx, boolean whitelist) {
        return edit(platform, ctx.getSource(), "group-create",
                lines -> NativeHideConfig.createGroup(lines, group(ctx), whitelist));
    }

    private <S, P> int status(NativePlatform<S, P> platform, S source) {
        NativeHideConfig current = config;
        NativeMessages.say(platform, source, "hide.status", "{prefix} &7Command hiding enabled: {enabled}&7. Groups: &f{groups}&7. Packet filter active: {filter}",
                "{enabled}", yesNo(platform, source, current.enabled),
                "{groups}", current.groupNames().isEmpty() ? none(platform, source) : String.join(", ", current.groupNames()),
                "{filter}", yesNo(platform, source, REQUIREMENT != null && !warnedUnavailable));
        NativeMessages.say(platform, source, "hide.info", "{prefix} &7{message}", "{message}",
                "Permission checks use " + (NativePermissions.available() ? "LuckPerms" : "operator levels") + ".");
        return 1;
    }

    private <S, P> int reloadCommand(NativePlatform<S, P> platform, S source) {
        String problem = reload(platform.dataDirectory(source));
        audit(platform, source, "reload");
        NativeMessages.say(platform, source, problem == null ? "hide.reloaded" : "hide.failed",
                problem == null ? "{prefix} &aHide configuration reloaded."
                        : "{prefix} &cHide configuration was refused. Check console for details.");
        return problem == null ? 1 : 0;
    }

    interface Edit {
        List<String> apply(List<String> lines);
    }

    /** Applies an edit to hide.yml if the result is valid, keeping the old file as hide.yml.before-edit. */
    private <S, P> int edit(NativePlatform<S, P> platform, S source, String action, Edit edit) {
        return editWithMessage(platform, source, action, lines -> new NativeHideConfig.EditResult(edit.apply(lines), false));
    }

    private <S, P> int editWithMessage(NativePlatform<S, P> platform, S source, String action,
                                      java.util.function.Function<List<String>, NativeHideConfig.EditResult> edit) {
        Path file = ConfigLayout.featureFile(platform.dataDirectory(source), NativeHideConfig.FILE);
        NativeHideConfig.EditResult result;
        try {
            List<String> before = Files.isRegularFile(file)
                    ? Files.readAllLines(file, StandardCharsets.UTF_8) : new ArrayList<String>();
            result = edit.apply(before);
            List<String> after = result.lines;
            NativeHideConfig next = NativeHideConfig.read(after);
            if (Files.isRegularFile(file)) {
                NativeYaml.writeAtomically(file.resolveSibling(NativeHideConfig.FILE + ".before-edit"), before);
            }
            NativeYaml.writeAtomically(file, after);
            apply(next);
            loaded = true;
        } catch (IOException | RuntimeException refused) {
            System.err.println("[Allium] Hide edit refused (" + action + "): " + refused.getMessage());
            NativeMessages.say(platform, source, "hide.failed", "{prefix} &cHide configuration was refused. Check console for details.");
            return 0;
        }
        audit(platform, source, action);
        if (result.followsCommands) {
            NativeMessages.say(platform, source, "hide.added-following-commands",
                    "{prefix} &aAdded to commands. Tab completion follows the commands list (^).");
        } else {
            NativeMessages.say(platform, source, "hide.updated", "{prefix} &aHide configuration updated.");
        }
        return 1;
    }

    private <S, P> int rules(NativePlatform<S, P> platform, CommandContext<S> ctx, boolean add) {
        final String name = group(ctx);
        Scoped scoped = scoped(StringArgumentType.getString(ctx, "rules"));
        if (scoped == null) {
            NativeMessages.say(platform, ctx.getSource(), "hide.failed", "{prefix} &cHide configuration was refused. Check console for details.");
            return 0;
        }
        return editWithMessage(platform, ctx.getSource(), add ? "group-add" : "group-remove",
                lines -> NativeHideConfig.changeRules(lines, name, scoped.scopes, scoped.rules, add, scoped.defaultScope));
    }

    private <S, P> int check(NativePlatform<S, P> platform, CommandContext<S> ctx) {
        String name = group(ctx);
        Scoped scoped = scoped(StringArgumentType.getString(ctx, "rules"));
        if (scoped == null || !config.policy.groupNames().contains(name)) {
            NativeMessages.say(platform, ctx.getSource(), "hide.failed", "{prefix} &cHide configuration was refused. Check console for details.");
            return 0;
        }
        HidePolicyEngine.Group group = config.policy.select(Collections.singletonList(name)).get(0);
        for (String rule : scoped.rules) {
            NativeMessages.say(platform, ctx.getSource(), "hide.check", "{prefix} &7Group &f{group}&7, &f{rule}&7: can run {command}&7, shown in tab-complete {tab}",
                    "{group}", name, "{rule}", rule,
                    "{command}", yesNo(platform, ctx.getSource(), group.allowsNormalized(rule, false)),
                    "{tab}", yesNo(platform, ctx.getSource(), group.allowsNormalized(rule, true)));
        }
        return 1;
    }

    /** {@code [-c|-t|-tc] <rule>[,<rule>...]}: which lists, and the normalized rules. */
    static final class Scoped {
        final List<String> scopes;
        final List<String> rules;
        final boolean defaultScope;

        Scoped(List<String> scopes, List<String> rules, boolean defaultScope) {
            this.scopes = scopes;
            this.rules = rules;
            this.defaultScope = defaultScope;
        }
    }

    static Scoped scoped(String input) {
        String text = input.trim();
        String flag = "-tc";
        boolean defaultScope = !text.startsWith("-");
        if (!defaultScope) {
            int space = text.indexOf(' ');
            flag = space < 0 ? text : text.substring(0, space);
            text = space < 0 ? "" : text.substring(space + 1).trim();
            if (!Arrays.asList("-c", "-t", "-tc", "-ct").contains(flag)) return null;
        }
        List<String> rules = new ArrayList<String>();
        for (String rule : text.split(",")) {
            String normalized = HidePolicyEngine.normalize(rule);
            if (!normalized.isEmpty()) rules.add(normalized);
        }
        if (rules.isEmpty()) return null;
        List<String> scopes = "-c".equals(flag) ? Collections.singletonList("commands")
                : "-t".equals(flag) ? Collections.singletonList("tabcompletes") : Arrays.asList("commands", "tabcompletes");
        return new Scoped(scopes, rules, defaultScope);
    }

    private static List<String> commaList(String value) {
        List<String> out = new ArrayList<String>();
        for (String part : value.split(",")) if (!part.trim().isEmpty()) out.add(part.trim().toLowerCase(Locale.ROOT));
        return out;
    }

    /** Both user info and resolve use the same visible online target. A null line requests the whole list. */
    private <S, P> int inspectPlayer(NativePlatform<S, P> platform, NativeModeration.SessionState modState,
                                     CommandContext<S> ctx, String line) {
        S source = ctx.getSource();
        String name = StringArgumentType.getString(ctx, "player");
        P target = null;
        for (P online : platform.onlinePlayers(source)) {
            if (name.equalsIgnoreCase(platform.name(online))
                    && NativeVanishLevels.canSeeVanished(platform, modState, source, online)) {
                target = online;
                break;
            }
        }
        S as = target == null ? null : platform.sourceOf(target);
        CommandDispatcher<S> dispatcher = platform.commandDispatcher(source);
        if (target == null || as == null || dispatcher == null) {
            NativeMessages.say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.",
                    "{player}", name);
            return 0;
        }
        if (line != null) return resolve(platform, source, target, as, dispatcher, line);
        NativeHideConfig current = config;
        Viewer viewer = viewer(platform, target, current, true);
        boolean bypass = viewer.bypass != null ? viewer.bypass : platform.isGamemaster(as);
        Set<String> roots = new LinkedHashSet<>();
        for (CommandNode<S> root : dispatcher.getRoot().getChildren()) roots.add(root.getName());
        Set<String> available = HideAdmin.availableCommands(roots, current.enabled ? viewer.groups : Collections.emptyList(),
                path -> dispatcher.getRoot().getChild(HidePolicyEngine.rootOfPath(path)).canUse(as)
                        && (path.indexOf(' ') < 0 || platform.parses(as, path)));
        HideAdmin.userInfo(platform.name(target), viewer.groups, yesNo(platform, source, current.enabled),
                yesNo(platform, source, bypass), available, none(platform, source),
                (key, fallback, args) -> NativeMessages.say(platform, source, key, fallback, args));
        return 1;
    }

    /** {@code /allium hide resolve <player> <command>}: what decides whether the player may run it. */
    @SuppressWarnings("unchecked")
    private <S, P> int resolve(NativePlatform<S, P> platform, S source, P target, S as,
                               CommandDispatcher<S> dispatcher, String line) {
        String command = HidePolicyEngine.normalize(line);
        String label = HidePolicyEngine.rootOfPath(command);
        CommandNode<S> root = dispatcher.getRoot().getChild(label);
        String decidedBy = "native";
        String permission = root == null ? "unknown command" : "command requirement";
        NativeCommandTree<S> tree = NativeCommandTree.of(dispatcher);
        NativeCommandTree.Permission<S> named = tree == null ? null : tree.permissionOf(label);
        if (named != null) {
            permission = named.node;
            decidedBy = NativePermissions.check(platform.id(target), named.node) != null
                    ? "LuckPerms" : named.operators ? "default op" : named.defaultAllowed ? "default allow" : "default deny";
        }
        if (root != null && root.getRequirement() instanceof Rule && config.enabled) {
            Rule<S> rule = (Rule<S>) root.getRequirement();
            String override = config.useResolver ? override(config, rule) : null;
            Viewer viewer = viewer(platform, target, config, true);
            boolean gamemaster = platform.isGamemaster(as);
            boolean bypass = viewer.bypass != null ? viewer.bypass : gamemaster;
            if (!bypass && !groupsAllow(viewer.groups, rule.paths)) decidedBy = "hide";
            else if (!bypass && override != null) {
                permission = override;
                decidedBy = "override";
            } else if (bypass && named == null) {
                decidedBy = "bypass";
            }
        }
        boolean allowed = root != null && root.canUse(as) && platform.parses(as, line.startsWith("/") ? line.substring(1) : line);
        NativeMessages.say(platform, source, "hide.permission",
                "{prefix} &f{player} &7→ &f{command}&7: allowed {allowed}&7, permission &f{permission} &7(found by &f{source}&7)",
                "{player}", platform.name(target), "{command}", "/" + label, "{source}", decidedBy,
                "{permission}", permission, "{allowed}", yesNo(platform, source, allowed));
        return 1;
    }

    private static <S, P> String yesNo(NativePlatform<S, P> platform, S source, boolean value) {
        return value ? platform.config(source).message("info.answer-yes", "&ayes").text
                : platform.config(source).message("info.answer-no", "&cno").text;
    }

    private static <S, P> String none(NativePlatform<S, P> platform, S source) {
        return platform.config(source).message("info.none", "&7none").text;
    }

    private static <S, P> void audit(NativePlatform<S, P> platform, S source, String action) {
        P player = platform.playerOrNull(source);
        System.out.println("[Allium] Hide settings action=" + action + " actor="
                + (player == null ? "CONSOLE" : platform.id(player).toString()));
    }

    /** CommandNode's requirement field, made writable; null when this Java forbids it. */
    private static Field requirementField() {
        try {
            for (Field field : CommandNode.class.getDeclaredFields()) {
                if (field.getType() == Predicate.class) {
                    field.setAccessible(true);
                    return field;
                }
            }
        } catch (RuntimeException blocked) {
            return null;
        }
        return null;
    }

    /** Test hook: the names of the groups a viewer has. */
    static Collection<String> names(List<HidePolicyEngine.Group> groups) {
        Set<String> out = new LinkedHashSet<String>();
        for (HidePolicyEngine.Group group : groups) out.add(group.name());
        return out;
    }
}
