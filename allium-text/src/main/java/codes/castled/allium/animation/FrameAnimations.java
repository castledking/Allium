package codes.castled.allium.animation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Named frame animations from {@code animations.yml}. {@code {animation:<name>}} in animated text
 * shows the frame for the moment the text is drawn. The frame comes from the clock alone, so every
 * viewer sees the same frame and no animation keeps a timer of its own.
 */
public final class FrameAnimations {

    public static final FrameAnimations NONE = new FrameAnimations(Collections.<String, Animation>emptyMap());

    static final long MIN_INTERVAL_MS = 50;
    static final long MAX_INTERVAL_MS = 3_600_000;
    static final int MAX_FRAMES = 256;
    /** How deep frames may name other animations. */
    static final int MAX_NESTING = 4;

    private static final Pattern NAME = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern REFERENCE = Pattern.compile("\\{animation:([A-Za-z0-9_.-]{1,64})}");

    /** One animation: its frames, each shown for {@code intervalMs}. */
    public static final class Animation {
        private final long intervalMs;
        private final List<String> frames;

        Animation(long intervalMs, List<String> frames) {
            this.intervalMs = intervalMs;
            this.frames = Collections.unmodifiableList(new ArrayList<String>(frames));
        }

        public long intervalMs() {
            return intervalMs;
        }

        public List<String> frames() {
            return frames;
        }

        /** The frame shown at {@code timeMs}. */
        public String frame(long timeMs) {
            long step = Math.floorDiv(timeMs, intervalMs);
            return frames.get((int) Math.floorMod(step, (long) frames.size()));
        }
    }

    private final Map<String, Animation> animations;

    private FrameAnimations(Map<String, Animation> animations) {
        this.animations = animations;
    }

    /**
     * Reads {@code animations.yml}, already parsed: each name maps to {@code interval}
     * (milliseconds per frame; TAB's {@code change-interval} also works) and {@code frames}. An
     * animation that cannot be used is left out, with the reason sent to {@code warn}.
     */
    public static FrameAnimations read(Map<String, ?> root, Consumer<String> warn) {
        if (root == null || root.isEmpty()) return NONE;
        Map<String, Animation> read = new LinkedHashMap<String, Animation>();
        for (Map.Entry<String, ?> entry : root.entrySet()) {
            String name = entry.getKey().toLowerCase(Locale.ROOT);
            if (!NAME.matcher(name).matches()) {
                warn.accept("animations.yml: '" + entry.getKey() + "' is not a usable name (a-z, 0-9, _ . and -, up to 64)");
                continue;
            }
            if (!(entry.getValue() instanceof Map)) {
                warn.accept("animations.yml: " + entry.getKey() + " needs interval and frames");
                continue;
            }
            Map<?, ?> section = (Map<?, ?>) entry.getValue();
            Object rawFrames = section.get("frames");
            if (rawFrames == null) rawFrames = section.get("texts");
            List<String> frames = new ArrayList<String>();
            if (rawFrames instanceof List) {
                for (Object frame : (List<?>) rawFrames) {
                    if (frame != null) frames.add(String.valueOf(frame));
                }
            }
            if (frames.isEmpty()) {
                warn.accept("animations.yml: " + entry.getKey() + " has no frames");
                continue;
            }
            if (frames.size() > MAX_FRAMES) {
                warn.accept("animations.yml: " + entry.getKey() + " has " + frames.size() + " frames; using the first " + MAX_FRAMES);
                frames = frames.subList(0, MAX_FRAMES);
            }
            Object rawInterval = section.get("interval");
            if (rawInterval == null) rawInterval = section.get("change-interval");
            long interval = interval(rawInterval);
            if (interval < MIN_INTERVAL_MS || interval > MAX_INTERVAL_MS) {
                long clamped = Math.max(MIN_INTERVAL_MS, Math.min(MAX_INTERVAL_MS, interval));
                warn.accept("animations.yml: " + entry.getKey() + ".interval must be " + MIN_INTERVAL_MS + "-" + MAX_INTERVAL_MS
                        + " milliseconds; using " + clamped);
                interval = clamped;
            }
            read.put(name, new Animation(interval, frames));
        }
        return read.isEmpty() ? NONE : new FrameAnimations(Collections.unmodifiableMap(read));
    }

    private static long interval(Object raw) {
        if (raw instanceof Number) return ((Number) raw).longValue();
        if (raw == null) return 1000;
        String text = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        try {
            if (text.endsWith("ms")) return Long.parseLong(text.substring(0, text.length() - 2).trim());
            if (text.endsWith("s")) return Math.round(Double.parseDouble(text.substring(0, text.length() - 1).trim()) * 1000);
            return Long.parseLong(text);
        } catch (NumberFormatException notANumber) {
            return -1;
        }
    }

    public boolean isEmpty() {
        return animations.isEmpty();
    }

    public Set<String> names() {
        return animations.keySet();
    }

    public Animation get(String name) {
        return name == null ? null : animations.get(name.toLowerCase(Locale.ROOT));
    }

    /** Whether {@code text} names an animation. */
    public static boolean references(String text) {
        return text != null && text.contains("{animation:") && REFERENCE.matcher(text).find();
    }

    /**
     * {@code text} with each {@code {animation:<name>}} replaced by its frame at {@code timeMs}. A
     * frame may name another animation; an unknown name stays as written.
     */
    public String expand(String text, long timeMs) {
        if (text == null || animations.isEmpty() || !text.contains("{animation:")) return text;
        String current = text;
        for (int depth = 0; depth < MAX_NESTING && current.contains("{animation:"); depth++) {
            Matcher matcher = REFERENCE.matcher(current);
            StringBuffer out = new StringBuffer();
            boolean replaced = false;
            while (matcher.find()) {
                Animation animation = animations.get(matcher.group(1).toLowerCase(Locale.ROOT));
                String value = animation == null ? matcher.group() : animation.frame(timeMs);
                replaced |= animation != null;
                matcher.appendReplacement(out, Matcher.quoteReplacement(value));
            }
            matcher.appendTail(out);
            current = out.toString();
            if (!replaced) break;
        }
        return current;
    }
}
