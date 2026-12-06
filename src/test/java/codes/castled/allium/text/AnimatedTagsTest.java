package codes.castled.allium.text;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnimatedTagsTest {

    private static List<Integer> colors(String text, long timeMs) {
        return TextFormatter.parse(text, timeMs).glyphs().stream().map(FormattedText.StyledGlyph::rgb).toList();
    }

    @Test
    void shiftStepsEachLetterToTheNextColour() {
        String text = "<shift:#ff0000:#00ff00:#0000ff>abc</shift>d";
        assertEquals(List.of(0xff0000, 0x00ff00, 0x0000ff, -1), colors(text, 0));
        assertEquals(List.of(0x0000ff, 0xff0000, 0x00ff00, -1), colors(text, 100), "the colours move one letter along");
        assertEquals(colors(text, 0), colors(text, 300), "and loop");
        assertEquals(colors(text, 0), colors(text, 99), "a frame lasts 100 ms");
        assertEquals(List.of(0xff0000, 0x00ff00, 0x0000ff), colors("<shift:red:#00ff00:#0000ff:500>abc", 499).subList(0, 3)
                .stream().map(rgb -> rgb == 0xFF5555 ? 0xff0000 : rgb).toList(), "named colours and a slower step");
    }

    @Test
    void scrollMovesAGradientAndARainbowAndLoopsEachCycle() {
        String gradient = "<gradient:#ff0000:#0000ff:scroll>abcdefgh</gradient>";
        assertNotEquals(colors(gradient, 0), colors(gradient, 500));
        assertEquals(colors(gradient, 0), colors(gradient, 2000), "one loop every 2 seconds");
        assertEquals(colors("<gradient:#ff0000:#0000ff:scroll:4>abcd", 0), colors("<gradient:#ff0000:#0000ff:scroll:4>abcd", 4000));
        assertNotEquals(colors("<gradient:#ff0000:#0000ff:scroll:4>abcd", 0), colors("<gradient:#ff0000:#0000ff:scroll:4>abcd", 2000));
        assertEquals(0xff0000, colors(gradient, 0).get(0), "the first letter starts on the first stop");

        String rainbow = "<rainbow:scroll>abcdef</rainbow>";
        assertNotEquals(colors(rainbow, 0), colors(rainbow, 500));
        assertEquals(colors(rainbow, 0), colors(rainbow, 2000));
        assertNotEquals(colors("<rainbow:!scroll>abcdef", 500), colors(rainbow, 500), "!scroll runs the other way");
    }

    @Test
    void pulseFlashesOneLetterAndFadesAcrossItsNeighbours() {
        String text = "<pulse:#000000:#ffffff>" + "x".repeat(30) + "</pulse>";
        List<Integer> start = colors(text, 0);
        int peak = start.indexOf(0xffffff);
        assertTrue(peak >= 0, "the cycle starts at full brightness on one letter: " + start);
        assertEquals(0x000000, start.get((peak + 15) % 30), "letters ten or more away stay on the base colour");
        int next = (peak + 1) % 30;
        assertEquals(0xe6e6e6, peak + 1 < 30 ? start.get(next) : 0xe6e6e6, "a neighbour is 90% of the way to the flash");
        List<Integer> late = colors(text, 1800);
        assertEquals(0x1a1a1a, late.get(peak), "after 18 frames the flash is down to 10%");
        assertEquals(start, colors(text, 0), "the same moment looks the same");
    }

    @Test
    void sparkleGlintsTheShareOfLettersAsked() {
        String text = "x".repeat(200);
        Set<Integer> none = new HashSet<>(colors("<sparkle:#000000:#ffffff:0>" + text, 0));
        assertEquals(Set.of(0x000000), none);
        Set<Integer> all = new HashSet<>(colors("<sparkle:#000000:#ffffff:100>" + text, 0));
        assertEquals(Set.of(0xffffff), all);
        long lit = colors("<sparkle:#000000:#ffffff>" + text, 0).stream().filter(rgb -> rgb == 0xffffff).count();
        assertTrue(lit > 5 && lit < 60, "about 12% glint: " + lit);
        assertNotEquals(colors("<sparkle:#000000:#ffffff>" + text, 0), colors("<sparkle:#000000:#ffffff>" + text, 100));
    }

    @Test
    void knowsWhichTextAnimates() {
        assertTrue(TextFormatter.animated("<shift:#ff0000:#00ff00>a"));
        assertTrue(TextFormatter.animated("x <PULSE:#000000:#ffffff>a"));
        assertTrue(TextFormatter.animated("<sparkle:#000000:#ffffff>a"));
        assertTrue(TextFormatter.animated("<gradient:#ff0000:#00ff00:scroll>a"));
        assertTrue(TextFormatter.animated("<rainbow:!scroll:3>a"));
        assertFalse(TextFormatter.animated("<gradient:#ff0000:#00ff00>a"));
        assertFalse(TextFormatter.animated("<rainbow>a &ascroll"));
        assertFalse(TextFormatter.animated(null));
    }

    @Test
    void tagsItCannotReadStayAsTextAndStaticTextIsUnchanged() {
        // One colour is not enough: the tag stays as text (its bare #ff0000 still colours what follows).
        assertTrue(TextFormatter.parse("<shift:#ff0000>a", 0).toPlainText().startsWith("<shift:"));
        assertEquals(colors("<shift:#ff0000>abc", 0), colors("<shift:#ff0000>abc", 100), "and nothing animates");
        assertEquals("<pulse:red:nope>a", TextFormatter.parse("<pulse:red:nope>a", 0).toPlainText());
        assertEquals("<rainbow:scroll:x>a", TextFormatter.parse("<rainbow:scroll:x>a", 0).toPlainText());
        String gradient = "<gradient:#ff0000:#0000ff:0.5>abc</gradient>";
        assertEquals(TextFormatter.parse(gradient).toLegacy(), TextFormatter.parse(gradient, 12345).toLegacy(),
                "a still gradient looks the same at every moment");
        assertEquals(TextFormatter.parse("<shift:#ff0000:#00ff00>ab").toLegacy(), TextFormatter.parse("<shift:#ff0000:#00ff00>ab", 0).toLegacy(),
                "chat and other still text draw the first frame");
    }
}
