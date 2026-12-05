package codes.castled.curios;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Lays out the font-glyph panel a frame draws behind tooltip lines, so frames show on every
 * client version, including servers without item tooltip styles (before 1.21.2).
 *
 * <p>The five card tiers use the ornate card art, cut by the pack builder into caps, centre
 * ornaments and fill strips ({@code curios:card_panel}, laid out by {@code card-panels.json}) so a
 * panel can be drawn at any width: as wide as its widest line plus a margin. Every other frame uses the
 * strips cut from its tooltip sprites into {@code curios:frames}, described by the bundled
 * {@code frame-glyphs.json}: SF's {@code frames-built.json} item and hover layouts, whose glyphs match the
 * bundled {@code font/frames.json} exactly.
 *
 * <p>Each prefix draws the art behind one text line, then moves back to the text column. Item
 * panels and tier hovers have separate caps. Sprite hovers draw their caps on the first and last
 * text lines, using the opaque strips made for vanilla's chat hover backdrop.
 */
final class FramePanels {

    static final String CARD_FONT = "curios:card_frame";
    /** Space a panel leaves on each side of its widest line. */
    static final int MARGIN = 12;
    /** The width the card art was drawn at; cards are never narrower, as in legacy. */
    static final int CARD_WIDTH = 200;
    private static final int MAX_WIDTH = 1000;

    /** The glyphs for one framed block of text. Every string is drawn in {@link #font}. */
    record Panel(String font, String header, List<String> prefixes, String last, boolean blankAfter) {}

    private static final class Holder {
        static final FramePanels BUNDLED = load();
    }

    private static final int MAX_ALIAS_DEPTH = 8;

    private final Map<String, Sprite> sprites;
    private final Map<String, String> aliases;
    private final CardArt cards;

    private FramePanels(JsonObject manifest, JsonObject cardPanels) {
        this(new CardArt(cardPanels), parseSprites(manifest), Map.of());
    }

    private FramePanels(CardArt cards, Map<String, Sprite> sprites, Map<String, String> aliases) {
        this.cards = cards;
        this.sprites = Collections.unmodifiableMap(new LinkedHashMap<>(sprites));
        this.aliases = Collections.unmodifiableMap(new LinkedHashMap<>(aliases));
    }

    static FramePanels bundled() {
        return Holder.BUNDLED;
    }

    /**
     * Returns a panel set overlaying optional custom-built sprite frames and frame aliases onto this
     * bundled set. Unknown or cyclic aliases are ignored safely.
     */
    FramePanels withCustom(JsonObject customManifest, Map<String, String> customAliases) {
        Map<String, Sprite> merged = new LinkedHashMap<>(this.sprites);
        if (customManifest != null) {
            merged.putAll(parseSprites(customManifest));
        }
        Map<String, String> normalizedAliases = new LinkedHashMap<>(this.aliases);
        if (customAliases != null) {
            for (var entry : customAliases.entrySet()) {
                String key = CustomFramesConfig.normalizeName(entry.getKey());
                String target = CustomFramesConfig.normalizeName(entry.getValue());
                if (!key.isEmpty() && !target.isEmpty() && !key.equals(target)) {
                    normalizedAliases.put(key, target);
                }
            }
        }
        if (merged.equals(this.sprites) && normalizedAliases.equals(this.aliases)) {
            return this;
        }
        return new FramePanels(this.cards, merged, normalizedAliases);
    }

    private static Map<String, Sprite> parseSprites(JsonObject manifest) {
        Map<String, Sprite> frames = new LinkedHashMap<>();
        if (manifest == null || !manifest.has("font") || !manifest.has("in") || !manifest.has("frames")) {
            return frames;
        }
        String font = manifest.get("font").getAsString();
        String in = manifest.get("in").getAsString();
        String hoverIn = manifest.has("hoverIn") ? manifest.get("hoverIn").getAsString() : null;
        for (var entry : manifest.getAsJsonObject("frames").entrySet()) {
            JsonObject frame = entry.getValue().getAsJsonObject();
            String name = CustomFramesConfig.normalizeName(entry.getKey());
            if (!name.isEmpty() && frame.has("out") && frame.has("item")) {
                int width = frame.has("width") ? frame.get("width").getAsInt() : CARD_WIDTH;
                frames.put(name, new Sprite(font, in, hoverIn, frame.get("out").getAsString(), width,
                        frame.getAsJsonObject("item"), frame.getAsJsonObject("hover")));
            }
        }
        return frames;
    }

    private static FramePanels load() {
        return new FramePanels(resource("frame-glyphs.json"), resource("card-panels.json"));
    }

    private static JsonObject resource(String name) {
        try (InputStream in = FramePanels.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) throw new IllegalStateException(name + " is missing from the Curios jar");
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    Set<String> spriteFrames() {
        return sprites.keySet();
    }

    /** Resolves configured aliases up to {@link #MAX_ALIAS_DEPTH} hops, returning null on a cycle. */
    String resolveName(String frame) {
        if (frame == null) return null;
        String current = CustomFramesConfig.normalizeName(frame);
        if (current.isEmpty()) return null;
        for (int hop = 0; hop < MAX_ALIAS_DEPTH; hop++) {
            String next = aliases.get(current);
            if (next == null) return current;
            current = next;
        }
        return aliases.containsKey(current) ? null : current;
    }

    /** True when {@code frame} is a card tier, a sprite frame, or an alias to one this panel set can draw. */
    boolean draws(String frame) {
        return drawableFrame(frame, null) != null;
    }

    String drawableFrame(String frame, String fallback) {
        String resolved = resolveName(frame);
        if (isDrawable(resolved)) return resolved;
        resolved = resolveName(fallback);
        return isDrawable(resolved) ? resolved : null;
    }

    private boolean isDrawable(String resolved) {
        return resolved != null && (tier(resolved) != null || sprites.containsKey(resolved));
    }

    /**
     * The panel for {@code lines} text lines in {@code frame}, or in {@code fallback} when this set
     * cannot draw {@code frame}. Returns null only when neither can be drawn or there are no lines.
     *
     * @param textWidth the widest line, in pixels; tier panels grow to fit it, sprite panels are fixed
     * @param minWidth  the narrowest a tier panel may be
     */
    Panel panel(String frame, String fallback, int lines, int textWidth, int minWidth) {
        if (lines <= 0) return null;
        String resolved = drawableFrame(frame, fallback);
        if (resolved == null) return null;
        CardRules.Tier tier = tier(resolved);
        if (tier != null) return cards.panel(tier, lines, panelWidth(tier, textWidth, minWidth), false);
        return sprites.get(resolved).panel(lines);
    }

    int hoverTextWidth(String frame) {
        Sprite sprite = tier(frame) == null ? sprites.get(frame) : null;
        // The client can wrap SHOW_TEXT hovers at 200px, so fit text and both margins in that
        // budget. A narrower custom sprite leaves less room for text.
        int width = sprite == null ? CARD_WIDTH : Math.min(CARD_WIDTH, sprite.width());
        return Math.max(1, width - 2 * MARGIN);
    }

    Panel hoverPanel(String frame, int lines, int textWidth) {
        CardRules.Tier tier = tier(frame);
        if (tier != null) return cards.panel(tier, lines, panelWidth(tier, textWidth, 0), true);
        return sprites.get(frame).hover(lines);
    }

    /** The width a tier panel is drawn at: its widest line plus a margin each side, within the art's limits. */
    int panelWidth(CardRules.Tier tier, int textWidth, int minWidth) {
        return cards.width(tier, Math.max(minWidth, textWidth + 2 * MARGIN));
    }

    /** The resizable tier panels: each strip is a left cap, fill, optional centre ornament, fill, right cap. */
    private static final class CardArt {
        private final String font;
        private final String in;
        private final Map<Integer, String> negative = new TreeMap<>(Comparator.reverseOrder());
        private final Map<CardRules.Tier, Strip[]> tiers = new EnumMap<>(CardRules.Tier.class);

        CardArt(JsonObject manifest) {
            font = manifest.get("font").getAsString();
            in = manifest.get("in").getAsString();
            manifest.getAsJsonObject("negative").entrySet()
                    .forEach(e -> negative.put(Integer.parseInt(e.getKey()), e.getValue().getAsString()));
            JsonObject all = manifest.getAsJsonObject("tiers");
            for (CardRules.Tier tier : CardRules.Tier.values()) {
                JsonObject parts = all.getAsJsonObject(tier.name().toLowerCase(Locale.ROOT));
                tiers.put(tier, new Strip[]{new Strip(parts.getAsJsonObject("header")),
                        new Strip(parts.getAsJsonObject("body")), new Strip(parts.getAsJsonObject("bottom"))});
            }
        }

        int width(CardRules.Tier tier, int requested) {
            int width = requested;
            for (Strip strip : tiers.get(tier)) width = Math.max(width, strip.fixed());
            return Math.min(width, MAX_WIDTH);
        }

        Panel panel(CardRules.Tier tier, int lines, int width, boolean hover) {
            Strip[] strips = tiers.get(tier);
            String joiner = negative.get(1);
            // Back from the text column to the tooltip's edge, the strip, then forward to the text
            // column again, MARGIN pixels in from where the strip started.
            String out = advance(width - MARGIN);
            String left = hover ? in + joiner : in;
            String body = left + strips[1].draw(width, joiner) + out;
            // Chat hovers always have a vanilla backdrop. As in legacy, the cap accounts for the
            // backdrop's inset and ends the hover. Items leave a line for the taller cap.
            String bottom = left + strips[2].draw(width, joiner) + (hover ? advance(4) : "");
            return new Panel(font, left + strips[0].draw(width, joiner) + out, Collections.nCopies(lines, body),
                    bottom, !hover);
        }

        /** Space characters moving back {@code pixels}, largest steps first. */
        private String advance(int pixels) {
            StringBuilder out = new StringBuilder();
            int left = pixels;
            for (var step : negative.entrySet()) {
                while (left >= step.getKey()) {
                    out.append(step.getValue());
                    left -= step.getKey();
                }
            }
            return out.toString();
        }
    }

    /** One strip of a tier panel. */
    private static final class Strip {
        private final String left, centre, right;
        private final int leftWidth, centreWidth, rightWidth, bias;
        private final TreeMap<Integer, String> fills = new TreeMap<>(Comparator.reverseOrder());

        Strip(JsonObject json) {
            left = json.getAsJsonArray("left").get(0).getAsString();
            leftWidth = json.getAsJsonArray("left").get(1).getAsInt();
            right = json.getAsJsonArray("right").get(0).getAsString();
            rightWidth = json.getAsJsonArray("right").get(1).getAsInt();
            boolean hasCentre = json.has("centre");
            centre = hasCentre ? json.getAsJsonArray("centre").get(0).getAsString() : null;
            centreWidth = hasCentre ? json.getAsJsonArray("centre").get(1).getAsInt() : 0;
            bias = json.has("bias") ? json.get("bias").getAsInt() : 0;
            json.getAsJsonObject("fills").entrySet().forEach(e -> fills.put(Integer.parseInt(e.getKey()), e.getValue().getAsString()));
        }

        int fixed() {
            return leftWidth + centreWidth + rightWidth;
        }

        /** The strip {@code width} pixels wide. A bitmap glyph advances its width plus one; the joiner takes that one back. */
        String draw(int width, String joiner) {
            int fill = Math.max(0, width - fixed());
            StringBuilder out = new StringBuilder(left).append(joiner);
            if (centre != null) {
                int before = Math.min(fill, Math.max(0, fill / 2 + bias));
                fill(out, before, joiner);
                out.append(centre).append(joiner);
                fill(out, fill - before, joiner);
            } else {
                fill(out, fill, joiner);
            }
            return out.append(right).append(joiner).toString();
        }

        private void fill(StringBuilder out, int pixels, String joiner) {
            for (var size : fills.entrySet()) {
                while (pixels >= size.getKey()) {
                    out.append(size.getValue()).append(joiner);
                    pixels -= size.getKey();
                }
            }
        }
    }

    private static CardRules.Tier tier(String name) {
        if (name == null) return null;
        for (CardRules.Tier tier : CardRules.Tier.values()) {
            if (tier.name().equalsIgnoreCase(name)) return tier;
        }
        return null;
    }

    /** The item and hover cuts from legacy {@code SpriteFrame}. */
    private record Sprite(String font, String in, String hoverIn, String out, int width, JsonObject item, JsonObject hover) {
        Panel panel(int n) {
            Cut cut = Cut.read(item, n, n);
            List<String> prefixes = new ArrayList<>(n);
            for (int k = 0; k < n; k++) prefixes.add(in + cut.strips().charAt(k) + out);
            // The last line has no OUT, so the line is the frame's full width and the client keeps the
            // tooltip on screen by it.
            return new Panel(font, in + cut.header() + out, List.copyOf(prefixes), in + cut.last(), false);
        }

        Panel hover(int n) {
            if (hoverIn == null || hover == null) return panel(n);
            Cut cut = Cut.read(hover, n, Math.max(0, n - 2));
            List<String> prefixes = new ArrayList<>(n);
            for (int k = 0; k < n; k++) {
                char strip = k == 0 ? cut.header() : k == n - 1 ? cut.last() : cut.strips().charAt(k - 1);
                prefixes.add(hoverIn + strip + out);
            }
            return new Panel(font, "", List.copyOf(prefixes), "", false);
        }
    }

    private record Cut(char header, String strips, char last) {
        static Cut read(JsonObject layout, int n, int middleRows) {
            if (n <= layout.get("max").getAsInt()) {
                JsonObject fixed = layout.getAsJsonObject("fixed").getAsJsonObject(Integer.toString(n));
                return new Cut(fixed.get("header").getAsString().charAt(0), fixed.get("lines").getAsString(),
                        fixed.get("final").getAsString().charAt(0));
            }
            String top = layout.get("top").getAsString();
            String bottom = layout.get("bottom").getAsString();
            int middle = Math.max(0, middleRows - top.length() - bottom.length());
            String strips = top + layout.get("body").getAsString().repeat(middle) + bottom;
            return new Cut(layout.get("header").getAsString().charAt(0), strips,
                    layout.get("final").getAsString().charAt(0));
        }
    }
}
