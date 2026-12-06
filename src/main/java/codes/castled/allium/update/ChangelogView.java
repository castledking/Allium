package codes.castled.allium.update;

import codes.castled.allium.portable.update.Release;
import codes.castled.allium.portable.update.ReleaseNotes;
import codes.castled.allium.portable.update.UpdatePlatform;

import java.util.ArrayList;
import java.util.List;

/**
 * A changelog ready to show: a title, lines and buttons, independent of how it is shown (a Paper
 * dialog, a book or chat). Lines from release notes are literal text; only lines Allium writes from
 * the language file ({@link Line#formatted}) are parsed for colour codes.
 */
public record ChangelogView(String title, List<Line> lines, List<Button> buttons) {

    public enum Style { RELEASE, SUBTITLE, HEADING, PARAGRAPH, BULLET, NOTE }

    public record Run(String text, boolean bold, boolean code) {
    }

    /** One line; when {@code formatted}, its single run is language-file text with colour codes. */
    public record Line(Style style, int depth, List<Run> runs, boolean formatted) {
        public String plain() {
            StringBuilder out = new StringBuilder();
            for (Run run : runs) out.append(run.text());
            return out.toString();
        }
    }

    /**
     * A button: it runs {@code command} as the viewer, opens {@code url}, or (with neither) just
     * closes the view. {@code label} and {@code hover} are language-file text.
     */
    public record Button(String label, String hover, String command, String url) {
        public boolean closes() {
            return command == null && url == null;
        }
    }

    /** Most lines in one view; long histories are cut with a note. */
    static final int MAX_LINES = 160;

    /** Builds the lines for {@code releases} (newest first) with headers from {@code header}. */
    public static List<Line> releaseLines(List<Release> releases, UpdatePlatform platform, HeaderText header) {
        List<Line> out = new ArrayList<>();
        for (Release release : releases) {
            if (!out.isEmpty()) out.add(new Line(Style.PARAGRAPH, 0, List.of(new Run(" ", false, false)), false));
            out.add(new Line(Style.RELEASE, 0, List.of(new Run(header.release(release), false, false)), true));
            String subtitle = subtitle(release.title);
            if (!subtitle.isEmpty()) out.add(new Line(Style.SUBTITLE, 0, List.of(new Run(subtitle, false, false)), false));
            for (ReleaseNotes.Block block : ReleaseNotes.parse(release.body, platform)) {
                Style style = switch (block.kind) {
                    case HEADING -> Style.HEADING;
                    case BULLET -> Style.BULLET;
                    case PARAGRAPH -> Style.PARAGRAPH;
                };
                List<Run> runs = new ArrayList<>();
                for (ReleaseNotes.Span span : block.spans) runs.add(new Run(span.text, span.bold, span.code));
                out.add(new Line(style, block.depth, runs, false));
            }
            if (out.size() >= MAX_LINES) {
                out = new ArrayList<>(out.subList(0, MAX_LINES));
                out.add(new Line(Style.NOTE, 0, List.of(new Run("…", false, false)), false));
                break;
            }
        }
        return out;
    }

    /** "Allium v1.0.5 — Tab completion fixes" becomes "Tab completion fixes". */
    static String subtitle(String title) {
        if (title == null) return "";
        for (String dash : new String[]{" — ", " – ", " - "}) {
            int at = title.indexOf(dash);
            if (at >= 0) return clean(title.substring(at + dash.length()));
        }
        return "";
    }

    private static String clean(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length() && out.length() < 160; i++) {
            char c = text.charAt(i);
            if (c != '§' && !Character.isISOControl(c)) out.append(c);
        }
        return out.toString().trim();
    }

    /** The language-file header for one release, such as "&dAllium 1.1.2 &8· &72026-12-05". */
    public interface HeaderText {
        String release(Release release);
    }
}
