package codes.castled.allium.animation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameAnimationsTest {

    private static Map<String, Object> animation(Object interval, String... frames) {
        Map<String, Object> section = new LinkedHashMap<>();
        if (interval != null) section.put("interval", interval);
        section.put("frames", List.of(frames));
        return section;
    }

    @Test
    void theClockAloneChoosesTheFrame() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("Dots", animation(500, "", ".", "..", "..."));
        FrameAnimations animations = FrameAnimations.read(root, line -> { });

        assertEquals("Wait", animations.expand("Wait{animation:dots}", 0));
        assertEquals("Wait.", animations.expand("Wait{animation:dots}", 500));
        assertEquals("Wait...", animations.expand("Wait{animation:DOTS}", 1999), "names ignore case");
        assertEquals("Wait", animations.expand("Wait{animation:dots}", 2000), "frames loop");
        assertEquals("Wait...", animations.expand("Wait{animation:dots}", -1), "times before the epoch still pick a frame");
        assertEquals("a{animation:missing}b", animations.expand("a{animation:missing}b", 0), "an unknown name stays as written");
        assertEquals(500, animations.get("dots").intervalMs());
    }

    @Test
    void aFrameCanNameAnotherAnimation() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("inner", animation(100, "x", "y"));
        root.put("outer", animation(1000, "[{animation:inner}]", "-"));
        root.put("loop", animation(100, "{animation:loop}"));
        FrameAnimations animations = FrameAnimations.read(root, line -> { });
        assertEquals("[x]", animations.expand("{animation:outer}", 0));
        assertEquals("[y]", animations.expand("{animation:outer}", 100));
        assertEquals("-", animations.expand("{animation:outer}", 1000));
        assertEquals("{animation:loop}", animations.expand("{animation:loop}", 0), "a loop stops after a few levels");
    }

    @Test
    void readsTabStyleKeysAndUnits() {
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> tab = new LinkedHashMap<>();
        tab.put("change-interval", "250ms");
        tab.put("texts", List.of("a", "b"));
        root.put("tab", tab);
        root.put("seconds", animation("1.5s", "a", "b"));
        root.put("plain", animation(null, "a", "b"));
        FrameAnimations animations = FrameAnimations.read(root, line -> { });
        assertEquals(250, animations.get("tab").intervalMs());
        assertEquals(1500, animations.get("seconds").intervalMs());
        assertEquals(1000, animations.get("plain").intervalMs(), "a second by default");
    }

    @Test
    void leavesOutWhatItCannotUseAndSaysWhy() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("bad name!", animation(100, "a"));
        root.put("empty", animation(100));
        root.put("scalar", "text");
        root.put("fast", animation(5, "a", "b"));
        root.put("odd", animation("soon", "a"));
        List<String> warnings = new ArrayList<>();
        FrameAnimations animations = FrameAnimations.read(root, warnings::add);

        assertEquals(List.of("fast", "odd"), new ArrayList<>(animations.names()));
        assertEquals(50, animations.get("fast").intervalMs());
        assertEquals(50, animations.get("odd").intervalMs());
        assertEquals(5, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("'bad name!' is not a usable name"), warnings.get(0));
        assertTrue(warnings.get(1).contains("empty has no frames"), warnings.get(1));
        assertTrue(warnings.get(2).contains("scalar needs interval and frames"), warnings.get(2));
        assertTrue(warnings.get(3).contains("fast.interval must be 50-3600000 milliseconds; using 50"), warnings.get(3));
    }

    @Test
    void nothingToReadIsNone() {
        assertSame(FrameAnimations.NONE, FrameAnimations.read(null, line -> { }));
        assertSame(FrameAnimations.NONE, FrameAnimations.read(Map.of(), line -> { }));
        assertEquals("{animation:dots}", FrameAnimations.NONE.expand("{animation:dots}", 0));
        assertTrue(FrameAnimations.references("x {animation:dots}"));
        assertFalse(FrameAnimations.references("x {animation:}"));
        assertFalse(FrameAnimations.references(null));
    }
}
