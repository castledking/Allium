package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativePermissions;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Registers Allium's native commands into one dispatcher and remembers which labels are Allium's.
 *
 * <p>Every command goes in as {@code allium:<name>}, and each label also as a bare alias when
 * nothing else owns it. An alias is its own node sharing the command's children (rather than a
 * redirect), so a player's command list still completes it when {@code hide.yml} hides the
 * namespaced form. A node that cannot run on its own (a missing argument, {@code /eco} alone)
 * shows the command's usage card instead of Brigadier's "incomplete command".
 */
public final class NativeCommandTree<S> {
    private static final Map<CommandDispatcher<?>, NativeCommandTree<?>> TREES =
            Collections.synchronizedMap(new WeakHashMap<CommandDispatcher<?>, NativeCommandTree<?>>());

    /** A named LuckPerms check on a Brigadier node, with an explicit default. */
    static final class Permission<S> implements Predicate<S> {
        final String node;
        final boolean defaultAllowed;
        /** Operators have it by default (an {@link OperatorDefault} root), not everyone or no one. */
        final boolean operators;
        private final Function<S, UUID> playerId;

        Permission(String node, boolean defaultAllowed, Function<S, UUID> playerId) {
            this(node, defaultAllowed, playerId, false);
        }

        private Permission(String node, boolean defaultAllowed, Function<S, UUID> playerId, boolean operators) {
            this.node = node;
            this.defaultAllowed = defaultAllowed;
            this.playerId = playerId;
            this.operators = operators;
        }

        @Override
        public boolean test(S source) {
            UUID id = playerId.apply(source);
            return id == null || NativePermissions.has(id, node, defaultAllowed);
        }
    }

    static <S, P> Permission<S> permission(NativePlatform<S, P> platform, String node, boolean defaultAllowed) {
        return new Permission<S>(node, defaultAllowed, source -> {
            P player = platform.playerOrNull(source);
            return player == null ? null : platform.id(player);
        });
    }

    /** Shows the usage card a sender reached by stopping at {@code card}'s node. */
    interface CardRenderer<S> {
        int show(CommandContext<S> context, UsageCard<S> card);
    }

    /** Runs where a command needs more input: shows the forms that continue from its node. */
    static final class UsageCard<S> implements Command<S> {
        final NativeCommandTree<S> tree;
        private final NativeCommandPolicy.Family family;
        /** Usage tokens from the label to this node: {@code [hide, group, <name>]}. */
        final List<String> path;
        volatile CommandNode<S> node;

        UsageCard(NativeCommandTree<S> tree, NativeCommandPolicy.Family family, List<String> path) {
            this.family = family;
            this.tree = tree;
            this.path = Collections.unmodifiableList(new ArrayList<String>(path));
        }

        @Override
        public int run(CommandContext<S> context) throws CommandSyntaxException {
            family.requireEnabled();
            return tree.renderer.show(context, this);
        }
    }

    // Weak, so the map of trees (weak keys) can let go of a dispatcher Minecraft replaced on /reload.
    private final WeakReference<CommandDispatcher<S>> dispatcher;
    private final CardRenderer<S> renderer;
    final NativeCommandPolicy policy;
    private final Map<String, String> canonicalByLabel = new LinkedHashMap<String, String>();
    private final Map<String, List<String>> labelsByCanonical = new LinkedHashMap<String, List<String>>();
    private final Map<String, Permission<S>> permissionsByCanonical = new LinkedHashMap<String, Permission<S>>();

    private NativeCommandTree(CommandDispatcher<S> dispatcher, NativeConfig config, CardRenderer<S> renderer) {
        this.policy = new NativeCommandPolicy(config);
        this.dispatcher = new WeakReference<CommandDispatcher<S>>(dispatcher);
        this.renderer = renderer;
    }

    /** Starts Allium's registrations into {@code dispatcher}, cards rendered by {@code renderer}. */
    static <S> NativeCommandTree<S> bind(CommandDispatcher<S> dispatcher, NativeConfig config, CardRenderer<S> renderer) {
        NativeCommandTree<S> tree = new NativeCommandTree<S>(dispatcher, config, renderer);
        TREES.put(dispatcher, tree);
        return tree;
    }

    /** Allium's registrations in {@code dispatcher}, or null before {@link #bind}. */
    @SuppressWarnings("unchecked")
    public static <S> NativeCommandTree<S> of(CommandDispatcher<S> dispatcher) {
        return dispatcher == null ? null : (NativeCommandTree<S>) TREES.get(dispatcher);
    }

    static final class OperatorDefault<S> implements Predicate<S> {
        final Predicate<S> fallback;
        private final Predicate<S> permission;
        /** The permission it checks, when it names one, for {@code /checkcommand}. */
        final String node;

        OperatorDefault(Predicate<S> fallback, Predicate<S> permission) {
            this(fallback, permission, null);
        }

        OperatorDefault(Predicate<S> fallback, Predicate<S> permission, String node) {
            this.fallback = fallback;
            this.permission = permission;
            this.node = node;
        }

        @Override public boolean test(S source) { return permission.test(source); }
    }

    /** 26.4 can ask about a command with only a permission set. Null means the command is disabled. */
    public static <S> Predicate<S> enabledRequirement(Predicate<S> check) {
        if (check instanceof NativeCommandPolicy.Requirement) {
            NativeCommandPolicy.Requirement<S> gate = (NativeCommandPolicy.Requirement<S>) check;
            if (!gate.family.enabled()) return null;
            check = gate.original;
        }
        // A non-op may have an explicit LuckPerms grant. Without their identity, defer that decision
        // to the execution check instead of vetoing the command at parse time.
        if (check instanceof OperatorDefault && !NativePermissions.available()) {
            return ((OperatorDefault<S>) check).fallback;
        }
        return check;
    }

    /** The dispatcher these registrations went into; null once Minecraft has dropped it. */
    public CommandDispatcher<S> dispatcher() {
        return dispatcher.get();
    }

    /**
     * Registers {@code root} (named {@code allium:<name>}) and its labels. A plain label is tried
     * bare and as {@code allium:<label>}; a namespaced one as written. Labels another mod or the
     * game already owns are skipped. Returns the live command node, or null when the family is disabled.
     */
    public static <S> CommandNode<S> register(CommandDispatcher<S> dispatcher, LiteralArgumentBuilder<S> root,
                                              String... labels) {
        NativeCommandTree<S> tree = of(dispatcher);
        String literal = root.getLiteral();
        String canonical = bare(literal);
        NativeCommandPolicy.Family family = tree == null ? null : tree.policy.register(canonical, labels);
        if (family != null && !family.enabled()) return null;
        CommandNode<S> existing = dispatcher.getRoot().getChild(literal);
        boolean runnable = existing != null && existing.getCommand() != null && !(existing.getCommand() instanceof UsageCard);
        LiteralArgumentBuilder<S> built = tree == null ? root : tree.withCards(root, !runnable, family);
        dispatcher.register(built);
        CommandNode<S> node = dispatcher.getRoot().getChild(literal);
        if (tree != null && built.getCommand() instanceof UsageCard) ((UsageCard<S>) built.getCommand()).node = node;

        List<String> owned = new ArrayList<String>();
        owned.add(literal.toLowerCase(Locale.ROOT));
        for (String label : labels) {
            String plain = label.toLowerCase(Locale.ROOT);
            String[] forms = plain.contains(":") ? new String[]{plain} : new String[]{plain, "allium:" + plain};
            for (String alias : forms) {
                if (alias.equals(literal)) continue;
                CommandNode<S> taken = dispatcher.getRoot().getChild(alias);
                boolean ours = tree != null && canonical.equals(tree.canonicalOf(alias));
                if (taken != null && !ours) {
                    if (tree != null && !alias.contains(":")) tree.recordTaken(alias, canonical);
                    continue;
                }
                LiteralArgumentBuilder<S> aliasNode = LiteralArgumentBuilder.<S>literal(alias).requires(node.getRequirement());
                if (node.getCommand() != null) aliasNode.executes(node.getCommand());
                for (CommandNode<S> child : node.getChildren()) aliasNode.then(child);
                dispatcher.register(aliasNode);
                if (!owned.contains(alias)) owned.add(alias);
            }
        }
        if (tree != null) {
            tree.record(canonical, owned);
            if (root.getRequirement() instanceof Permission) {
                tree.recordPermission(canonical, (Permission<S>) root.getRequirement());
            } else if (root.getRequirement() instanceof OperatorDefault && ((OperatorDefault<S>) root.getRequirement()).node != null) {
                String named = ((OperatorDefault<S>) root.getRequirement()).node;
                tree.recordPermission(canonical, new Permission<S>(named, false, source -> null, true));
            }
        }
        return node;
    }

    /** Records {@code label} as an Allium command named {@code canonical}, for {@code /help} and hiding. */
    void claim(String canonical, String label) {
        record(canonical, Collections.singletonList(label.toLowerCase(Locale.ROOT)));
    }

    private synchronized void record(String canonical, List<String> labels) {
        List<String> known = labelsByCanonical.get(canonical);
        if (known == null) {
            known = new ArrayList<String>();
            labelsByCanonical.put(canonical, known);
        }
        for (String label : labels) {
            if (!known.contains(label)) known.add(label);
            if (!canonicalByLabel.containsKey(label)) canonicalByLabel.put(label, canonical);
        }
    }

    /** Labels Allium wanted but found answered already, and which of its commands wanted each. */
    private final Map<String, String> takenLabels = new LinkedHashMap<String, String>();

    private synchronized void recordTaken(String label, String canonical) {
        if (!takenLabels.containsKey(label)) takenLabels.put(label, canonical);
    }

    /** Labels of Allium's that the game or another mod answers instead, each with the Allium command it belongs to. */
    public synchronized Map<String, String> takenLabels() {
        return Collections.unmodifiableMap(new LinkedHashMap<String, String>(takenLabels));
    }

    /** Every Allium command registered here, by its canonical name, in registration order. */
    public synchronized List<String> canonicalNames() {
        return Collections.unmodifiableList(new ArrayList<String>(labelsByCanonical.keySet()));
    }

    private synchronized void recordPermission(String canonical, Permission<S> permission) {
        permissionsByCanonical.put(canonical, permission);
    }

    /** The default of {@code node} where one of Allium's commands requires it, or null when none does. */
    synchronized Boolean defaultOf(String node) {
        for (Permission<S> permission : permissionsByCanonical.values()) {
            if (permission.node.equalsIgnoreCase(node)) return permission.defaultAllowed;
        }
        return null;
    }

    synchronized List<String> permissionNodes() {
        List<String> nodes = new ArrayList<>();
        for (Permission<S> permission : permissionsByCanonical.values()) nodes.add(permission.node);
        return nodes;
    }

    synchronized Permission<S> permissionOf(String label) {
        return permissionsByCanonical.get(canonicalOf(label));
    }

    /** The Allium command {@code label} runs ({@code tpa} for {@code tpask}), or null when it is not Allium's. */
    public synchronized String canonicalOf(String label) {
        return label == null ? null : canonicalByLabel.get(label.toLowerCase(Locale.ROOT));
    }

    /** Every label registered for an Allium command, namespaced ones included, first the {@code allium:} one. */
    public synchronized List<String> labelsOf(String canonical) {
        List<String> known = labelsByCanonical.get(canonical);
        return known == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(known));
    }

    static String bare(String label) {
        String lower = label.toLowerCase(Locale.ROOT);
        return lower.substring(lower.lastIndexOf(':') + 1);
    }

    /** A copy of {@code root} whose nodes that cannot run show the usage card (the root only when {@code cardOnRoot}). */
    private LiteralArgumentBuilder<S> withCards(LiteralArgumentBuilder<S> root, boolean cardOnRoot, NativeCommandPolicy.Family family) {
        LiteralArgumentBuilder<S> copy = LiteralArgumentBuilder.<S>literal(root.getLiteral()).requires(family.requirement(root.getRequirement()));
        if (root.getRedirect() != null) {
            copy.forward(root.getRedirect(), root.getRedirectModifier(), root.isFork());
        }
        if (root.getCommand() != null) {
            copy.executes(family.guard(root.getCommand()));
        } else if (cardOnRoot && root.getRedirect() == null) {
            copy.executes(new UsageCard<S>(this, family, Collections.<String>emptyList()));
        }
        List<String> path = new ArrayList<String>();
        for (CommandNode<S> child : root.getArguments()) copy.then(copyWithCards(child, path, family));
        return copy;
    }

    private CommandNode<S> copyWithCards(CommandNode<S> node, List<String> parentPath, NativeCommandPolicy.Family family) {
        List<String> path = new ArrayList<String>(parentPath);
        path.add(node.getUsageText());
        ArgumentBuilder<S, ?> builder = node.createBuilder();
        UsageCard<S> card = null;
        if (builder.getCommand() != null) {
            builder.executes(family.guard(builder.getCommand()));
        } else if (builder.getRedirect() == null) {
            card = new UsageCard<S>(this, family, path);
            builder.executes(card);
        }
        if (builder.getRedirect() == null) {
            for (CommandNode<S> child : node.getChildren()) builder.then(copyWithCards(child, path, family));
        }
        CommandNode<S> built = builder.build();
        if (card != null) card.node = built;
        return built;
    }

    /** Whether a node's command is a usage card rather than a form of the command. */
    static boolean isCard(CommandNode<?> node) {
        return node.getCommand() instanceof UsageCard;
    }

    /** Usage nodes Brigadier would show as a literal ({@code hide}) rather than an argument ({@code <name>}). */
    static boolean isLiteral(CommandNode<?> node) {
        return node instanceof LiteralCommandNode;
    }
}
