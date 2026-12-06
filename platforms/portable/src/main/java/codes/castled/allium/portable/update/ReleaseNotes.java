package codes.castled.allium.portable.update;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Release notes reduced to what an in-game changelog can show: headings, paragraphs and bullets made
 * of plain text spans, some bold and some code. Notes are written in Markdown on GitHub; links keep
 * their text, images and HTML are dropped, and nothing from the notes can become a click event,
 * a colour code or a placeholder. Only the sections for the server's platform are kept.
 */
public final class ReleaseNotes {

    /** Longest text kept for one block, and most blocks kept for one release. */
    static final int MAX_BLOCK_CHARS = 600;
    static final int MAX_BLOCKS = 60;

    public enum Kind { HEADING, PARAGRAPH, BULLET }

    public static final class Span {
        public final String text;
        public final boolean bold;
        public final boolean code;

        Span(String text, boolean bold, boolean code) {
            this.text = text;
            this.bold = bold;
            this.code = code;
        }
    }

    public static final class Block {
        public final Kind kind;
        /** 0 for a top-level bullet, 1 or 2 for nested ones. */
        public final int depth;
        public final List<Span> spans;

        Block(Kind kind, int depth, List<Span> spans) {
            this.kind = kind;
            this.depth = depth;
            this.spans = Collections.unmodifiableList(spans);
        }

        public String plain() {
            StringBuilder out = new StringBuilder();
            for (Span span : spans) out.append(span.text);
            return out.toString();
        }
    }

    private ReleaseNotes() {
    }

    /** The blocks of {@code markdown} that concern {@code platform}, capped at {@link #MAX_BLOCKS}. */
    public static List<Block> parse(String markdown, UpdatePlatform platform) {
        List<Block> out = new ArrayList<Block>();
        if (markdown == null) return out;
        boolean include = true;
        boolean truncated = false;
        Kind openKind = null;
        int openDepth = 0;
        StringBuilder open = new StringBuilder();
        boolean inFence = false;
        for (String rawLine : markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            String line = clean(rawLine);
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                inFence = !inFence;
                continue;
            }
            if (inFence) continue;
            int hashes = 0;
            while (hashes < trimmed.length() && trimmed.charAt(hashes) == '#') hashes++;
            if (hashes >= 1 && hashes <= 6 && trimmed.length() > hashes && trimmed.charAt(hashes) == ' ') {
                truncated |= flush(out, openKind, openDepth, open);
                openKind = null;
                String heading = trimmed.substring(hashes + 1).trim();
                include = platform == null || platform.coversHeading(heading);
                if (include) truncated |= add(out, new Block(Kind.HEADING, 0, spans(heading)));
                continue;
            }
            if (!include) continue;
            if (trimmed.isEmpty() || trimmed.startsWith("![") || trimmed.startsWith("<") || isRule(trimmed)) {
                truncated |= flush(out, openKind, openDepth, open);
                openKind = null;
                continue;
            }
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') indent++;
            String bullet = bulletText(trimmed);
            if (bullet != null) {
                truncated |= flush(out, openKind, openDepth, open);
                openKind = Kind.BULLET;
                openDepth = Math.min(2, indent / 2);
                open.append(bullet);
                continue;
            }
            if (openKind == null) openKind = Kind.PARAGRAPH;
            if (open.length() > 0) open.append(' ');
            open.append(trimmed);
        }
        truncated |= flush(out, openKind, openDepth, open);
        if (truncated) out.add(new Block(Kind.PARAGRAPH, 0, spans("…")));
        return out;
    }

    private static boolean flush(List<Block> out, Kind kind, int depth, StringBuilder text) {
        if (kind == null || text.length() == 0) {
            text.setLength(0);
            return false;
        }
        String value = text.toString().trim();
        text.setLength(0);
        if (value.length() > MAX_BLOCK_CHARS) value = value.substring(0, MAX_BLOCK_CHARS - 1).trim() + "…";
        return add(out, new Block(kind, depth, spans(value)));
    }

    private static boolean add(List<Block> out, Block block) {
        if (out.size() >= MAX_BLOCKS) return true;
        out.add(block);
        return false;
    }

    private static String bulletText(String trimmed) {
        if (trimmed.length() > 1 && (trimmed.charAt(0) == '-' || trimmed.charAt(0) == '*' || trimmed.charAt(0) == '+')
                && trimmed.charAt(1) == ' ') {
            return trimmed.substring(2).trim();
        }
        int digits = 0;
        while (digits < trimmed.length() && Character.isDigit(trimmed.charAt(digits))) digits++;
        if (digits > 0 && digits < trimmed.length() - 1 && (trimmed.charAt(digits) == '.' || trimmed.charAt(digits) == ')')
                && trimmed.charAt(digits + 1) == ' ') {
            return trimmed.substring(digits + 2).trim();
        }
        return null;
    }

    private static boolean isRule(String trimmed) {
        if (trimmed.length() < 3) return false;
        char c = trimmed.charAt(0);
        if (c != '-' && c != '*' && c != '_') return false;
        for (int i = 0; i < trimmed.length(); i++) if (trimmed.charAt(i) != c && trimmed.charAt(i) != ' ') return false;
        return true;
    }

    /** Drops control characters and the section sign, so nothing in the notes acts as a colour code. */
    private static String clean(String line) {
        StringBuilder out = new StringBuilder(line.length());
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\t') out.append("    ");
            else if (c == '§' || Character.isISOControl(c)) continue;
            else out.append(c);
        }
        return out.toString();
    }

    /** Splits inline Markdown into spans: {@code **bold**}, {@code `code`} and {@code [text](link)}. */
    static List<Span> spans(String text) {
        List<Span> out = new ArrayList<Span>();
        StringBuilder current = new StringBuilder();
        boolean bold = false;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '`') {
                int end = text.indexOf('`', i + 1);
                if (end > i) {
                    emit(out, current, bold, false);
                    out.add(new Span(text.substring(i + 1, end), bold, true));
                    i = end + 1;
                    continue;
                }
            }
            if ((c == '*' || c == '_') && i + 1 < text.length() && text.charAt(i + 1) == c) {
                emit(out, current, bold, false);
                bold = !bold;
                i += 2;
                continue;
            }
            if (c == '[') {
                int close = text.indexOf(']', i + 1);
                if (close > i && close + 1 < text.length() && text.charAt(close + 1) == '(') {
                    int end = text.indexOf(')', close + 2);
                    if (end > close) {
                        current.append(text, i + 1, close);
                        i = end + 1;
                        continue;
                    }
                }
            }
            if (c == '\\' && i + 1 < text.length() && "\\`*_[]()#+-.!<>".indexOf(text.charAt(i + 1)) >= 0) {
                current.append(text.charAt(i + 1));
                i += 2;
                continue;
            }
            current.append(c);
            i++;
        }
        emit(out, current, bold, false);
        return out;
    }

    private static void emit(List<Span> out, StringBuilder text, boolean bold, boolean code) {
        if (text.length() == 0) return;
        out.add(new Span(text.toString(), bold, code));
        text.setLength(0);
    }
}
