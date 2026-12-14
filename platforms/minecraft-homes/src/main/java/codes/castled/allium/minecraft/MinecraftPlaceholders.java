package codes.castled.allium.minecraft;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Optional Text Placeholder API shared by the mapped Fabric and NeoForge adapters. */
final class MinecraftPlaceholders {
    private static final String API_PACKAGE = "eu.pb4.placeholders.api.";
    private static boolean nicknameRegistered;

    private static final class Integration {
        private static final MinecraftPlaceholders HOOK = find();
    }

    private final Method context;
    private final Method parse;
    private final Method registry;

    private MinecraftPlaceholders(Method context, Method parse, Method registry) {
        this.context = context;
        this.parse = parse;
        this.registry = registry;
    }

    /** Whether Text Placeholder API is installed. */
    static boolean available() {
        return Integration.HOOK != null;
    }

    static List<String> ids() {
        MinecraftPlaceholders hook = Integration.HOOK;
        if (hook == null || hook.registry == null) return List.of();
        try {
            Map<?, ?> entries = (Map<?, ?>) hook.registry.invoke(null);
            return entries.keySet().stream().map(Object::toString).toList();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return List.of();
        }
    }

    static String expand(CommandSourceStack source, String template) {
        if (!hasToken(source, template) || Integration.HOOK == null) return template;
        Component input = Component.literal(template);
        Component output = Integration.HOOK.apply(source, input);
        return output == input ? template : output.getString();
    }

    static synchronized void registerNickname(Function<ServerPlayer, Component> nickname) {
        if (nicknameRegistered) return;
        try {
            Class<?> api = Class.forName(API_PACKAGE + "Placeholders");
            Method register = registration(api);
            Class<?>[] parameters = register.getParameterTypes();
            boolean modern = register.getName().equals("registerServer");
            Class<?> context = Class.forName(API_PACKAGE + (modern ? "ServerPlaceholderContext" : "PlaceholderContext"));
            Method player = context.getMethod(modern ? "serverPlayer" : "player");
            Class<?> result = Class.forName(API_PACKAGE + "PlaceholderResult");
            Method value = result.getMethod("value", Component.class);
            Object invalid = result.getMethod("invalid").invoke(null);
            Class<?> handler = parameters[1];
            Object provider = Proxy.newProxyInstance(handler.getClassLoader(), new Class<?>[]{handler},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "onPlaceholderRequest" -> player.invoke(args[0]) instanceof ServerPlayer target
                                ? value.invoke(null, nickname.apply(target)) : invalid;
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "%allium:nickname%";
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            register.invoke(null, nicknameId(parameters[0]), provider);
            nicknameRegistered = true;
        } catch (ClassNotFoundException absent) {
            // Text Placeholder API is optional.
        } catch (ReflectiveOperationException | LinkageError | RuntimeException incompatible) {
            System.err.println("[Allium] Could not register %allium:nickname%: " + incompatible);
        }
    }

    private static Method registration(Class<?> api) throws NoSuchMethodException {
        for (Method method : api.getMethods()) {
            if (method.getParameterCount() == 2
                    && (method.getName().equals("registerServer") || method.getName().equals("register"))) {
                return method;
            }
        }
        throw new NoSuchMethodException("Text Placeholder API registration");
    }

    private static Object nicknameId(Class<?> type) throws ReflectiveOperationException {
        try {
            return type.getConstructor(String.class, String.class).newInstance("allium", "nickname");
        } catch (NoSuchMethodException privateConstructor) {
            // Match the public identifier factory by signature across Minecraft mappings.
            for (Method method : type.getMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != type) continue;
                Class<?>[] parameters = method.getParameterTypes();
                if (parameters.length == 2 && parameters[0] == String.class && parameters[1] == String.class) {
                    return method.invoke(null, "allium", "nickname");
                }
            }
            throw privateConstructor;
        }
    }

    private static boolean hasToken(CommandSourceStack source, String text) {
        int start = text.indexOf('%');
        return source != null && start >= 0 && text.indexOf('%', start + 1) >= 0 && text.indexOf(':', start) >= 0;
    }

    private Component apply(CommandSourceStack source, Component input) {
        try {
            return (Component) parse.invoke(null, input, context.invoke(null, source));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unusable) {
            return input;
        }
    }

    private static MinecraftPlaceholders find() {
        try {
            Class<?> context = Class.forName(API_PACKAGE + "PlaceholderContext");
            Class<?> parser = Class.forName(API_PACKAGE + "Placeholders");
            Method factory;
            try {
                factory = context.getMethod("of", CommandSourceStack.class);
            } catch (NoSuchMethodException modernContext) {
                Class<?> serverContext = Class.forName(API_PACKAGE + "ServerPlaceholderContext");
                factory = serverContext.getMethod("of", CommandSourceStack.class);
            }
            return new MinecraftPlaceholders(factory, parser.getMethod("parseText", Component.class, context), registry(parser));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    private static Method registry(Class<?> api) {
        for (String name : List.of("getServerPlaceholders", "getPlaceholders")) {
            try {
                return api.getMethod(name);
            } catch (NoSuchMethodException absent) {
                // The registry has different names in Text Placeholder API 2.x and 3.x.
            }
        }
        return null;
    }
}
