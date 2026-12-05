package codes.castled.curios;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FramePanelsTest {

    @Test
    void everyConfiguredFrameCanBeDrawnAsALorePanel() throws Exception {
        YamlConfiguration config;
        try (var in = FramePanelsTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            config = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        Set<String> frames = config.getConfigurationSection("frames").getKeys(false);
        assertEquals(57, frames.size());
        for (String frame : frames) {
            assertTrue(FramePanels.bundled().draws(frame), frame);
            assertNotNull(FramePanels.bundled().panel(frame, null, 22, 0, 0), frame);
            for (int lines : List.of(1, 2, 8, 22)) {
                assertEquals(lines, FramePanels.bundled().hoverPanel(frame, lines, 150).prefixes().size(), frame);
            }
        }
        assertEquals(52, FramePanels.bundled().spriteFrames().size());
    }

    /** Pixel advance of a panel string, from the generated layout: pieces advance width + 1, spaces their own. */
    private static int advance(String text) throws Exception {
        com.google.gson.JsonObject layout;
        try (var in = FramePanelsTest.class.getClassLoader().getResourceAsStream("card-panels.json")) {
            layout = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
        java.util.Map<Integer, Integer> advances = new java.util.HashMap<>();
        advances.put(layout.get("in").getAsString().codePointAt(0), -3);
        layout.getAsJsonObject("negative").entrySet().forEach(e -> advances.put(e.getValue().getAsString().codePointAt(0), -Integer.parseInt(e.getKey())));
        for (var tier : layout.getAsJsonObject("tiers").entrySet()) {
            for (var part : tier.getValue().getAsJsonObject().entrySet()) {
                var strip = part.getValue().getAsJsonObject();
                for (String piece : new String[]{"left", "centre", "right"}) {
                    if (strip.has(piece)) advances.put(strip.getAsJsonArray(piece).get(0).getAsString().codePointAt(0), strip.getAsJsonArray(piece).get(1).getAsInt() + 1);
                }
                strip.getAsJsonObject("fills").entrySet().forEach(e -> advances.put(e.getValue().getAsString().codePointAt(0), Integer.parseInt(e.getKey()) + 1));
            }
        }
        int total = 0;
        for (int cp : text.codePoints().toArray()) total += java.util.Objects.requireNonNull(advances.get(cp), "unknown glyph " + Integer.toHexString(cp));
        return total;
    }

    @Test
    void tierPanelsAreDrawnAtTheWidthOfTheirWidestLine() throws Exception {
        for (CardRules.Tier tier : CardRules.Tier.values()) {
            for (int text : new int[]{0, 40, 176, 230}) {
                var panel = FramePanels.bundled().panel(tier.name(), null, 3, text, 0);
                int width = FramePanels.bundled().panelWidth(tier, text, 0);
                assertEquals("curios:card_panel", panel.font());
                assertEquals(3, panel.prefixes().size());
                assertTrue(panel.blankAfter());
                // Text starts MARGIN - 3 = 9 pixels right of where it would without the panel.
                assertEquals(FramePanels.MARGIN - 3, advance(panel.header()), tier + " header at " + text);
                for (String prefix : panel.prefixes()) assertEquals(FramePanels.MARGIN - 3, advance(prefix));
                // The last line is the panel's full width, back to the tooltip's edge.
                assertEquals(width - 3, advance(panel.last()), tier + " bottom at " + text);
                if (text > 100) assertEquals(text + 2 * FramePanels.MARGIN, width, "a wide line widens the panel");
            }
            assertTrue(FramePanels.bundled().panelWidth(tier, 0, 0) >= 30, "never narrower than the art's caps");
            assertEquals(FramePanels.CARD_WIDTH, FramePanels.bundled().panelWidth(tier, 40, FramePanels.CARD_WIDTH));
        }
    }

    @Test
    void chatFramesUseTheLegacyHoverOffsetsAndCuts() throws Exception {
        var panels = FramePanels.bundled();
        var sprite = panels.hoverPanel("gold", 2, 150);
        assertEquals("", sprite.header());
        assertEquals(List.of("\ue001\ue17f\ue010", "\ue001\ue180\ue010"), sprite.prefixes());
        assertEquals("", sprite.last());

        var ornate = panels.hoverPanel("fabled", 2, 150);
        int frameWidth = panels.panelWidth(CardRules.Tier.FABLED, 150, 0);
        assertEquals(FramePanels.MARGIN - 4, advance(ornate.prefixes().get(0)));
        assertEquals(frameWidth - 8, advance(ornate.last()));
        assertFalse(ornate.blankAfter());
    }

    @Test
    void textIsMeasuredWithTheClientsDefaultFont() {
        assertEquals(44, TextWidth.of("ᴛʀᴀᴅᴇ ɪɴ"));
        assertEquals(34, TextWidth.of("\ue151"), "the elite label glyph is 33 pixels plus spacing");
        assertEquals(9, TextWidth.of("\uD83D\uDD12"), "unifont emoji fall back to a wide advance");
    }

    @Test
    void chatHoverKeepsTheFullStaffMessageIdInsideBothFrameKinds() {
        var plugin = mock(CuriosPlugin.class);
        when(plugin.texturedMenu()).thenReturn(true);
        when(plugin.framePanels()).thenReturn(FramePanels.bundled());
        var renderer = new HoverFrames(plugin);
        String id = "11223344-ab12-4cd3-82e4-abc123def456:957";
        var messageId = new TextComponent(id);
        messageId.setColor(ChatColor.WHITE);
        var icon = new TextComponent("\ue151");
        icon.setFont("nexo:default");
        List<BaseComponent[]> lines = List.of(
                new BaseComponent[]{new TextComponent("First Joined: 12/18/25 21:57:50")},
                new BaseComponent[]{icon, new TextComponent(" 243 Hours")},
                new BaseComponent[0],
                new BaseComponent[]{new TextComponent("Click to delete this message")},
                new BaseComponent[]{new TextComponent("["), messageId, new TextComponent("]")});

        for (String style : List.of("gold", "fabled")) {
            var hover = renderer.render(null, style, lines);
            assertNotNull(hover, style);
            String visible = Arrays.stream(hover).filter(component -> component.getFont() == null)
                    .map(component -> component.toPlainText()).collect(java.util.stream.Collectors.joining());
            assertTrue(visible.replace("\n", "").contains("[" + id + "]"), visible);
            assertTrue(visible.lines().allMatch(line -> TextWidth.of(line) <= 176), visible);
            assertTrue(Arrays.stream(hover).anyMatch(component -> "nexo:default".equals(component.getFont())), style);
            if (style.equals("gold")) {
                assertTrue(Arrays.stream(hover).anyMatch(component -> "minecraft:default".equals(component.getFont())
                        && component.toPlainText().equals(" ".repeat(44) + "\u200c")));
            }
            assertEquals(id, Arrays.stream(hover).filter(component -> ChatColor.WHITE.equals(component.getColorRaw())
                            && component.getFont() == null).map(component -> component.toPlainText())
                    .collect(java.util.stream.Collectors.joining()));
        }
    }

    @Test
    void plushieTooltipFitsItsVisibleLoreWithAHexGradientRank() {
        var owner = Component.text().append(Component.text("♛ "));
        String rank = "ᴏᴡɴᴇʀ";
        for (int i = 0; i < rank.length(); i++) {
            owner.append(Component.text(rank.substring(i, i + 1), TextColor.color(0xe63428 + i * 0x010102)));
        }
        var ownerLine = owner.append(Component.text(" Player")).build();
        String divider = "─".repeat(16);
        var separator = Component.text(divider).decorate(TextDecoration.STRIKETHROUGH);
        int width = Stream.of(Component.text("Player Plushie"), separator, ownerLine)
                .map(TextWidth::plain).mapToInt(TextWidth::of).max().orElseThrow();
        assertEquals("♛ ᴏᴡɴᴇʀ Player", TextWidth.plain(ownerLine));
        assertEquals(TextWidth.of(divider), width);
        assertEquals(TextWidth.of(divider) + 2 * FramePanels.MARGIN,
                FramePanels.bundled().panelWidth(CardRules.Tier.FABLED, width, 0));

        var marker = Component.text("[frame:", TextColor.color(0xeb442c))
                .append(Component.text("fabled]", TextColor.color(0xf76d60)));
        assertEquals("fabled", ItemFrameMarker.style(TextWidth.plain(marker)));
    }

    @Test
    void spriteFramesFollowSfsBuiltCutsThenRepeatTheirMiddleStrip() {
        // anniversary_nxny's cut for two lines, from SF's frames-built.json.
        var two = FramePanels.bundled().panel("anniversary_nxny", null, 2, 0, 0);
        assertEquals("curios:frames", two.font());
        assertEquals("", two.header());
        assertEquals(java.util.List.of("", ""), two.prefixes());
        assertEquals("", two.last());
        assertFalse(two.blankAfter());

        var tall = FramePanels.bundled().panel("anniversary_nxny", null, 30, 0, 0);
        assertEquals(30, tall.prefixes().size());
        assertEquals(tall.prefixes().get(10), tall.prefixes().get(20));
        assertNotEquals(tall.prefixes().get(0), tall.prefixes().get(15));
    }

    @Test
    void unknownFramesFallBackAndNothingIsDrawnWithoutLines() {
        assertEquals("curios:card_panel", FramePanels.bundled().panel("no_such_frame", "SIMPLE", 4, 0, 0).font());
        assertNull(FramePanels.bundled().panel("no_such_frame", "also_missing", 4, 0, 0));
        assertNull(FramePanels.bundled().panel("red", null, 0, 0, 0));
        assertFalse(FramePanels.bundled().draws("no_such_frame"));
    }
}
