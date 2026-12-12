package codes.castled.allium.brigadier;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Lets {@code /commandspy} see the commands players run on Fabric and NeoForge, which have no event
 * for it: each command node's handler is wrapped so that, before it runs, the line the player typed
 * is shown to the operators spying. Handlers that are more than a plain Brigadier command (vanilla's
 * {@code /execute} and {@code /function} machinery) are left alone; the commands they run are still
 * seen. Called on the server thread only.
 */
public final class NativeCommandSpy {
    private static final Field COMMAND = commandField();

    private Object wrappedDispatcher;
    private int wrappedRoots = -1;
    private long tick;
    /** The last line each player was seen running, and in which tick, so one line forked over many targets shows once. */
    private final Map<UUID, String> lastInput = new HashMap<UUID, String>();
    private final Map<UUID, Long> lastTick = new HashMap<UUID, Long>();

    /** Wraps the server's command tree once it exists, and again after it is rebuilt ({@code /reload}). */
    public <S, P> void tick(NativePlatform<S, P> platform, S console) {
        tick++;
        if (COMMAND == null) return;
        CommandDispatcher<S> dispatcher = platform.commandDispatcher(console);
        if (dispatcher == null) return;
        int roots = dispatcher.getRoot().getChildren().size();
        if (dispatcher == wrappedDispatcher && roots == wrappedRoots) return;
        wrappedDispatcher = dispatcher;
        wrappedRoots = roots;
        wrap(dispatcher.getRoot(), platform, console, Collections.newSetFromMap(new IdentityHashMap<CommandNode<S>, Boolean>()));
    }

    /** Forgets a player who left. */
    public void forget(UUID player) {
        lastInput.remove(player);
        lastTick.remove(player);
    }

    static Class<?> implementation(Command<?> command) {
        return command instanceof Spying ? ((Spying<?, ?>) command).delegate.getClass() : command.getClass();
    }

    @SuppressWarnings("unchecked")
    private <S, P> void wrap(CommandNode<S> node, NativePlatform<S, P> platform, S console, Set<CommandNode<S>> seen) {
        if (!seen.add(node)) return;
        try {
            Object command = COMMAND.get(node);
            // Usage cards stand in for missing arguments; /help and registration tell them apart by type.
            if (command != null && !(command instanceof Spying) && !(command instanceof NativeCommandTree.UsageCard)
                    && plainCommand(command.getClass())) {
                COMMAND.set(node, new Spying<S, P>(this, (Command<S>) command, platform, console));
            }
        } catch (IllegalAccessException blocked) {
            return;
        }
        for (CommandNode<S> child : node.getChildren()) wrap(child, platform, console, seen);
    }

    /** Whether the handler is a Brigadier command and nothing else that the game might look for. */
    static boolean plainCommand(Class<?> type) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            for (Class<?> implemented : at.getInterfaces()) {
                if (implemented != Command.class) return false;
            }
        }
        return Command.class.isAssignableFrom(type);
    }

    <S, P> void observe(NativePlatform<S, P> platform, S console, CommandContext<S> context) {
        P issuer = platform.commandIssuer(context.getSource());
        if (issuer == null) return;
        UUID id = platform.id(issuer);
        String input = context.getInput();
        Long seenAt = lastTick.get(id);
        if (seenAt != null && seenAt == tick && input.equals(lastInput.get(id))) return;
        lastTick.put(id, tick);
        lastInput.put(id, input);
        NativePreferenceCommands.showCommandToSpies(platform, console, issuer, input);
    }

    private static final class Spying<S, P> implements Command<S> {
        private final NativeCommandSpy spy;
        private final Command<S> delegate;
        private final NativePlatform<S, P> platform;
        private final S console;

        Spying(NativeCommandSpy spy, Command<S> delegate, NativePlatform<S, P> platform, S console) {
            this.spy = spy;
            this.delegate = delegate;
            this.platform = platform;
            this.console = console;
        }

        @Override
        public int run(CommandContext<S> context) throws CommandSyntaxException {
            try {
                spy.observe(platform, console, context);
            } catch (RuntimeException failure) {
                System.err.println("[Allium] Command spy failed: " + failure);
            }
            return delegate.run(context);
        }
    }

    /** CommandNode's command field, made writable; null when this Java forbids it. */
    private static Field commandField() {
        try {
            for (Field field : CommandNode.class.getDeclaredFields()) {
                if (field.getType() == Command.class) {
                    field.setAccessible(true);
                    return field;
                }
            }
        } catch (RuntimeException blocked) {
            return null;
        }
        return null;
    }
}
