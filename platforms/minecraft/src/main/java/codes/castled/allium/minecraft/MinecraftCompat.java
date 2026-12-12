package codes.castled.allium.minecraft;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.scores.PlayerTeam;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * The game members that moved between the versions one JAR runs on. The shared sources compile
 * against 26.1, so anything renamed or retyped since is reached here by reflection:
 * <ul>
 *   <li>26.2 moved the entity types to {@code EntityTypes} and team colours to {@code TeamColor}.</li>
 *   <li>26.4 dropped {@code Commands.LEVEL_*} and {@code Commands.getDispatcher()}, and
 *       {@code EntityArgument.player()} now returns a plain {@code ArgumentType}.</li>
 * </ul>
 * The NeoForge JAR also runs on 1.21.11, so nothing here may name a class newer than that.
 */
public final class MinecraftCompat implements MinecraftNativePlatform.GameCompat {
    /** Installed by the 26.x adapters with {@link MinecraftNativePlatform#useGameCompat}. */
    public static final MinecraftCompat INSTANCE = new MinecraftCompat();

    private MinecraftCompat() {}

    private static volatile CommandDispatcher<CommandSourceStack> registered;
    private static final Method GET_DISPATCHER = method(Commands.class, "getDispatcher");
    private static final Method PLAYER_ARGUMENT = method(EntityArgument.class, "player");

    /** The vanilla gamemaster (level 2) requirement on 26.1 and newer, or null on older games. */
    @SuppressWarnings("unchecked")
    public static Predicate<CommandSourceStack> gamemaster() {
        Object check = staticField(Commands.class, "LEVEL_GAMEMASTERS");
        if (check == null || check instanceof Integer) {
            try {
                Class<?> permissions = Class.forName("net.minecraft.server.permissions.Permissions");
                Object permission = permissions.getField("COMMANDS_GAMEMASTER").get(null);
                Class<?> require = Class.forName("net.minecraft.server.permissions.PermissionCheck$Require");
                Constructor<?> make = null;
                for (Constructor<?> constructor : require.getConstructors()) {
                    if (constructor.getParameterCount() == 1 && constructor.getParameterTypes()[0].isInstance(permission)) make = constructor;
                }
                if (make == null) return null;
                check = make.newInstance(permission);
            } catch (ReflectiveOperationException | LinkageError olderGame) {
                return null;
            }
        }
        for (Method has : Commands.class.getMethods()) {
            if (!has.getName().equals("hasPermission") || has.getParameterCount() != 1) continue;
            if (!has.getParameterTypes()[0].isInstance(check)) continue;
            try {
                Object predicate = has.invoke(null, check);
                if (predicate instanceof Predicate) return (Predicate<CommandSourceStack>) predicate;
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return null;
            }
        }
        return null;
    }

    /** {@code EntityArgument.player()}, whose return type changed in 26.4. */
    @SuppressWarnings("unchecked")
    public static ArgumentType<EntitySelector> playerArgument() {
        try {
            return (ArgumentType<EntitySelector>) PLAYER_ARGUMENT.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException failed) {
            throw new IllegalStateException("EntityArgument.player() is unavailable", failed);
        }
    }

    /** Keeps the dispatcher Allium registered into; 26.4 no longer hands it out once commands are built. */
    @Override
    public void registered(CommandDispatcher<CommandSourceStack> dispatcher) {
        registered = dispatcher;
    }

    /** The server's full command tree. */
    @Override
    @SuppressWarnings("unchecked")
    public CommandDispatcher<CommandSourceStack> dispatcher(MinecraftServer server) {
        if (GET_DISPATCHER != null) {
            try {
                return (CommandDispatcher<CommandSourceStack>) GET_DISPATCHER.invoke(server.getCommands());
            } catch (ReflectiveOperationException | RuntimeException fallBack) {
                // the registered tree below
            }
        }
        if (MinecraftCommandBoxes.active()) {
            CommandDispatcher<CommandSourceStack> settled = MinecraftCommandBoxes.settle(server);
            if (settled != null) return settled;
        }
        CommandDispatcher<CommandSourceStack> tree = registered;
        if (tree == null) throw new IllegalStateException("Allium's commands are not registered yet");
        return tree;
    }

    /** From 26.4 lines run through the server's parse box, which knows vanilla's argument types. */
    @Override
    public int execute(MinecraftServer server, CommandSourceStack source, String command)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        if (MinecraftCommandBoxes.active()) return MinecraftCommandBoxes.execute(server, source, command);
        return dispatcher(server).execute(command, source);
    }

    @Override
    public boolean parses(MinecraftServer server, CommandSourceStack source, String command) {
        if (MinecraftCommandBoxes.active()) return MinecraftCommandBoxes.parses(server, source, command);
        return MinecraftNativePlatform.GameCompat.super.parses(server, source, command);
    }

    @Override
    public EntityType<?> lightningBolt() {
        return entityType("LIGHTNING_BOLT");
    }

    /** A vanilla entity type by its field name ({@code LIGHTNING_BOLT}), from {@code EntityType} or, from 26.2, {@code EntityTypes}. */
    static EntityType<?> entityType(String field) {
        Object type = staticField(EntityType.class, field);
        if (!(type instanceof EntityType)) {
            try {
                type = staticField(Class.forName("net.minecraft.world.entity.EntityTypes"), field);
            } catch (ClassNotFoundException | LinkageError absent) {
                type = null;
            }
        }
        if (!(type instanceof EntityType)) throw new IllegalStateException("No entity type " + field);
        return (EntityType<?>) type;
    }

    /**
     * Colours a team by a chat colour name ({@code dark_aqua}): a {@code ChatFormatting} until 26.1,
     * an optional {@code TeamColor} from 26.2. Returns false for an unknown colour.
     */
    @Override
    public void teamColor(PlayerTeam team, String colour) {
        colourTeam(team, colour);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static boolean colourTeam(PlayerTeam team, String colour) {
        String constant = colour.toUpperCase(Locale.ROOT);
        for (Method set : PlayerTeam.class.getMethods()) {
            if (!set.getName().equals("setColor") || set.getParameterCount() != 1) continue;
            Class<?> parameter = set.getParameterTypes()[0];
            try {
                if (parameter.isEnum()) {
                    set.invoke(team, Enum.valueOf((Class<? extends Enum>) parameter, constant));
                    return true;
                }
                if (parameter == Optional.class) {
                    Class<? extends Enum> teamColor = (Class<? extends Enum>) Class.forName("net.minecraft.world.scores.TeamColor");
                    set.invoke(team, Optional.of(Enum.valueOf(teamColor, constant)));
                    return true;
                }
            } catch (IllegalArgumentException unknownColour) {
                return false;
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                // try the next setColor
            }
        }
        return false;
    }

    static Method method(Class<?> owner, String name, Class<?>... parameters) {
        try {
            return owner.getMethod(name, parameters);
        } catch (NoSuchMethodException | LinkageError absent) {
            return null;
        }
    }

    private static Object staticField(Class<?> owner, String name) {
        try {
            Field field = owner.getField(name);
            return field.get(null);
        } catch (ReflectiveOperationException | LinkageError absent) {
            return null;
        }
    }
}
