package codes.castled.allium.chat;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * CraftEngine replacement for Nexo's glyph transform: resolves {@code <glyph:name>} tags
 * and {@code :emoji:} shortcuts in components to CraftEngine image glyphs. Reflective
 * only (no CE classes linked from Allium's main source set), mirroring the Nexo path in
 * {@code ChatService.nexoGlyphs}; silently passes components through while CraftEngine
 * is absent or its images are not (yet) loaded.
 */
public final class CeGlyphs {

    private static final Pattern GLYPH_OR_EMOJI =
            Pattern.compile("<glyph:([a-zA-Z0-9_./-]+)>|:([a-zA-Z0-9_+-]{2,48}):");

    private static final Map<String, Optional<Component>> CACHE = new ConcurrentHashMap<>();

    private static boolean initialized;
    private static boolean available;
    private static Method byIdMethod;
    private static Method loadedImagesMethod;
    private static Method keyOfMethod;
    private static Method keyAsStringMethod;
    private static Method componentAtMethod;
    private static Method ceGsonSerialize;
    private static Object ceGsonInstance;

    private CeGlyphs() {}

    public static Component transform(Component input) {
        if (input == null || !init()) {
            return input;
        }
        return transformNode(input);
    }

    private static Component transformNode(Component node) {
        List<Component> children = node.children();
        List<Component> newChildren = null;
        if (!children.isEmpty()) {
            List<Component> mapped = new ArrayList<>(children.size());
            boolean changed = false;
            for (Component child : children) {
                Component transformed = transformNode(child);
                changed |= transformed != child;
                mapped.add(transformed);
            }
            if (changed) {
                newChildren = mapped;
            }
        }
        if (node instanceof TextComponent text) {
            Component replaced = replaceInText(text, newChildren);
            if (replaced != null) {
                return replaced;
            }
        }
        return newChildren == null ? node : node.children(newChildren);
    }

    private static Component replaceInText(TextComponent text, List<Component> transformedChildren) {
        String content = text.content();
        if (content.indexOf(':') < 0 && content.indexOf('<') < 0) {
            return null;
        }
        Matcher matcher = GLYPH_OR_EMOJI.matcher(content);
        if (!matcher.find()) {
            return null;
        }
        List<Component> parts = new ArrayList<>();
        int last = 0;
        boolean any = false;
        do {
            String name = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            Optional<Component> glyph = lookup(name);
            if (glyph.isEmpty()) {
                continue;
            }
            any = true;
            if (matcher.start() > last) {
                parts.add(Component.text(content.substring(last, matcher.start()), text.style()));
            }
            Component glyphComponent = glyph.get()
                    .style(glyph.get().style().merge(text.style(), Style.Merge.Strategy.IF_ABSENT_ON_TARGET));
            parts.add(glyphComponent);
            last = matcher.end();
        } while (matcher.find());
        if (!any) {
            return null;
        }
        if (last < content.length()) {
            parts.add(Component.text(content.substring(last), text.style()));
        }
        if (transformedChildren != null) {
            parts.addAll(transformedChildren);
        }
        Component result = Component.empty();
        for (Component part : parts) {
            result = result.append(part);
        }
        return result;
    }

    public static Optional<Component> lookup(String name) {
        return CACHE.computeIfAbsent(name, CeGlyphs::lookupUncached);
    }

    private static Optional<Component> lookupUncached(String name) {
        if (!init()) {
            return Optional.empty();
        }
        try {
            Object image = byId("sf:" + name);
            if (image == null) {
                image = searchByPath(name);
            }
            if (image == null) {
                return Optional.empty();
            }
            Object component = componentAtMethod.invoke(image, 0, 0);
            if (component instanceof Component c) {
                return Optional.of(c);
            }
            // CraftEngine shades Adventure under its own libraries package, so its
            // components are not instances of the server Adventure Component.
            // Bridge through JSON: CE's Gson serializer out, standard Adventure in.
            if (component != null && ceGsonSerialize != null) {
                try {
                    String json = (String) ceGsonSerialize.invoke(ceGsonInstance, component);
                    return Optional.of(net.kyori.adventure.text.serializer.json.JSONComponentSerializer.json().deserialize(json));
                } catch (ReflectiveOperationException | RuntimeException bridgeFailed) {
                    return Optional.empty();
                }
            }
            return Optional.empty();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return Optional.empty();
        }
    }

    private static Object byId(String id) throws ReflectiveOperationException {
        Object key = keyOfMethod.invoke(null, id);
        return byIdMethod.invoke(null, key);
    }

    private static Object searchByPath(String name) throws ReflectiveOperationException {
        Object loaded = loadedImagesMethod.invoke(null);
        if (!(loaded instanceof Map<?, ?> map)) {
            return null;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object key = entry.getKey();
            String asString = keyAsStringMethod.invoke(key).toString();
            String path = asString.substring(asString.indexOf(':') + 1);
            if (path.equals(name) || path.endsWith("/" + name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** Spigot-flavoured glyph component for Allium's legacy chat path, or null if unknown. */
    public static net.md_5.bungee.api.chat.BaseComponent legacyComponent(String name) {
        if (!init()) {
            return null;
        }
        Optional<Component> found = lookup(name);
        if (found.isEmpty() || !(found.get() instanceof TextComponent tc)) {
            return null;
        }
        var component = new net.md_5.bungee.api.chat.TextComponent(tc.content());
        if (tc.style().font() != null) {
            component.setFont(tc.style().font().asString());
        }
        if (tc.style().color() != null) {
            component.setColor(net.md_5.bungee.api.ChatColor.of("#" + String.format("%06x", tc.style().color().value())));
        } else {
            component.setColor(net.md_5.bungee.api.ChatColor.WHITE);
        }
        return component;
    }

    private static synchronized boolean init() {
        if (initialized) {
            return available;
        }
        Plugin ce = Bukkit.getPluginManager().getPlugin("CraftEngine");
        if (ce == null) {
            return false; // retry on next call; CE may load after Allium on a future boot order
        }
        initialized = true;
        try {
            ClassLoader loader = ce.getClass().getClassLoader();
            Class<?> imagesClass = Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineImages", false, loader);
            Class<?> keyClass = Class.forName("net.momirealms.craftengine.core.util.Key", false, loader);
            Class<?> imageClass = Class.forName("net.momirealms.craftengine.core.font.Image", false, loader);
            byIdMethod = imagesClass.getMethod("byId", keyClass);
            loadedImagesMethod = imagesClass.getMethod("loadedImages");
            keyOfMethod = keyClass.getMethod("of", String.class);
            keyAsStringMethod = keyClass.getMethod("asString");
            componentAtMethod = imageClass.getMethod("componentAt", int.class, int.class);
            try {
                Class<?> gsonClass = Class.forName(
                        "net.momirealms.craftengine.libraries.adventure.text.serializer.gson.GsonComponentSerializer", false, loader);
                Class<?> ceComponentClass = Class.forName(
                        "net.momirealms.craftengine.libraries.adventure.text.Component", false, loader);
                ceGsonInstance = gsonClass.getMethod("gson").invoke(null);
                ceGsonSerialize = ceGsonInstance.getClass().getMethod("serialize", ceComponentClass);
            } catch (ReflectiveOperationException | LinkageError bridgeUnavailable) {
                ceGsonSerialize = null;
                ceGsonInstance = null;
            }
            available = true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            available = false;
        }
        return available;
    }
}
