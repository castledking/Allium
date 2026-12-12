package codes.castled.allium.command;

import codes.castled.allium.command.spec.CommandSpec;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.AbstractMap;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Bridges Bukkit/Spigot/Paper {@link CommandMap} internals so disabled command families
 * yield their canonical labels, aliases, and {@code allium:<label>} forms cleanly, and refreshes
 * Brigadier/client command trees via {@code CraftServer#syncCommands()} and
 * {@link Player#updateCommands()}.
 *
 * <p>All reflective access is isolated inside {@link GuardedAccessor} with explicit diagnostics
 * on failure.
 */
public final class CommandMapBridge {

    public record AccessReport(
            String serverClass,
            String commandMapClass,
            String commandMapResolution,
            String knownCommandsResolution,
            boolean syncCommandsSupported,
            CommandMap commandMap,
            Map<String, Command> knownCommands
    ) {
    }

    private CommandMapBridge() {
    }

    /**
     * Unregisters Allium's ownership of the specified {@link CommandSpec} from the server's
     * {@link CommandMap}, promotes any shadowed plugin or vanilla command to the bare label,
     * synchronizes server Brigadier commands, and calls {@link Player#updateCommands()} for all
     * online players.
     *
     * @return true if the server's knownCommands map was accessed and updated
     */
    public static boolean yieldCommandFamily(Server server, Plugin plugin, CommandSpec spec) {
        return yieldCommandFamily(server, plugin, spec, msg -> {
            if (plugin != null && plugin.getLogger() != null) {
                plugin.getLogger().warning(msg);
            }
        });
    }

    public static boolean yieldCommandFamily(
            Server server,
            Plugin plugin,
            CommandSpec spec,
            Consumer<String> diagnosticLogger
    ) {
        AccessReport access = GuardedAccessor.inspectAndResolve(server, diagnosticLogger);
        if (access == null || access.commandMap() == null || access.knownCommands() == null) {
            return false;
        }

        Plugin owner = codes.castled.allium.PluginStart.bukkitPlugin(plugin);
        PluginCommand alliumCommand = owner instanceof JavaPlugin jp
                ? jp.getCommand(spec.canonicalName())
                : (plugin instanceof codes.castled.allium.PluginStart ps ? ps.getCommand(spec.canonicalName()) : null);
        yieldFromKnownCommands(access.knownCommands(), access.commandMap(), owner, alliumCommand, spec);
        GuardedAccessor.syncAndRefreshPlayerCommands(server, diagnosticLogger);
        return true;
    }

    /**
     * Inspects and reports how {@link CommandMap} and {@code knownCommands} are accessed on the
     * current server platform.
     */
    @Nullable
    public static AccessReport inspectPlatformAccess(Server server, Consumer<String> diagnosticLogger) {
        return GuardedAccessor.inspectAndResolve(server, diagnosticLogger);
    }

    /** Reads Paper's forwarding map one label at a time so an orphaned command cannot abort a scan. */
    public static Map<String, Command> readableCommands(Map<String, Command> source, Consumer<String> diagnosticLogger) {
        return new AbstractMap<>() {
            private final Set<Object> reported = ConcurrentHashMap.newKeySet();

            @Override
            public Command get(Object label) {
                if (label == null) return null;
                try {
                    Command command = source.get(label);
                    reported.remove(label);
                    return command;
                } catch (NullPointerException failure) {
                    boolean missingOwner = Arrays.stream(failure.getStackTrace()).anyMatch(frame ->
                            frame.getClassName().equals("io.papermc.paper.command.brigadier.APICommandMeta")
                                    && frame.getMethodName().equals("plugin"));
                    if (!missingOwner) throw failure;
                    if (reported.add(label)) {
                        diagnosticLogger.accept("Skipping /" + label + " because Paper cannot find its owning plugin.");
                    }
                    return null;
                }
            }

            @Override
            public boolean containsKey(Object label) {
                return get(label) != null;
            }

            @Override
            public boolean isEmpty() {
                return source.keySet().stream().noneMatch(label -> get(label) != null);
            }

            @Override
            public Set<Entry<String, Command>> entrySet() {
                Set<Entry<String, Command>> entries = new LinkedHashSet<>();
                // Paper's key spliterator reads Brigadier labels. Its iterator wraps command values.
                source.keySet().stream().forEach(label -> {
                    Command command = get(label);
                    if (command != null) entries.add(Map.entry(label, command));
                });
                return Collections.unmodifiableSet(entries);
            }
        };
    }

    @Nullable
    public static CommandMap resolveCommandMap(Server server) {
        AccessReport report = GuardedAccessor.inspectAndResolve(server, msg -> {});
        return report != null ? report.commandMap() : null;
    }

    /**
     * Resolves the server's {@link CommandMap} without requiring access to {@code knownCommands}.
     * Used by runtime lookups such as canonical muted-command identity resolution.
     */
    @Nullable
    public static CommandMap resolveCommandMapDirect(@Nullable Server server) {
        return GuardedAccessor.resolveCommandMapOnly(server);
    }

    /**
     * Returns the canonical identity object for a Bukkit {@link Command}:
     * for {@code VanillaCommandWrapper} instances (which wrap Mojang Brigadier root nodes),
     * unwraps {@code vanillaCommand} and follows {@code CommandNode#getRedirect()} so aliases
     * such as {@code /minecraft:tell -> /minecraft:msg} and {@code /tm -> /teammsg} resolve
     * to the same canonical command identity. For all other {@link Command}s (including
     * {@link PluginCommand} and custom commands), returns {@code command} itself.
     */
    @Nullable
    public static Object canonicalCommandIdentity(@Nullable Command command) {
        if (command == null) {
            return null;
        }
        try {
            Field nodeField = command.getClass().getField("vanillaCommand");
            Object node = nodeField.get(command);
            if (node != null) {
                Method getRedirect = node.getClass().getMethod("getRedirect");
                getRedirect.trySetAccessible();
                for (int depth = 0; depth < 8; depth++) {
                    Object redirect = getRedirect.invoke(node);
                    if (redirect == null || redirect == node) {
                        break;
                    }
                    node = redirect;
                }
                // Paper copyLiteral creates a distinct namespaced root, keeping its command
                // executor and argument children by reference. Root identity alone misses those
                // copies even though both labels execute the same command.
                return executableNodeIdentity(node);
            }
        } catch (ReflectiveOperationException ignored) {
            // Not a VanillaCommandWrapper; compare by Command instance identity below.
        }
        return command;
    }

    private static Object executableNodeIdentity(Object root) throws ReflectiveOperationException {
        Object node = root;
        for (int depth = 0; depth < 32; depth++) {
            Method getCommand;
            Method getChildren;
            try {
                getCommand = node.getClass().getMethod("getCommand");
                getChildren = node.getClass().getMethod("getChildren");
            } catch (NoSuchMethodException unavailable) {
                return node;
            }
            Object executable = getCommand.invoke(node);
            if (executable != null) {
                return executable;
            }
            Object childrenValue = getChildren.invoke(node);
            if (!(childrenValue instanceof Collection<?> children) || children.isEmpty()) {
                return node;
            }
            // Child labels choose a deterministic branch only; equivalence still compares the
            // resulting native executor/node by reference, never by its name.
            Object selected = null;
            String selectedName = null;
            for (Object child : children) {
                String name = String.valueOf(child.getClass().getMethod("getName").invoke(child));
                if (selected == null || name.compareTo(selectedName) < 0) {
                    selected = child;
                    selectedName = name;
                }
            }
            if (selected == node) {
                return root;
            }
            node = selected;
        }
        return root;
    }

    /** Startup diagnostic for missing default mute commands and split fallback identities. */
    public static void checkMutedCommandIdentities(CommandMap map, Collection<String> defaults,
                                                    Consumer<String> warning) {
        java.util.Set<String> checked = new java.util.HashSet<>();
        Map<String, Command> source = resolveKnownCommands(map);
        Map<String, Command> known = source == null ? null : readableCommands(source, ignored -> { });
        Set<Map.Entry<String, Command>> candidates = known == null ? Set.of() : known.entrySet();
        for (String entry : defaults) {
            String label = entry.trim().replaceFirst("^/", "").split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
            if (!checked.add(label)) continue;
            Command command = known == null ? map.getCommand(label) : known.get(label);
            if (command == null) {
                warning.accept("MUTED-COMMAND SELF-TEST: unresolved default label /" + label);
                continue;
            }
            String bare = label.substring(label.indexOf(':') + 1);
            if (known == null) {
                warning.accept("MUTED-COMMAND SELF-TEST: cannot inspect fallback labels for /" + label);
                continue;
            }
            for (var candidate : candidates) {
                if (!candidate.getKey().endsWith(":" + bare)) continue;
                Command other = candidate.getValue();
                // A plugin may legitimately shadow a vanilla label. Only compare the same owner.
                boolean sameOwner = command instanceof PluginIdentifiableCommand a
                        ? other instanceof PluginIdentifiableCommand b && a.getPlugin() == b.getPlugin()
                        : !(other instanceof PluginIdentifiableCommand) && command.getClass() == other.getClass();
                if (sameOwner && canonicalCommandIdentity(command) != canonicalCommandIdentity(other)) {
                    warning.accept("MUTED-COMMAND SELF-TEST: IDENTITY MISMATCH /" + label
                            + " and /" + candidate.getKey() + "; muted-command coverage may be incomplete!");
                }
            }
        }
    }

    @Nullable
    public static Map<String, Command> resolveKnownCommands(CommandMap commandMap) {
        return GuardedAccessor.resolveKnownCommandsOnly(commandMap, msg -> {});
    }

    /**
     * Gives {@code command} the bare {@code label} when the server's own {@code /version} holds it
     * as an alias, as Bukkit's does {@code /about}, or when nothing holds it. Another plugin's
     * command keeps the label, and so does any other server command.
     *
     * @return whether the label was taken over just now
     */
    public static boolean claimServerAlias(Server server, PluginCommand command, String label) {
        CommandMap map = resolveCommandMapDirect(server);
        Map<String, Command> known = map == null ? null : resolveKnownCommands(map);
        if (known == null || !claimServerAlias(known, command, label)) {
            return false;
        }
        GuardedAccessor.syncAndRefreshPlayerCommands(server, message -> {
            if (command.getPlugin() != null && command.getPlugin().getLogger() != null) {
                command.getPlugin().getLogger().warning(message);
            }
        });
        return true;
    }

    /** Map-level {@link #claimServerAlias(Server, PluginCommand, String)} (directly testable). */
    public static boolean claimServerAlias(Map<String, Command> knownCommands, Command command, String label) {
        String key = label.toLowerCase(Locale.ROOT);
        Command current = knownCommands.get(key);
        if (current == command || current instanceof PluginIdentifiableCommand
                || current != null && !"version".equalsIgnoreCase(current.getName())) {
            return false;
        }
        knownCommands.put(key, command);
        return true;
    }

    /**
     * What {@link #forceServerAlias} did: whether the command map could be reached, whether the label
     * moved just now, and the command that held it before (null when it was free).
     */
    public record AliasClaim(boolean reachable, boolean changed, @Nullable Command previous) {
    }

    /**
     * Points the bare {@code label} at {@code command} whoever holds it now, as
     * {@code force-register-core-command} does for {@code /core}, and resyncs the command tree when it
     * changed. Other plugins keep their own labels and their {@code plugin:label} forms.
     */
    public static AliasClaim forceServerAlias(Server server, PluginCommand command, String label) {
        CommandMap map = resolveCommandMapDirect(server);
        Map<String, Command> known = map == null ? null : resolveKnownCommands(map);
        if (known == null) {
            return new AliasClaim(false, false, null);
        }
        AliasClaim claim = forceServerAlias(known, command, label);
        if (claim.changed()) {
            GuardedAccessor.syncAndRefreshPlayerCommands(server, message -> {
                if (command.getPlugin() != null && command.getPlugin().getLogger() != null) {
                    command.getPlugin().getLogger().warning(message);
                }
            });
        }
        return claim;
    }

    /** Map-level {@link #forceServerAlias(Server, PluginCommand, String)} (directly testable). */
    public static AliasClaim forceServerAlias(Map<String, Command> knownCommands, Command command, String label) {
        String key = label.toLowerCase(Locale.ROOT);
        Command current = knownCommands.get(key);
        if (current == command) {
            return new AliasClaim(true, false, null);
        }
        knownCommands.put(key, command);
        return new AliasClaim(true, true, current);
    }

    /** Re-syncs Brigadier/client command trees after modifying {@code knownCommands}. */
    public static void syncCommands(Server server, Consumer<String> diagnosticLogger) {
        GuardedAccessor.syncAndRefreshPlayerCommands(server, diagnosticLogger);
    }

    /**
     * Pure map-level implementation of label yielding and fallback promotion (directly testable).
     */
    public static void yieldFromKnownCommands(
            Map<String, Command> knownCommands,
            @Nullable CommandMap commandMap,
            Plugin alliumPlugin,
            @Nullable Command alliumCommand,
            CommandSpec spec
    ) {
        for (String label : spec.allOwnedLabels()) {
            String key = label.toLowerCase(Locale.ROOT);
            Command current = knownCommands.get(key);
            if (isOwnedByPlugin(current, alliumPlugin, alliumCommand)) {
                knownCommands.remove(key);
            }
        }

        if (alliumCommand != null && commandMap != null) {
            alliumCommand.unregister(commandMap);
        }

        // If Allium shadowed another plugin's command (or vanilla command) during loadPlugins(),
        // promote the shadowed command to the bare label so the other plugin owns it immediately.
        for (String bareLabel : spec.bareLabels()) {
            String normalizedBare = bareLabel.toLowerCase(Locale.ROOT);
            if (!knownCommands.containsKey(normalizedBare)) {
                Command promoted = findShadowedFallback(knownCommands, alliumPlugin, alliumCommand, normalizedBare);
                if (promoted != null) {
                    knownCommands.put(normalizedBare, promoted);
                }
            }
        }
    }

    @Nullable
    private static Command findShadowedFallback(
            Map<String, Command> knownCommands,
            Plugin alliumPlugin,
            @Nullable Command alliumCommand,
            String bareLabel
    ) {
        String suffix = ":" + bareLabel;
        Command vanillaFallback = null;

        for (Map.Entry<String, Command> entry : readableCommands(knownCommands, ignored -> { }).entrySet()) {
            String key = entry.getKey();
            Command cmd = entry.getValue();
            if (key == null || cmd == null || isOwnedByPlugin(cmd, alliumPlugin, alliumCommand)) {
                continue;
            }
            String lowerKey = key.toLowerCase(Locale.ROOT);
            if (lowerKey.endsWith(suffix)) {
                if (lowerKey.startsWith("minecraft:") || lowerKey.startsWith("bukkit:") || lowerKey.startsWith("spigot:")) {
                    if (vanillaFallback == null) {
                        vanillaFallback = cmd;
                    }
                } else {
                    return cmd;
                }
            }
        }
        return vanillaFallback;
    }

    private static boolean isOwnedByPlugin(
            @Nullable Command command,
            Plugin alliumPlugin,
            @Nullable Command alliumCommand
    ) {
        if (command == null) {
            return false;
        }
        if (command == alliumCommand) {
            return true;
        }
        if (command instanceof PluginIdentifiableCommand pic) {
            return pic.getPlugin() == alliumPlugin;
        }
        return false;
    }

    /**
     * Single guarded reflective accessor for {@link CommandMap}, {@code knownCommands}, and
     * {@code syncCommands()}, emitting a clear diagnostic if any lookup fails.
     */
    private static final class GuardedAccessor {

        @Nullable
        static CommandMap resolveCommandMapOnly(@Nullable Server server) {
            CommandMapResolution resolved = resolveCommandMapWithMethod(server);
            return resolved != null ? resolved.commandMap() : null;
        }

        @Nullable
        private static CommandMapResolution resolveCommandMapWithMethod(@Nullable Server server) {
            if (server == null) {
                return null;
            }
            try {
                Method method = server.getClass().getMethod("getCommandMap");
                method.setAccessible(true);
                Object result = method.invoke(server);
                if (result instanceof CommandMap map) {
                    return new CommandMapResolution(map, "Server#getCommandMap()");
                }
            } catch (ReflectiveOperationException ignored) {
            }

            Class<?> current = server.getClass();
            while (current != null) {
                try {
                    Field field = current.getDeclaredField("commandMap");
                    field.setAccessible(true);
                    Object result = field.get(server);
                    if (result instanceof CommandMap map) {
                        return new CommandMapResolution(map, current.getName() + ".commandMap field");
                    }
                } catch (ReflectiveOperationException ignored) {
                }
                current = current.getSuperclass();
            }
            return null;
        }

        @Nullable
        static AccessReport inspectAndResolve(Server server, Consumer<String> diagnosticLogger) {
            if (server == null) {
                diagnosticLogger.accept("CommandMapBridge failed: Server instance is null.");
                return null;
            }

            CommandMapResolution cm = resolveCommandMapWithMethod(server);
            if (cm == null) {
                diagnosticLogger.accept("CommandMapBridge failed to access CommandMap on server class "
                        + server.getClass().getName() + "; disabled-commands cannot yield labels.");
                return null;
            }

            KnownCommandsResolution kc = resolveKnownCommandsWithMethod(cm.commandMap(), diagnosticLogger);
            if (kc == null) {
                return null;
            }

            boolean syncSupported = false;
            try {
                server.getClass().getMethod("syncCommands");
                syncSupported = true;
            } catch (NoSuchMethodException ignored) {
            }

            return new AccessReport(
                    server.getClass().getName(),
                    cm.commandMap().getClass().getName(),
                    cm.resolutionMethod(),
                    kc.resolutionMethod(),
                    syncSupported,
                    cm.commandMap(),
                    kc.knownCommands()
            );
        }

        @Nullable
        static Map<String, Command> resolveKnownCommandsOnly(CommandMap commandMap, Consumer<String> diagnosticLogger) {
            KnownCommandsResolution kc = resolveKnownCommandsWithMethod(commandMap, diagnosticLogger);
            return kc != null ? kc.knownCommands() : null;
        }

        @SuppressWarnings("unchecked")
        @Nullable
        private static KnownCommandsResolution resolveKnownCommandsWithMethod(
                CommandMap commandMap,
                Consumer<String> diagnosticLogger
        ) {
            if (commandMap == null) {
                return null;
            }
            // 1. Public getKnownCommands() method (Paper CommandMap / newer SimpleCommandMap)
            try {
                Method method = commandMap.getClass().getMethod("getKnownCommands");
                method.setAccessible(true);
                Object result = method.invoke(commandMap);
                if (result instanceof Map<?, ?> map) {
                    return new KnownCommandsResolution(
                            (Map<String, Command>) map,
                            commandMap.getClass().getSimpleName() + "#getKnownCommands()"
                    );
                }
            } catch (ReflectiveOperationException ignored) {
            }

            // 2. Protected/private knownCommands field on SimpleCommandMap hierarchy (Spigot 1.20)
            Class<?> current = commandMap.getClass();
            while (current != null) {
                try {
                    Field field = current.getDeclaredField("knownCommands");
                    field.setAccessible(true);
                    Object result = field.get(commandMap);
                    if (result instanceof Map<?, ?> map) {
                        return new KnownCommandsResolution(
                                (Map<String, Command>) map,
                                current.getName() + ".knownCommands field"
                        );
                    }
                } catch (ReflectiveOperationException ignored) {
                }
                if (current == SimpleCommandMap.class) {
                    break;
                }
                current = current.getSuperclass();
            }

            diagnosticLogger.accept("CommandMapBridge failed to access knownCommands on CommandMap class "
                    + commandMap.getClass().getName() + "; disabled-commands cannot yield labels.");
            return null;
        }

        static void syncAndRefreshPlayerCommands(Server server, Consumer<String> diagnosticLogger) {
            if (server == null) {
                return;
            }
            try {
                Method syncMethod = server.getClass().getMethod("syncCommands");
                syncMethod.setAccessible(true);
                syncMethod.invoke(server);
            } catch (NoSuchMethodException ignored) {
            } catch (ReflectiveOperationException e) {
                diagnosticLogger.accept("CommandMapBridge failed to invoke CraftServer#syncCommands() on "
                        + server.getClass().getName() + ": " + e.getMessage());
            }

            Collection<? extends Player> onlinePlayers = server.getOnlinePlayers();
            if (onlinePlayers != null) {
                for (Player player : onlinePlayers) {
                    if (player != null) {
                        try {
                            player.updateCommands();
                        } catch (Throwable t) {
                            diagnosticLogger.accept("CommandMapBridge failed to call updateCommands() for player "
                                    + player.getName() + ": " + t.getMessage());
                        }
                    }
                }
            }
        }

        private record CommandMapResolution(
                CommandMap commandMap,
                String resolutionMethod
        ) {
        }

        private record KnownCommandsResolution(
                Map<String, Command> knownCommands,
                String resolutionMethod
        ) {
        }
    }
}
