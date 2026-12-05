package codes.castled.curios;

import codes.castled.allium.api.ChatHoverFrame;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class HoverFrames implements ChatHoverFrame {
    private record Line(BaseComponent[] components, int width) {}
    private record Glyph(TextComponent source, int offset, int codePoint, int width) {}

    private final CuriosPlugin plugin;

    HoverFrames(CuriosPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public BaseComponent[] render(Player subject, String frame, List<BaseComponent[]> lines) {
        if (!plugin.texturedMenu() || lines.isEmpty()) return null;
        FramePanels panels = plugin.framePanels();
        String style = panels.drawableFrame(frame, plugin.automaticFrame(subject));
        if (style == null) return null;
        int limit = panels.hoverTextWidth(style);
        var fitted = new ArrayList<Line>(lines.size());
        for (BaseComponent[] line : lines) {
            int width = Arrays.stream(line).mapToInt(component -> TextWidth.of(component.toPlainText(), component.isBold())).sum();
            if (width <= limit) fitted.add(new Line(line, width));
            else if (!wrap(line, limit, fitted)) return null;
        }
        int widest = fitted.stream().mapToInt(Line::width).max().orElse(0);
        var panel = panels.hoverPanel(style, fitted.size(), widest);
        int paddingRow = panel.header().isEmpty() ? spritePaddingRow(fitted) : -1;
        var output = new ArrayList<BaseComponent>();
        if (!panel.header().isEmpty()) output.add(glyph(panel.header(), panel.font()));
        for (int i = 0; i < fitted.size(); i++) {
            if (!output.isEmpty()) output.add(new TextComponent("\n"));
            output.add(glyph(panel.prefixes().get(i), panel.font()));
            output.addAll(Arrays.asList(fitted.get(i).components()));
            if (i == paddingRow) {
                int spaces = (limit - fitted.get(i).width()) / TextWidth.advance(' ', false);
                if (spaces > 0) output.add(glyph(" ".repeat(spaces) + "\u200c", "minecraft:default"));
            }
        }
        if (!panel.last().isEmpty()) {
            output.add(new TextComponent("\n"));
            output.add(glyph(panel.last(), panel.font()));
        }
        if (panel.blankAfter()) output.add(new TextComponent("\n"));
        return output.toArray(BaseComponent[]::new);
    }

    /**
     * Let the client position a fixed sprite by its width even when the text is short. The zero-width
     * space keeps the padding in the measured line. Use a blank row or text with known font advances.
     */
    private static int spritePaddingRow(List<Line> lines) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).width() == 0) return i;
        }
        for (int i = 0; i < lines.size(); i++) {
            if (Arrays.stream(lines.get(i).components()).allMatch(component ->
                    (component.getFont() == null || component.getFont().equals("minecraft:default"))
                            && component.toPlainText().codePoints().allMatch(cp -> cp >= ' ' && cp <= '~'))) return i;
        }
        return -1;
    }

    /** Wraps flat chat runs in pixels, preferring word and UUID boundaries. */
    private static boolean wrap(BaseComponent[] line, int limit, List<Line> output) {
        List<Glyph> glyphs = new ArrayList<>();
        for (BaseComponent component : line) {
            if (!(component instanceof TextComponent text) || text.getExtra() != null && !text.getExtra().isEmpty()) return false;
            String value = text.getText();
            for (int offset = 0; offset < value.length(); ) {
                int codePoint = value.codePointAt(offset);
                int width = TextWidth.advance(codePoint, text.isBold());
                if (width > limit) return false;
                glyphs.add(new Glyph(text, offset, codePoint, width));
                offset += Character.charCount(codePoint);
            }
        }

        for (int start = 0; start < glyphs.size(); ) {
            int end = start;
            int width = 0;
            int lastBreak = start;
            int breakWidth = 0;
            while (end < glyphs.size() && width + glyphs.get(end).width() <= limit) {
                Glyph glyph = glyphs.get(end++);
                width += glyph.width();
                if (Character.isWhitespace(glyph.codePoint()) || glyph.codePoint() == '-') {
                    lastBreak = end;
                    breakWidth = width;
                }
            }
            if (end < glyphs.size() && lastBreak > start) {
                end = lastBreak;
                width = breakWidth;
            }
            output.add(new Line(copyRuns(glyphs, start, end), width));
            start = end;
        }
        return true;
    }

    private static BaseComponent[] copyRuns(List<Glyph> glyphs, int start, int end) {
        var runs = new ArrayList<BaseComponent>();
        for (int index = start; index < end; ) {
            Glyph first = glyphs.get(index++);
            Glyph last = first;
            while (index < end && glyphs.get(index).source() == first.source()
                    && glyphs.get(index).offset() == last.offset() + Character.charCount(last.codePoint())) {
                last = glyphs.get(index++);
            }
            TextComponent run = first.source().duplicate();
            run.setText(first.source().getText().substring(first.offset(), last.offset() + Character.charCount(last.codePoint())));
            runs.add(run);
        }
        return runs.toArray(BaseComponent[]::new);
    }

    private static BaseComponent glyph(String value, String font) {
        var glyph = new TextComponent(value);
        glyph.setFont(font);
        glyph.setColor(ChatColor.WHITE);
        glyph.setBold(false);
        glyph.setItalic(false);
        return glyph;
    }
}
