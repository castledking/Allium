package codes.castled.allium.chat;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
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
            Pattern.compile("<glyph:([a-zA-Z0-9_./-]+)>|<shift:(-?\\d+)>|:([a-zA-Z0-9_+-]{2,48}):");

    private static final Map<String, Optional<Component>> CACHE = new ConcurrentHashMap<>();

    /**
     * Nexo-style animated GIF emojis: name -> {frameCount, frameAdvancePx}. Frame chars
     * live at U+E000+i in font {@code nexo:gifs/<name>} (strip textures carry per-frame
     * sentinel marker pixels; the pack's gif text shader shows only the current frame).
     * The pullback char at U+E000+frameCount has advance -(frameAdvance+1) in the font.
     * Generated from the Nexo gif font definitions in the pruned Nexo pack.
     */
    private static final Map<String, int[]> ANIMATED_GIFS = new HashMap<>();
    static {
        ANIMATED_GIFS.put("bee_spin", new int[]{50, 11});
        ANIMATED_GIFS.put("bubbles", new int[]{70, 11});
        ANIMATED_GIFS.put("catjam", new int[]{158, 11});
        ANIMATED_GIFS.put("catkiss", new int[]{51, 11});
        ANIMATED_GIFS.put("catyes", new int[]{5, 11});
        ANIMATED_GIFS.put("clap", new int[]{2, 11});
        ANIMATED_GIFS.put("donowall", new int[]{227, 11});
        ANIMATED_GIFS.put("evil", new int[]{17, 15});
        ANIMATED_GIFS.put("evilcat", new int[]{11, 11});
        ANIMATED_GIFS.put("flame", new int[]{31, 11});
        ANIMATED_GIFS.put("gg", new int[]{7, 11});
        ANIMATED_GIFS.put("hi", new int[]{8, 16});
        ANIMATED_GIFS.put("high_voltage", new int[]{42, 11});
        ANIMATED_GIFS.put("lol", new int[]{40, 20});
        ANIMATED_GIFS.put("nahh", new int[]{24, 14});
        ANIMATED_GIFS.put("nod", new int[]{16, 11});
        ANIMATED_GIFS.put("noooo", new int[]{6, 12});
        ANIMATED_GIFS.put("oceanwave", new int[]{12, 11});
        ANIMATED_GIFS.put("pacman", new int[]{11, 11});
        ANIMATED_GIFS.put("patron_crown_1", new int[]{5, 11});
        ANIMATED_GIFS.put("patron_crown_2", new int[]{5, 11});
        ANIMATED_GIFS.put("patron_crown_3", new int[]{10, 11});
        ANIMATED_GIFS.put("patron_crown_4", new int[]{12, 11});
        ANIMATED_GIFS.put("patron_crown_5", new int[]{14, 11});
        ANIMATED_GIFS.put("pepejam", new int[]{8, 11});
        ANIMATED_GIFS.put("popcat", new int[]{2, 11});
        ANIMATED_GIFS.put("ragey", new int[]{119, 15});
        ANIMATED_GIFS.put("sparkle", new int[]{72, 11});
        ANIMATED_GIFS.put("sunny", new int[]{39, 11});
        ANIMATED_GIFS.put("sussy", new int[]{163, 11});
        ANIMATED_GIFS.put("tornado", new int[]{60, 11});
        ANIMATED_GIFS.put("verity", new int[]{19, 11});
        ANIMATED_GIFS.put("waytoodank", new int[]{73, 11});
        ANIMATED_GIFS.put("where", new int[]{100, 11});
    }

    private static Component animatedGifComponent(String name, int frames, int advance) {
        net.kyori.adventure.key.Key font = net.kyori.adventure.key.Key.key("nexo:gifs/" + name);
        net.kyori.adventure.text.format.TextColor sentinel = net.kyori.adventure.text.format.TextColor.color(0xFEFEFE);
        Component result = Component.empty();
        for (int i = 0; i < frames; i++) {
            Component frame = Component.text(new String(Character.toChars(0xE000 + i))).font(font).color(sentinel);
            // TAB name prefixes wrap the crown in <shadow:...>; a transparent shadow
            // colour stops the stack inheriting it (visible smear over the glyph).
            frame = frame.style(withShadow(frame.style(), net.kyori.adventure.text.format.TextColor.color(0x00000000)));
            result = result.append(frame);
            if (i < frames - 1) {
                // Shifts must use the dedicated nexo:shift font directly: advances
                // from the gif font's reference provider are not merged by vanilla.
                result = result.append(shiftChars(net.kyori.adventure.key.Key.key("nexo:shift"), -advance));
            }
        }
        return result;
    }

    /** Binary decomposition of a pixel shift into nexo:shift space chars (U+E101..U+E121). */
    private static Component shiftChars(net.kyori.adventure.key.Key font, int amount) {
        Component result = Component.empty();
        int remaining = amount;
        int[] steps = {512, 256, 128, 64, 32, 16, 8, 4, 2, 1};
        int[] negChars = {0xE110, 0xE109, 0xE108, 0xE107, 0xE106, 0xE105, 0xE104, 0xE103, 0xE102, 0xE101};
        int[] posChars = {0xE121, 0xE120, 0xE119, 0xE118, 0xE117, 0xE116, 0xE115, 0xE114, 0xE113, 0xE112};
        for (int s = 0; s < steps.length; s++) {
            if (remaining <= -steps[s]) {
                result = result.append(Component.text(new String(Character.toChars(negChars[s]))).font(font));
                remaining += steps[s];
            } else if (remaining >= steps[s]) {
                result = result.append(Component.text(new String(Character.toChars(posChars[s]))).font(font));
                remaining -= steps[s];
            }
        }
        return result;
    }

    private static boolean initialized;
    private static boolean available;
    private static Method byIdMethod;
    private static Method loadedImagesMethod;
    private static Method keyOfMethod;
    private static Method keyAsStringMethod;
    private static Method componentAtMethod;
    private static Method ceGsonSerialize;
    private static Object ceGsonInstance;
    private static Method miniMessageAtMethod;
    private static Method codepointAtMethod;
    private static volatile java.util.Set<String> glyphChars;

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
            if (text.content().contains("<shadow")) {
                Component shadowed = splitWithShadow(text, newChildren != null ? newChildren : children);
                if (shadowed != null) {
                    return withTransformedHover(shadowed);
                }
            }
            // Always hand replacements the full child list (transformed or
            // original): passing null for "unchanged" made replaceInText drop
            // unchanged children (e.g. TAB gradient/text nodes under a glyph
            // node) whenever the parent's own text was replaced.
            List<Component> childList = newChildren != null ? newChildren : children;
            Component replaced = replaceInText(text, childList);
            if (replaced != null) {
                return withTransformedHover(replaced);
            }
            // Literal CraftEngine glyph characters (e.g. SupremeTags tags stored
            // as the raw codepoint) carry no <glyph:> tag to replace, but host
            // gradients still tint them. Reset those single-char nodes.
            // Nexo GIF frame/shift glyphs (font nexo:*) are exempt: their
            // sentinel colour 0xFEFEFE is load-bearing for the gif shader, and
            // whiting them breaks frame culling (some frame codepoints also
            // collide with regular CE image codepoints in the reset set).
            boolean nexoFont = text.style().font() != null && "nexo".equals(text.style().font().namespace());
            // An upstream chat plugin (InteractiveChat) may already have expanded
            // :keyword: to the static CE glyph char before Allium reads the message.
            // Upgrade that char back to the animated GIF stack when it has one.
            if (!nexoFont) {
                String gifName = animatedCharToName().get(text.content());
                if (gifName != null) {
                    int[] gif = ANIMATED_GIFS.get(gifName);
                    Component result = animatedGifComponent(gifName, gif[0], gif[1]);
                    for (Component kid : (newChildren != null ? newChildren : children)) {
                        result = result.append(kid);
                    }
                    return withTransformedHover(result);
                }
            }
            if (!nexoFont && isGlyphChar(text.content())) {
                Component base = newChildren == null ? node : node.children(newChildren);
                return withTransformedHover(resetLiteral(base));
            }
            // TAB gradients merge the tag char into the last name character's
            // node ("k<glyph>"), so also split mixed-content nodes.
            Component split = nexoFont ? null : splitLiteralGlyphs(text, childList);
            if (split != null) {
                return withTransformedHover(split);
            }
        }
        Component result = newChildren == null ? node : node.children(newChildren);
        return withTransformedHover(result);
    }

    /** Transforms show-text hover values too (Allium chat hovers carry :emoji:/&lt;glyph:&gt; text). */
    private static Component withTransformedHover(Component node) {
        Style style = node.style();
        var hover = style.hoverEvent();
        if (hover == null || hover.action() != net.kyori.adventure.text.event.HoverEvent.Action.SHOW_TEXT) {
            return node;
        }
        Component value = (Component) hover.value();
        Component transformed = transformNode(value);
        if (transformed == value) {
            return node;
        }
        Style.Builder builder = style.toBuilder();
        builder.hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(transformed));
        return node.style(builder.build());
    }

    private static Component resetLiteral(Component glyph) {
        // Never whiten the GIF shader sentinel colour (0xFEFEFE).
        if (glyph.style().color() != null && glyph.style().color().value() == 0xFEFEFE) {
            return glyph;
        }
        Style.Builder builder = glyph.style().toBuilder();
        builder.color(net.kyori.adventure.text.format.NamedTextColor.WHITE);
        builder.decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false);
        builder.decoration(net.kyori.adventure.text.format.TextDecoration.BOLD, false);
        return glyph.style(builder.build());
    }

    /**
     * Splits a text node that mixes literal glyph chars with ordinary text
     * (TAB gradient nodes merge the tag char into the final name character),
     * resetting the style of just the glyph runs.
     */
    private static Component splitLiteralGlyphs(TextComponent text, List<Component> transformedChildren) {
        String content = text.content();
        if (content.length() < 2) {
            return null;
        }
        java.util.Set<String> chars = glyphChars();
        if (chars.isEmpty()) {
            return null;
        }
        List<Component> parts = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        boolean runIsGlyph = false;
        boolean anyGlyph = false;
        int i = 0;
        while (i < content.length()) {
            int cp = content.codePointAt(i);
            String s = new String(Character.toChars(cp));
            boolean glyph = chars.contains(s);
            if (run.length() == 0) {
                runIsGlyph = glyph;
            } else if (glyph != runIsGlyph) {
                if (runIsGlyph) {
                    addGlyphRun(parts, run.toString(), text.style());
                } else {
                    parts.add(Component.text(run.toString(), text.style()));
                }
                run.setLength(0);
                runIsGlyph = glyph;
            }
            anyGlyph |= glyph;
            run.append(s);
            i += s.length();
        }
        if (!anyGlyph) {
            return null;
        }
        if (run.length() > 0) {
            if (runIsGlyph) {
                addGlyphRun(parts, run.toString(), text.style());
            } else {
                parts.add(Component.text(run.toString(), text.style()));
            }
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

    private static void addGlyphRun(List<Component> parts, String run, Style style) {
        java.util.Map<String, String> animated = animatedCharToName();
        int i = 0;
        while (i < run.length()) {
            int cp = run.codePointAt(i);
            String s = new String(Character.toChars(cp));
            String gifName = animated.get(s);
            if (gifName != null) {
                int[] gif = ANIMATED_GIFS.get(gifName);
                parts.add(animatedGifComponent(gifName, gif[0], gif[1]));
            } else {
                parts.add(resetLiteral(Component.text(s, style)));
            }
            i += s.length();
        }
    }

    private static volatile Map<String, String> animatedCharToName;

    /**
     * Static CE glyph char -> animated GIF name, for emojis an upstream plugin
     * (InteractiveChat) already expanded to their static char before Allium reads
     * the message. Built lazily from CE image codepoints; retried until non-empty.
     */
    private static Map<String, String> animatedCharToName() {
        Map<String, String> cached = animatedCharToName;
        if (cached != null) {
            return cached;
        }
        if (!init() || codepointAtMethod == null) {
            return Map.of();
        }
        Map<String, String> map = new HashMap<>();
        for (String name : ANIMATED_GIFS.keySet()) {
            try {
                Object image = byId("sf:" + name);
                if (image == null) {
                    image = searchByPath(name);
                }
                if (image != null) {
                    int cp = (Integer) codepointAtMethod.invoke(image, 0, 0);
                    if (cp != 0) {
                        map.put(new String(Character.toChars(cp)), name);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            }
        }
        if (!map.isEmpty()) {
            animatedCharToName = map;
            return map;
        }
        return Map.of();
    }

    private static volatile Map<Character, String> staticCharToKeyword;

    /**
     * Plain text for the Discord relay: CE glyph chars (which Discord renders as
     * boxes or drops) are mapped back to their {@code :keyword:} forms.
     */
    public static String discordPlain(String plain) {
        if (plain == null || plain.isEmpty()) {
            return plain;
        }
        Map<Character, String> reverse = staticCharToKeyword();
        if (reverse.isEmpty()) {
            return plain;
        }
        StringBuilder out = new StringBuilder(plain.length());
        plain.codePoints().forEach(cp -> {
            String keyword = cp <= 0xFFFF ? reverse.get((char) cp) : null;
            if (keyword != null) {
                out.append(keyword);
            } else {
                out.appendCodePoint(cp);
            }
        });
        return out.toString();
    }

    private static Map<Character, String> staticCharToKeyword() {
        Map<Character, String> cached = staticCharToKeyword;
        if (cached != null) {
            return cached;
        }
        if (!init()) {
            return Map.of();
        }
        Map<Character, String> map = new HashMap<>();
        try {
            Plugin ce = Bukkit.getPluginManager().getPlugin("CraftEngine");
            if (ce == null) {
                return Map.of();
            }
            ClassLoader loader = ce.getClass().getClassLoader();
            Class<?> craftEngineClass = Class.forName("net.momirealms.craftengine.core.plugin.CraftEngine", false, loader);
            Object instance = craftEngineClass.getMethod("instance").invoke(null);
            Object fontManager = instance.getClass().getMethod("fontManager").invoke(instance);
            Object emojis = fontManager.getClass().getMethod("emojis").invoke(fontManager);
            if (emojis instanceof Map<?, ?> emojiMap) {
                for (Object emoji : emojiMap.values()) {
                    try {
                        Object keywordsObj = emoji.getClass().getMethod("keywords").invoke(emoji);
                        Object imageObj = emoji.getClass().getMethod("emojiImage").invoke(emoji);
                        if (keywordsObj instanceof List<?> keywords && !keywords.isEmpty()
                                && keywords.get(0) instanceof String keyword
                                && imageObj instanceof String imageMiniMessage) {
                            int gt = imageMiniMessage.indexOf('>');
                            int end = imageMiniMessage.lastIndexOf("</font>");
                            if (gt >= 0 && end > gt + 1) {
                                String ch = imageMiniMessage.substring(gt + 1, end);
                                if (ch.codePointCount(0, ch.length()) == 1 && ch.length() == 1) {
                                    map.putIfAbsent(ch.charAt(0), keyword);
                                }
                            }
                        }
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return Map.of();
        }
        if (!map.isEmpty()) {
            staticCharToKeyword = map;
            return map;
        }
        return Map.of();
    }

    private static boolean isGlyphChar(String content) {
        if (content.codePointCount(0, content.length()) != 1) {
            return false;
        }
        return glyphChars().contains(content);
    }

    private static java.util.Set<String> glyphChars() {
        java.util.Set<String> cached = glyphChars;
        if (cached != null) {
            return cached;
        }
        try {
            Object loaded = loadedImagesMethod.invoke(null);
            if (loaded instanceof Map<?, ?> map && !map.isEmpty() && codepointAtMethod != null) {
                java.util.Set<String> chars = new java.util.HashSet<>();
                for (Object image : map.values()) {
                    try {
                        int cp = (Integer) codepointAtMethod.invoke(image, 0, 0);
                        if (cp != 0) {
                            chars.add(new String(Character.toChars(cp)));
                        }
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                    }
                }
                if (!chars.isEmpty()) {
                    glyphChars = chars;
                    return chars;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // retry next call
        }
        return java.util.Set.of();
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
            Optional<Component> glyph;
            if (matcher.group(2) != null) {
                glyph = shiftComponent(Integer.parseInt(matcher.group(2)));
            } else {
                String name = matcher.group(1) != null ? matcher.group(1) : matcher.group(3);
                glyph = lookup(name);
            }
            if (glyph.isEmpty()) {
                continue;
            }
            any = true;
            if (matcher.start() > last) {
                parts.add(Component.text(content.substring(last, matcher.start()), text.style()));
            }
            parts.add(resetStyle(glyph.get()));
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

    /**
     * Glyph/shift inserts must not inherit the host text's style: a gradient or
     * colour on the surrounding text would tint the (full-colour) font image,
     * and italic/bold decorations shear/thicken bitmap glyphs. Reset to the
     * glyph's own style with an explicit white (unmodified) colour and the
     * common decorations forced off — the component equivalent of {@code <r>}.
     */
    private static final Pattern SHADOW_TAG = Pattern.compile("<shadow(?::([^>]*))?>|</shadow>");

    /**
     * TAB's {@code <shadow:#RRGGBB:offset>} / {@code <shadow:offset>} tags often reach
     * packets unparsed (TAB's name-formatting parser has no shadow support). Parse
     * them here: strip the tag and apply the colour as Adventure shadowColor to the
     * following runs (and to children when still open at the end of the content).
     */
    private static Component splitWithShadow(TextComponent text, List<Component> transformedChildren) {
        String content = text.content();
        Matcher matcher = SHADOW_TAG.matcher(content);
        if (!matcher.find()) {
            return null;
        }
        List<Component> parts = new ArrayList<>();
        Style base = text.style();
        net.kyori.adventure.text.format.TextColor shadow = null;
        int last = 0;
        do {
            if (matcher.start() > last) {
                addShadowSegment(parts, content.substring(last, matcher.start()), base, shadow);
            }
            shadow = matcher.group(0).startsWith("</") ? null : parseShadowColor(matcher.group(1));
            last = matcher.end();
        } while (matcher.find());
        if (last < content.length()) {
            addShadowSegment(parts, content.substring(last), base, shadow);
        }
        if (transformedChildren != null && !transformedChildren.isEmpty()) {
            if (shadow != null) {
                Component wrap = Component.empty().style(withShadow(Style.empty(), shadow));
                for (Component child : transformedChildren) {
                    wrap = wrap.append(child);
                }
                parts.add(wrap);
            } else {
                parts.addAll(transformedChildren);
            }
        }
        Component result = Component.empty();
        for (Component part : parts) {
            result = result.append(part);
        }
        return result;
    }

    private static void addShadowSegment(List<Component> parts, String segment, Style base, net.kyori.adventure.text.format.TextColor shadow) {
        if (segment.isEmpty()) {
            return;
        }
        Style style = shadow == null ? base : withShadow(base, shadow);
        Component seg = Component.text(segment, style);
        Component replaced = replaceInText((TextComponent) seg, List.of());
        if (replaced != null) {
            parts.add(replaced);
        } else if (isGlyphChar(segment)) {
            parts.add(resetLiteral(seg));
        } else {
            Component split = splitLiteralGlyphs((TextComponent) seg, List.of());
            parts.add(split != null ? split : seg);
        }
    }

    private static net.kyori.adventure.text.format.TextColor parseShadowColor(String args) {
        net.kyori.adventure.text.format.TextColor black = net.kyori.adventure.text.format.TextColor.color(0x000000);
        if (args == null || args.isBlank()) {
            return black;
        }
        String[] parts = args.split(":");
        String colorPart = parts[0].trim();
        if (parts.length == 1 && colorPart.matches("\\d+")) {
            return black; // offset only: TAB default shadow colour is black
        }
        try {
            if (colorPart.startsWith("#")) {
                String hex = colorPart.substring(1);
                if (hex.length() == 3) {
                    hex = "" + hex.charAt(0) + hex.charAt(0) + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2);
                }
                return net.kyori.adventure.text.format.TextColor.color(Integer.parseInt(hex, 16));
            }
            net.kyori.adventure.text.format.NamedTextColor named = net.kyori.adventure.text.format.NamedTextColor.NAMES.value(colorPart.toLowerCase(java.util.Locale.ROOT));
            return named != null ? named : black;
        } catch (RuntimeException unparsable) {
            return black;
        }
    }

    // Style.shadowColor only exists on newer Adventure (server runtime for SF is
    // 5.x; Allium compiles against 4.17 for Spigot compat). Resolve reflectively
    // and degrade to no shadow (tags still stripped) where unavailable.
    private static final Method SHADOW_COLOR_METHOD = findShadowColorMethod();

    private static Method findShadowColorMethod() {
        try {
            for (Method m : Style.Builder.class.getMethods()) {
                if (m.getName().equals("shadowColor") && m.getParameterCount() == 1) {
                    return m;
                }
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // fall through
        }
        return null;
    }

    private static Style withShadow(Style base, net.kyori.adventure.text.format.TextColor color) {
        if (SHADOW_COLOR_METHOD == null) {
            return base;
        }
        Object arg = shadowFactoryValue(color.value());
        try {
            Object builder = SHADOW_COLOR_METHOD.invoke(base.toBuilder(), arg != null ? arg : color);
            return ((Style.Builder) builder).build();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return base;
        }
    }

    /** Adventure 5.x shadowColor takes a ShadowColor (ARGBLike), not a TextColor. */
    private static Object shadowFactoryValue(int argb) {
        try {
            Class<?> shadowColor = Class.forName("net.kyori.adventure.text.format.ShadowColor");
            try {
                return shadowColor.getMethod("shadowColor", int.class).invoke(null, argb);
            } catch (NoSuchMethodException unsupported) {
                return null;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static Component resetStyle(Component glyph) {
        Style style = glyph.style();
        Style.Builder builder = style.toBuilder();
        if (style.color() == null) {
            builder.color(net.kyori.adventure.text.format.NamedTextColor.WHITE);
        }
        builder.decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false);
        builder.decoration(net.kyori.adventure.text.format.TextDecoration.BOLD, false);
        return glyph.style(builder.build());
    }

    // --- <shift:N> offsets, mirroring CraftEngine's OffsetFont composition ---

    private static volatile boolean offsetTried;
    private static String offsetFontKey;
    private static String neg16, neg32, neg48, neg64, neg128, neg256;
    private static String pos16, pos32, pos48, pos64, pos128, pos256;
    private static String[] negativeOffsets;
    private static String[] positiveOffsets;

    private static Optional<Component> shiftComponent(int offset) {
        if (offset == 0) {
            return Optional.of(Component.empty());
        }
        String text = createOffsetString(offset);
        if (text == null || offsetFontKey == null) {
            return Optional.empty();
        }
        return Optional.of(Component.text(text).font(net.kyori.adventure.key.Key.key(offsetFontKey)));
    }

    private static String createOffsetString(int offset) {
        if (!offsetTried) {
            offsetTried = true;
            loadOffsetFont();
        }
        if (offsetFontKey == null) {
            return null;
        }
        return offset > 0 ? createPos(offset) : createNeg(-offset);
    }

    private static String createPos(int offset) {
        StringBuilder sb = new StringBuilder();
        while (offset >= 256) { sb.append(pos256); offset -= 256; }
        if (offset >= 128) { sb.append(pos128); offset -= 128; }
        if (offset >= 64) { sb.append(pos64); offset -= 64; }
        if (offset >= 48) { sb.append(pos48); offset -= 48; }
        if (offset >= 32) { sb.append(pos32); offset -= 32; }
        if (offset >= 16) { sb.append(pos16); offset -= 16; }
        if (offset == 0) return sb.toString();
        if (offset >= positiveOffsets.length || positiveOffsets[offset] == null) return null;
        return sb.append(positiveOffsets[offset]).toString();
    }

    private static String createNeg(int offset) {
        StringBuilder sb = new StringBuilder();
        while (offset >= 256) { sb.append(neg256); offset -= 256; }
        if (offset >= 128) { sb.append(neg128); offset -= 128; }
        if (offset >= 64) { sb.append(neg64); offset -= 64; }
        if (offset >= 48) { sb.append(neg48); offset -= 48; }
        if (offset >= 32) { sb.append(neg32); offset -= 32; }
        if (offset >= 16) { sb.append(neg16); offset -= 16; }
        if (offset == 0) return sb.toString();
        if (offset >= negativeOffsets.length || negativeOffsets[offset] == null) return null;
        return sb.append(negativeOffsets[offset]).toString();
    }

    private static void loadOffsetFont() {
        try {
            Plugin ce = Bukkit.getPluginManager().getPlugin("CraftEngine");
            if (ce == null) {
                offsetTried = false;
                return;
            }
            ClassLoader loader = ce.getClass().getClassLoader();
            Class<?> craftEngineClass = Class.forName("net.momirealms.craftengine.core.plugin.CraftEngine", false, loader);
            Object instance = craftEngineClass.getMethod("instance").invoke(null);
            Object fontManager = instance.getClass().getMethod("fontManager").invoke(instance);
            Object offsetFont = fontManager.getClass().getMethod("offsetFont").invoke(fontManager);
            if (offsetFont == null) {
                return;
            }
            Class<?> offsetClass = offsetFont.getClass();
            Object fontKeyObj = offsetClass.getField("font").get(offsetFont);
            offsetFontKey = fontKeyObj.getClass().getMethod("asString").invoke(fontKeyObj).toString();
            neg16 = (String) offsetClass.getField("NEG_16").get(offsetFont);
            neg32 = (String) offsetClass.getField("NEG_32").get(offsetFont);
            neg48 = (String) offsetClass.getField("NEG_48").get(offsetFont);
            neg64 = (String) offsetClass.getField("NEG_64").get(offsetFont);
            neg128 = (String) offsetClass.getField("NEG_128").get(offsetFont);
            neg256 = (String) offsetClass.getField("NEG_256").get(offsetFont);
            pos16 = (String) offsetClass.getField("POS_16").get(offsetFont);
            pos32 = (String) offsetClass.getField("POS_32").get(offsetFont);
            pos48 = (String) offsetClass.getField("POS_48").get(offsetFont);
            pos64 = (String) offsetClass.getField("POS_64").get(offsetFont);
            pos128 = (String) offsetClass.getField("POS_128").get(offsetFont);
            pos256 = (String) offsetClass.getField("POS_256").get(offsetFont);
            negativeOffsets = (String[]) offsetClass.getField("negativeOffsets").get(offsetFont);
            positiveOffsets = (String[]) offsetClass.getField("positiveOffsets").get(offsetFont);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
        }
    }

    public static Optional<Component> lookup(String name) {
        Optional<Component> cached = CACHE.get(name);
        if (cached != null) {
            return cached;
        }
        Optional<Component> resolved = lookupUncached(name);
        // Never cache a miss: lookups can fire before CraftEngine finishes
        // registering images (async allocation), and a cached empty would
        // poison that name for the whole boot.
        if (resolved.isPresent()) {
            CACHE.put(name, resolved);
        }
        return resolved;
    }

    private static Optional<Component> lookupUncached(String name) {
        if (!init()) {
            return Optional.empty();
        }
        int[] gif = ANIMATED_GIFS.get(name);
        if (gif != null) {
            return Optional.of(animatedGifComponent(name, gif[0], gif[1]));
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
                    Optional<Component> bridged = Optional.of(net.kyori.adventure.text.serializer.json.JSONComponentSerializer.json().deserialize(json));
                    return bridged;
                } catch (ReflectiveOperationException | RuntimeException bridgeFailed) {
                }
            } else {
            }
            if (miniMessageAtMethod != null) {
                try {
                    String mini = (String) miniMessageAtMethod.invoke(image, 0, 0);
                    Optional<Component> parsed = fromMiniMessageFont(mini);
                    if (parsed.isPresent()) {
                    } else {
                    }
                    return parsed;
                } catch (ReflectiveOperationException | RuntimeException bridgeFailed) {
                    return Optional.empty();
                }
            }
            return Optional.empty();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return Optional.empty();
        }
    }

    /**
     * {@code BitmapImage.miniMessageAt} is exactly {@code <font:ns:path>X</font>} for a
     * single codepoint cell (CE's {@code FormatUtils.miniMessageFont}); parse it directly
     * rather than pulling MiniMessage onto Allium's compile classpath.
     */
    private static Optional<Component> fromMiniMessageFont(String mini) {
        if (mini == null || !mini.startsWith("<font:")) {
            return Optional.empty();
        }
        int close = mini.indexOf('>');
        if (close < 0) {
            return Optional.empty();
        }
        String font = mini.substring(6, close);
        int endTag = mini.lastIndexOf("</font>");
        String content = endTag >= 0 ? mini.substring(close + 1, endTag) : mini.substring(close + 1);
        if (content.isEmpty() || font.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(Component.text(content).font(net.kyori.adventure.key.Key.key(font)));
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
        if (found.isEmpty()) {
            return null;
        }
        return toBungee(found.get());
    }

    private static net.md_5.bungee.api.chat.BaseComponent toBungee(Component component) {
        String content = component instanceof TextComponent tc ? tc.content() : "";
        var result = new net.md_5.bungee.api.chat.TextComponent(content);
        if (component.style().font() != null) {
            result.setFont(component.style().font().asString());
        }
        if (component.style().color() != null) {
            result.setColor(net.md_5.bungee.api.ChatColor.of("#" + String.format("%06x", component.style().color().value())));
        } else if (!content.isEmpty()) {
            result.setColor(net.md_5.bungee.api.ChatColor.WHITE);
        }
        for (Component child : component.children()) {
            result.addExtra(toBungee(child));
        }
        return result;
    }

    private static synchronized boolean init() {
        if (initialized) {
            return available;
        }
        if (Bukkit.getServer() == null) return false; // Retry after platform bootstrap.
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
                Class<?> ceComponentLikeClass = Class.forName(
                        "net.momirealms.craftengine.libraries.adventure.text.ComponentLike", false, loader);
                ceGsonInstance = gsonClass.getMethod("gson").invoke(null);
                ceGsonSerialize = gsonClass.getMethod("serialize", ceComponentLikeClass);
            } catch (ReflectiveOperationException | LinkageError bridgeUnavailable) {
                ceGsonSerialize = null;
                ceGsonInstance = null;
            }
            try {
                miniMessageAtMethod = imageClass.getMethod("miniMessageAt", int.class, int.class);
            } catch (ReflectiveOperationException missing) {
                miniMessageAtMethod = null;
            }
            try {
                codepointAtMethod = imageClass.getMethod("codepointAt", int.class, int.class);
            } catch (ReflectiveOperationException missing) {
                codepointAtMethod = null;
            }
            available = true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            available = false;
        }
        return available;
    }
}
