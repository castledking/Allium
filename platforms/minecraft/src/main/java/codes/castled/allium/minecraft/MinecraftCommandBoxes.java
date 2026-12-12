package codes.castled.allium.minecraft;

import codes.castled.allium.brigadier.NativeCommandTree;
import codes.castled.allium.brigadier.NativeHide;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.ContextChain;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.serialization.MapCodec;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.permissions.PermissionSetSupplier;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * Minecraft 26.4 copies the command tree into two boxes once every mod has registered: one parses and
 * runs commands, the other completes them and builds each player's command list. The copies take only
 * vanilla kinds: {@code PermissionProviderCheck} requirements (or Fabric's permission predicates),
 * vanilla argument types and server-side suggestion wrappers. Allium's tree is built from Brigadier's
 * own kinds, so {@link #prepare} converts every node right after Allium registers, and {@link #settle}
 * gives the original tree its own requirements, types, suggestions and commands back once the server
 * has made its copies. Everything Allium does with the tree afterwards (help, hide.yml, the command
 * spy, aliases) keeps working on that original.
 *
 * <p>The copies hold bridges that read each original node's live requirement and command, so a
 * hide.yml rule or command spy installed on the original still decides in the copies. On Fabric the
 * bridge sees who is asking through Fabric's permission API. NeoForge supplies a permission set,
 * which is sufficient for vanilla operator checks and disabled families. Player-specific conditions
 * such as LuckPerms grants and Hide groups still run against the source at execution.
 *
 * <p>On older games, which have no command boxes, none of this runs.
 */
public final class MinecraftCommandBoxes {
    private static final boolean ACTIVE = present("net.minecraft.commands.CommandBox");
    private static final Predicate<?> DEFAULT_REQUIREMENT = LiteralArgumentBuilder.literal("allium").getRequirement();
    private static final Object LOCK = new Object();

    private static Pending pending;
    private static CommandDispatcher<CommandSourceStack> live;
    private static Object settledCommands;
    private static volatile Kinds kinds;

    private MinecraftCommandBoxes() {}

    /** Whether this game builds command boxes (26.4 and newer). */
    public static boolean active() {
        return ACTIVE;
    }

    /** A tree registered but not yet copied by the server, and how to give its nodes back. */
    private static final class Pending {
        final CommandDispatcher<CommandSourceStack> dispatcher;
        final List<Runnable> restores;

        Pending(CommandDispatcher<CommandSourceStack> dispatcher, List<Runnable> restores) {
            this.dispatcher = dispatcher;
            this.restores = restores;
        }
    }

    /**
     * Converts every node of the tree for 26.4's command boxes. Called at the end of Allium's own
     * registration, after vanilla and any mod that registered first.
     */
    public static void prepare(CommandDispatcher<CommandSourceStack> dispatcher) {
        if (!ACTIVE) return;
        List<Runnable> restores = new ArrayList<Runnable>();
        try {
            Kinds found = kinds();
            Set<CommandNode<CommandSourceStack>> seen =
                    Collections.newSetFromMap(new IdentityHashMap<CommandNode<CommandSourceStack>, Boolean>());
            for (CommandNode<CommandSourceStack> root : dispatcher.getRoot().getChildren()) {
                convert(root, found, restores, seen);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failed) {
            System.err.println("[Allium] Could not prepare commands for this Minecraft version: " + failed);
            failed.printStackTrace();
        }
        synchronized (LOCK) {
            pending = new Pending(dispatcher, restores);
        }
    }

    /**
     * The tree the server's current command boxes were copied from, with its own kinds back. Restores a
     * newly registered tree only once the server runs its copies, since {@code /reload} registers on a
     * worker thread and copies right after.
     */
    public static CommandDispatcher<CommandSourceStack> settle(MinecraftServer server) {
        synchronized (LOCK) {
            if (pending != null && server != null) {
                Object commands = server.getCommands();
                if (commands != null && commands != settledCommands) {
                    for (Runnable restore : pending.restores) {
                        try {
                            restore.run();
                        } catch (RuntimeException failed) {
                            System.err.println("[Allium] Could not restore a command node: " + failed);
                        }
                    }
                    live = pending.dispatcher;
                    settledCommands = commands;
                    pending = null;
                }
            }
            return live;
        }
    }

    // -- Running and parsing outside the tree --

    /**
     * Runs a command line as the source right away, as {@code CommandDispatcher.execute} did: parsed by the
     * server's parse box, then run in place. The game's own entry point would queue a line started from
     * inside another command until that command finished, and callers here read the result.
     */
    public static int execute(MinecraftServer server, CommandSourceStack source, String command)
            throws CommandSyntaxException {
        return chain(server, source, command).executeAll(source, (context, success, result) -> {});
    }

    /** Whether the command line parses completely for the source, through the server's parse box. */
    public static boolean parses(MinecraftServer server, CommandSourceStack source, String command) {
        try {
            chain(server, source, command);
            return true;
        } catch (CommandSyntaxException refused) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static ContextChain<CommandSourceStack> chain(MinecraftServer server, CommandSourceStack source, String command)
            throws CommandSyntaxException {
        String line = command.startsWith("/") ? command.substring(1) : command;
        try {
            Kinds found = kinds();
            Object box = found.parseBox.invoke(server.getCommands());
            Object result = found.parse.invoke(box, line, found.parseContextOf.invoke(null, source));
            return (ContextChain<CommandSourceStack>) found.unpack.invoke(result);
        } catch (InvocationTargetException refused) {
            if (refused.getCause() instanceof CommandSyntaxException) throw (CommandSyntaxException) refused.getCause();
            throw new IllegalStateException("Could not parse /" + line, refused.getCause());
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            throw new IllegalStateException("Could not parse /" + line, unavailable);
        }
    }

    // -- Conversion --

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void convert(CommandNode<CommandSourceStack> node, Kinds found, List<Runnable> restores,
                                Set<CommandNode<CommandSourceStack>> seen) throws ReflectiveOperationException {
        if (!seen.add(node)) return;
        for (CommandNode<CommandSourceStack> child : node.getChildren()) convert(child, found, restores, seen);

        final Predicate<CommandSourceStack> requirement = node.getRequirement();
        if (node instanceof LiteralCommandNode || !found.acceptable(requirement)) {
            Bridge bridge = new Bridge(node, requirement);
            Predicate<?> installed = found.requirement(bridge);
            bridge.installed = installed;
            set(found.requirementField, node, installed);
            restores.add(() -> set(found.requirementField, node, requirement));
        }

        final Command<CommandSourceStack> command = node.getCommand();
        if (command != null && plainCommand(command.getClass())) {
            set(found.commandField, node, new Live(node, command, !found.fabric));
            restores.add(() -> set(found.commandField, node, command));
        }

        if (node instanceof ArgumentCommandNode) {
            ArgumentCommandNode<CommandSourceStack, ?> argument = (ArgumentCommandNode<CommandSourceStack, ?>) node;
            final ArgumentType<?> type = argument.getType();
            ArgumentType<?> vanilla = found.argument(type);
            if (vanilla != type) {
                set(found.typeField, node, vanilla);
                restores.add(() -> set(found.typeField, node, type));
            }
            final SuggestionProvider<CommandSourceStack> suggestions = argument.getCustomSuggestions();
            if (suggestions != null && !found.vanillaSuggestion.isInstance(suggestions)) {
                set(found.suggestionsField, node, found.suggestion(suggestions));
                restores.add(() -> set(found.suggestionsField, node, suggestions));
            }
        }
    }

    private static void set(Field field, Object node, Object value) {
        try {
            field.set(node, value);
        } catch (IllegalAccessException blocked) {
            throw new IllegalStateException("Cannot change " + field.getName() + " on a command node", blocked);
        }
    }

    /** A handler the game may look for by type (an {@code /execute} or {@code /function} executor) is left alone. */
    static boolean plainCommand(Class<?> type) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            for (Class<?> implemented : at.getInterfaces()) {
                if (implemented != Command.class) return false;
            }
        }
        return Command.class.isAssignableFrom(type);
    }

    // -- Bridges --

    /** Stands in for one node's requirement in the copies and asks the original node's live one. */
    static final class Bridge {
        final CommandNode<CommandSourceStack> node;
        final Predicate<CommandSourceStack> own;
        volatile Predicate<?> installed;

        Bridge(CommandNode<CommandSourceStack> node, Predicate<CommandSourceStack> own) {
            this.node = node;
            this.own = own;
        }

        /** The original node's requirement now: its own until the tree is settled, then whatever wraps it. */
        Predicate<CommandSourceStack> live() {
            Predicate<CommandSourceStack> now = node.getRequirement();
            return now == installed ? own : now;
        }

        boolean allows(CommandSourceStack source) {
            return live().test(source);
        }

        /** Fabric: any context the copies test, from a command source to a player's suggestion context. */
        boolean test(Object context) {
            CommandSourceStack source = Sources.of(context);
            if (source != null) return allows(source);
            return withoutSource(context);
        }

        /**
         * No player or command source behind the context (a function being compiled, or the check for
         * commands that need permission at all): the node's own vanilla check where it has one, else allowed.
         */
        @SuppressWarnings({"unchecked", "rawtypes"})
        boolean withoutSource(Object context) {
            Predicate<CommandSourceStack> base = NativeCommandTree.enabledRequirement(NativeHide.unwrap(live()));
            if (base == null) return false;
            if (base == DEFAULT_REQUIREMENT) return true;
            if (base instanceof PermissionProviderCheck) {
                return !(context instanceof PermissionSetSupplier) || ((Predicate) base).test(context);
            }
            Kinds found = kinds;
            if (found != null && found.fabricCheck != null && found.fabricCheck.isInstance(base)) {
                return ((Predicate) base).test(context);
            }
            return true;
        }

        /** NeoForge: only the permission set reaches a requirement; Allium's own checks wait for the command to run. */
        boolean check(PermissionSet permissions) {
            Predicate<CommandSourceStack> base = NativeCommandTree.enabledRequirement(NativeHide.unwrap(live()));
            if (base == null) return false;
            if (base instanceof PermissionProviderCheck) return ((PermissionProviderCheck<?>) base).test().check(permissions);
            return true;
        }
    }

    /** The vanilla permission check that carries a bridge where Fabric's permission API is absent. */
    static final class BridgeCheck implements PermissionCheck {
        final Bridge bridge;

        BridgeCheck(Bridge bridge) {
            this.bridge = bridge;
        }

        @Override
        public boolean check(PermissionSet permissions) {
            return bridge.check(permissions);
        }

        @Override
        public MapCodec<? extends PermissionCheck> codec() {
            return MapCodec.unit(this);
        }

        @Override
        public String toString() {
            return "Allium requirement of " + bridge.node.getName();
        }
    }

    /** Stands in for one node's command in the copies and runs the original node's live command. */
    static final class Live implements Command<CommandSourceStack> {
        private final CommandNode<CommandSourceStack> node;
        private final Command<CommandSourceStack> own;
        private final boolean guard;

        Live(CommandNode<CommandSourceStack> node, Command<CommandSourceStack> own, boolean guard) {
            this.node = node;
            this.own = own;
            this.guard = guard;
        }

        @Override
        public int run(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
            if (guard) {
                for (ParsedCommandNode<CommandSourceStack> parsed : context.getNodes()) {
                    Bridge bridge = bridgeOf(parsed.getNode().getRequirement());
                    if (bridge != null && !bridge.allows(context.getSource())) {
                        throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create();
                    }
                }
            }
            Command<CommandSourceStack> now = node.getCommand();
            return (now == this ? own : now).run(context);
        }

        private static Bridge bridgeOf(Predicate<?> requirement) {
            if (!(requirement instanceof PermissionProviderCheck)) return null;
            PermissionCheck check = ((PermissionProviderCheck<?>) requirement).test();
            return check instanceof BridgeCheck ? ((BridgeCheck) check).bridge : null;
        }
    }

    // -- Who is asking --

    /**
     * The command source behind a Fabric permission context or its owner. A parse or suggestion context
     * lives for one command line or one command list, so the last one is remembered while its tree is
     * walked; an entity's own permission context lives as long as the entity, so it never is.
     */
    static final class Sources {
        private static volatile Object[] last;

        static CommandSourceStack of(Object context) {
            if (context instanceof CommandSourceStack) return (CommandSourceStack) context;
            if (context == null) return null;
            Object[] remembered = last;
            if (remembered != null && remembered[0] == context) return (CommandSourceStack) remembered[1];
            CommandSourceStack source = find(context);
            Kinds found = kinds;
            if (found != null && found.permissionContext != null && !found.permissionContext.isInstance(context)) {
                last = new Object[]{context, source};
            }
            return source;
        }

        private static CommandSourceStack find(Object context) {
            Kinds found = kinds;
            if (found == null || found.permissionContext == null) return null;
            try {
                Object permissions = context;
                if (found.contextOwner != null && found.contextOwner.isInstance(context)) {
                    permissions = found.getPermissionContext.invoke(context);
                }
                if (!found.permissionContext.isInstance(permissions)) return null;
                Object source = found.contextGet.invoke(permissions, found.sourceKey);
                if (source instanceof CommandSourceStack) return (CommandSourceStack) source;
                Object entity = found.contextGet.invoke(permissions, found.entityKey);
                if (entity instanceof ServerPlayer) return ((ServerPlayer) entity).createCommandSourceStack();
            } catch (ReflectiveOperationException | RuntimeException unknown) {
                return null;
            }
            return null;
        }
    }

    // -- The game's kinds, found by name since Allium compiles against an older game --

    private static Kinds kinds() throws ReflectiveOperationException {
        Kinds found = kinds;
        if (found == null) {
            synchronized (LOCK) {
                found = kinds;
                if (found == null) kinds = found = new Kinds();
            }
        }
        return found;
    }

    static final class Kinds {
        final Field requirementField = brigadierField(CommandNode.class, "requirement");
        final Field commandField = brigadierField(CommandNode.class, "command");
        final Field typeField = brigadierField(ArgumentCommandNode.class, "type");
        final Field suggestionsField = brigadierField(ArgumentCommandNode.class, "customSuggestions");

        final Class<?> vanillaArgument = Class.forName("net.minecraft.commands.arguments.SerializableArgument$BrigadierWrapper");
        final Class<?> vanillaSuggestion = Class.forName("net.minecraft.commands.suggestions.CustomSuggestion$BrigadierWrapper");
        final Class<?> serverOnlySuggestion = Class.forName("net.minecraft.commands.suggestions.ServerOnlyCustomSuggestion");
        final Method serverOnly = Class.forName("net.minecraft.commands.suggestions.SuggestionProviders")
                .getMethod("serverOnly", serverOnlySuggestion);
        final Method word = vanilla("StringArgument", "word");
        final Method quoted = vanilla("StringArgument", "string");
        final Method greedy = vanilla("StringArgument", "greedyString");
        final Method integer = vanilla("IntegerArgument", "integer", int.class, int.class);
        final Method longArg = vanilla("LongArgument", "longArg", long.class, long.class);
        final Method doubleArg = vanilla("DoubleArgument", "doubleArg", double.class, double.class);
        final Method floatArg = vanilla("FloatArgument", "floatArg", float.class, float.class);
        final Method bool = vanilla("BooleanArgument", "bool");

        final Method parseBox = net.minecraft.commands.Commands.class.getMethod("parseBox");
        final Class<?> parseContext = Class.forName("net.minecraft.commands.ParseContext");
        final Method parseContextOf = parseContext.getMethod("of", CommandSourceStack.class);
        final Method parse = Class.forName("net.minecraft.commands.ParseBox").getMethod("parse", String.class, parseContext);
        final Method unpack = Class.forName("net.minecraft.commands.ParseBox$Result").getMethod("unpack");

        /** Fabric's permission API, when installed. */
        final boolean fabric;
        final Class<?> fabricCheck = optional("net.fabricmc.fabric.impl.permission.FabricPermissionCommandCheck");
        final Constructor<?> fabricCheckConstructor;
        final Method fabricCustom;
        final Class<?> contextOwner = optional("net.fabricmc.fabric.api.permission.v1.PermissionContextOwner");
        final Method getPermissionContext;
        final Class<?> permissionContext = optional("net.fabricmc.fabric.api.permission.v1.PermissionContext");
        final Method contextGet;
        final Object sourceKey;
        final Object entityKey;

        Kinds() throws ReflectiveOperationException {
            Class<?> predicates = optional("net.fabricmc.fabric.api.permission.v1.PermissionPredicates");
            Method custom = null;
            if (predicates != null) {
                for (Method method : predicates.getMethods()) {
                    if (method.getName().equals("custom") && method.getParameterCount() == 2) custom = method;
                }
            }
            Constructor<?> constructor = null;
            if (fabricCheck != null) {
                try {
                    constructor = fabricCheck.getConstructor(Predicate.class, Predicate.class);
                } catch (NoSuchMethodException changed) {
                    constructor = null;
                }
            }
            Method owner = contextOwner == null ? null : contextOwner.getMethod("getPermissionContext");
            Method get = null;
            Object source = null;
            Object entity = null;
            if (permissionContext != null) {
                for (Method method : permissionContext.getMethods()) {
                    if (method.getName().equals("get") && method.getParameterCount() == 1) get = method;
                }
                source = permissionContext.getField("COMMAND_SOURCE_STACK").get(null);
                entity = permissionContext.getField("ENTITY").get(null);
            }
            fabricCustom = custom;
            fabricCheckConstructor = constructor;
            getPermissionContext = owner;
            contextGet = get;
            sourceKey = source;
            entityKey = entity;
            fabric = (constructor != null || custom != null) && owner != null && get != null;
        }

        boolean acceptable(Predicate<?> requirement) {
            return requirement == DEFAULT_REQUIREMENT || requirement instanceof PermissionProviderCheck
                    || fabricCheck != null && fabricCheck.isInstance(requirement);
        }

        /** The kind the copies accept, carrying the bridge. */
        Predicate<?> requirement(final Bridge bridge) throws ReflectiveOperationException {
            if (fabric) {
                Predicate<Object> asks = bridge::test;
                if (fabricCheckConstructor != null) return (Predicate<?>) fabricCheckConstructor.newInstance(asks, asks);
                return (Predicate<?>) fabricCustom.invoke(null, asks, true);
            }
            return new PermissionProviderCheck<PermissionSetSupplier>(new BridgeCheck(bridge));
        }

        ArgumentType<?> argument(ArgumentType<?> type) throws ReflectiveOperationException {
            if (vanillaArgument.isInstance(type)) return type;
            if (type instanceof StringArgumentType) {
                switch (((StringArgumentType) type).getType()) {
                    case SINGLE_WORD: return (ArgumentType<?>) word.invoke(null);
                    case QUOTABLE_PHRASE: return (ArgumentType<?>) quoted.invoke(null);
                    default: return (ArgumentType<?>) greedy.invoke(null);
                }
            }
            if (type instanceof IntegerArgumentType && integer != null) {
                IntegerArgumentType bounded = (IntegerArgumentType) type;
                return (ArgumentType<?>) integer.invoke(null, bounded.getMinimum(), bounded.getMaximum());
            }
            if (type instanceof LongArgumentType && longArg != null) {
                LongArgumentType bounded = (LongArgumentType) type;
                return (ArgumentType<?>) longArg.invoke(null, bounded.getMinimum(), bounded.getMaximum());
            }
            if (type instanceof DoubleArgumentType && doubleArg != null) {
                DoubleArgumentType bounded = (DoubleArgumentType) type;
                return (ArgumentType<?>) doubleArg.invoke(null, bounded.getMinimum(), bounded.getMaximum());
            }
            if (type instanceof FloatArgumentType && floatArg != null) {
                FloatArgumentType bounded = (FloatArgumentType) type;
                return (ArgumentType<?>) floatArg.invoke(null, bounded.getMinimum(), bounded.getMaximum());
            }
            if (type instanceof BoolArgumentType && bool != null) return (ArgumentType<?>) bool.invoke(null);
            return type;
        }

        /** A server-side suggestion that runs Allium's provider for the asking player. */
        Object suggestion(final SuggestionProvider<CommandSourceStack> provider) throws ReflectiveOperationException {
            InvocationHandler handler = (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        default: return "Allium suggestions";
                    }
                }
                if (method.getName().equals("generate") && args != null && args.length == 3) {
                    return suggest(provider, (MinecraftServer) args[0], (CommandContext<?>) args[1], (SuggestionsBuilder) args[2]);
                }
                if (method.isDefault()) return InvocationHandler.invokeDefault(proxy, method, args);
                throw new UnsupportedOperationException(method.getName());
            };
            Object serverOnlyProxy = Proxy.newProxyInstance(serverOnlySuggestion.getClassLoader(),
                    new Class<?>[]{serverOnlySuggestion}, handler);
            return serverOnly.invoke(null, serverOnlyProxy);
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static CompletableFuture<Suggestions> suggest(SuggestionProvider<CommandSourceStack> provider, MinecraftServer server,
                                                              CommandContext<?> context, SuggestionsBuilder builder)
                throws CommandSyntaxException {
            CommandSourceStack source = Sources.of(context.getSource());
            if (source == null) source = suggestingPlayer(context.getSource());
            if (source == null) source = server.createCommandSourceStack();
            return provider.getSuggestions((CommandContext<CommandSourceStack>) ((CommandContext) context).copyFor(source), builder);
        }

        /** Without Fabric's API: the player a vanilla suggestion context belongs to. */
        private static CommandSourceStack suggestingPlayer(Object context) {
            try {
                Object entity = context.getClass().getMethod("entity").invoke(context);
                return entity instanceof ServerPlayer ? ((ServerPlayer) entity).createCommandSourceStack() : null;
            } catch (ReflectiveOperationException | RuntimeException none) {
                return null;
            }
        }

        private static Method vanilla(String type, String name, Class<?>... parameters) {
            try {
                return Class.forName("net.minecraft.commands.arguments." + type).getMethod(name, parameters);
            } catch (ReflectiveOperationException | LinkageError absent) {
                return null;
            }
        }

        private static Class<?> optional(String name) {
            try {
                return Class.forName(name);
            } catch (ClassNotFoundException | LinkageError absent) {
                return null;
            }
        }

        private static Field brigadierField(Class<?> owner, String name) throws NoSuchFieldException {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }
    }

    private static boolean present(String name) {
        try {
            Class.forName(name, false, MinecraftCommandBoxes.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }
}
