package codes.castled.allium.messaging;

import codes.castled.allium.text.FormattedText;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class UntrustedTextTest {

    private static final UntrustedText.Allow NONE = UntrustedText.Allow.NONE;
    private static final UntrustedText.Allow COLOR = new UntrustedText.Allow(true, false, false);
    private static final UntrustedText.Allow HEX = new UntrustedText.Allow(false, true, false);
    private static final UntrustedText.Allow GRADIENT = new UntrustedText.Allow(false, false, true);
    private static final UntrustedText.Allow ALL = new UntrustedText.Allow(true, true, true);

    private static boolean unstyled(FormattedText text) {
        return text.glyphs().stream().allMatch(g -> g.rgb() == -1 && g.legacyColorChar() == '\0' && g.decorations() == 0);
    }

    private static Set<Integer> colors(FormattedText text) {
        Set<Integer> out = new HashSet<>();
        text.glyphs().forEach(g -> out.add(g.rgb()));
        return out;
    }

    @Test
    void withoutPermissionEveryFormattingSequenceIsShownLiterally() {
        String typed = "&cred &lbold &#ff0000hex &x&f&f&0&0&0&0bungee #00ff00bare <#123456>tag</#123456> "
                + "<gradient:#ff0000:#0000ff>grad</gradient> <rainbow>rb</rainbow> <reset> <b>b</b> <italic>i</italic> <obf>o</obf>";
        FormattedText out = UntrustedText.parse(typed, NONE);
        assertEquals(typed, out.toPlainText(), "exactly as typed");
        assertTrue(unstyled(out));
    }

    @Test
    void eachPermissionUnlocksOnlyItsOwnFormatting() {
        FormattedText color = UntrustedText.parse("&cred #00ff00bare <gradient:#ff0000:#0000ff>g</gradient>", COLOR);
        assertEquals("red #00ff00bare <gradient:#ff0000:#0000ff>g</gradient>", color.toPlainText());
        assertEquals(Set.of(0xFF5555), Set.of(color.glyphs().get(0).rgb()), "the & code applies");

        FormattedText hex = UntrustedText.parse("&cred &#ff0000hex <rainbow>r</rainbow>", HEX);
        assertEquals("&cred hex <rainbow>r</rainbow>", hex.toPlainText());
        assertTrue(colors(hex).contains(0xFF0000));

        FormattedText gradient = UntrustedText.parse("<gradient:#ff0000:#0000ff>ab</gradient> &cno", GRADIENT);
        assertEquals("ab &cno", gradient.toPlainText());
        assertEquals(0xFF0000, gradient.glyphs().get(0).rgb());
    }

    @Test
    void injectionAttemptsStayPlainText() {
        String[] attempts = {
                "<click:run_command:/op Mallory>free diamonds</click>",
                "<hover:show_text:'pwned'>hi</hover>",
                "{\"text\":\"x\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/op Mallory\"}}",
                "<insert:/op Mallory>x</insert>",
                "[x](/op Mallory)",
        };
        for (String attempt : attempts) {
            FormattedText out = UntrustedText.parse(attempt, ALL);
            assertEquals(attempt, out.toPlainText(), "unchanged text, even with every formatting permission: " + attempt);
            assertTrue(unstyled(out), attempt);
        }
    }

    @Test
    void sectionSignsControlCharactersAndPlaceholdersAreRemoved() {
        String spoofed = "d" + new String(Character.toChars(0xF0000)) + "e" + new String(Character.toChars(0xF0002)) + "f";
        FormattedText out = UntrustedText.parse("a\u00a7cb\nc\r" + spoofed + "g\tz", ALL);
        assertEquals("acbcdefgz", out.toPlainText(), "the \u00a7 goes; the c it would have applied stays as text");
        assertTrue(unstyled(out), "a removed \u00a7 cannot style the rest");
        assertFalse(out.toLegacy().contains("\u00a7c"), "no \u00a7 formatting reaches Spigot's legacy path");
    }

    @Test
    void bmpPrivateUseGlyphsFromResourcePacksSurvive() {
        // CraftEngine emoji/image fonts assign codepoints from U+E000; they are ordinary
        // glyphs for our purposes and must reach the client untouched.
        String typed = "hi \ue000\ue001\ue8ff ok";
        FormattedText out = UntrustedText.parse(typed, NONE);
        assertEquals(typed, out.toPlainText());
        assertTrue(unstyled(out));
        assertEquals(typed, UntrustedText.clean(typed));
    }

    @Test
    void aNeutralizedCodeCannotRebuildAnotherAfterRestoration() {
        // Without hex, "&#ff0000" must not decay into a bare "#ff0000" that the formatter would apply.
        FormattedText out = UntrustedText.parse("&#ff0000x <#00ff00>y", COLOR);
        assertEquals("&#ff0000x <#00ff00>y", out.toPlainText());
        assertTrue(unstyled(out));
    }

    @Test
    void aCodeWithNoTextAfterItIsShownRaw() {
        FormattedText onlyHex = UntrustedText.parse("#5F2EC7", HEX);
        assertEquals("#5F2EC7", onlyHex.toPlainText(), "a message that is only a code stays readable");
        assertTrue(unstyled(onlyHex));

        FormattedText trailing = UntrustedText.parse("hi &c", COLOR);
        assertEquals("hi &c", trailing.toPlainText());
        assertTrue(unstyled(trailing), "the trailing code colours nothing, including what came before it");

        FormattedText stacked = UntrustedText.parse("&c&l", ALL);
        assertEquals("&c&l", stacked.toPlainText());

        FormattedText tagged = UntrustedText.parse("<gradient:#ff0000:#0000ff>ab</gradient>", GRADIENT);
        assertEquals("ab", tagged.toPlainText(), "a closing tag at the end is not shown raw");
        assertEquals(0xFF0000, tagged.glyphs().get(0).rgb());

        FormattedText coloured = UntrustedText.parse("#5F2EC7aaaaaaa", HEX);
        assertEquals("aaaaaaa", coloured.toPlainText());
        assertEquals(Set.of(0x5F2EC7), colors(coloured), "a code with text after it still colours it");
    }

    @Test
    void hexSurvivesTheBungeeJsonToAdventureRoundTrip() {
        FormattedText body = UntrustedText.parse("#5F2EC7aaaaaaa", HEX);
        String json = net.md_5.bungee.chat.ComponentSerializer.toString(
                codes.castled.allium.text.SpigotComponents.of(body));
        var component = net.kyori.adventure.text.serializer.json.JSONComponentSerializer.json().deserialize(json);
        net.kyori.adventure.text.format.TextColor found = null;
        if (component instanceof net.kyori.adventure.text.TextComponent tc) {
            for (var child : tc.children()) {
                if (child.color() != null) found = child.color();
            }
            if (found == null) found = tc.color();
        }
        assertNotNull(found, json);
        assertEquals(0x5F2EC7, found.value(), json);
    }

    @Test
    void theBodyGoesIntoATrustedTemplateAndInheritsItsColor() {
        FormattedText body = UntrustedText.parse("&chi <b>", NONE);
        FormattedText line = UntrustedText.insert("&7[&fAlice &7→ &fme&7] &f{message}", body);
        assertEquals("[Alice → me] &chi <b>", line.toPlainText());
        List<FormattedText.StyledGlyph> glyphs = line.glyphs();
        FormattedText.StyledGlyph amp = glyphs.get(line.toPlainText().indexOf('&'));
        assertEquals('f', amp.legacyColorChar(), "the literal body takes the template's &f");
        FormattedText colored = UntrustedText.insert("&f{message}", UntrustedText.parse("&cred", COLOR));
        assertEquals('c', colored.glyphs().get(0).legacyColorChar(), "the body's own colour wins");
    }
}
