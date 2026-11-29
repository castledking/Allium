package codes.castled.allium.portable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One chat line made of parts, each optionally clickable (running or suggesting a command) and with
 * optional hover text. Text uses section-sign colour codes. Loaders without click events send
 * {@link #plain()}.
 */
public final class NativeText {
    /** A run of text with its own click and hover. */
    public static final class Part {
        public final String text;
        /** The command a click runs or suggests; null for none. */
        public final String command;
        /** Whether a click runs {@link #command} (true) or puts it in the chat box (false). */
        public final boolean run;
        /** Hover text; null for none. */
        public final String hover;

        Part(String text, String command, boolean run, String hover) {
            this.text = text == null ? "" : text;
            this.command = command;
            this.run = run;
            this.hover = hover;
        }

        public boolean interactive() {
            return command != null || hover != null;
        }
    }

    private final List<Part> parts = new ArrayList<Part>();

    public static NativeText of(String text) {
        return new NativeText().append(text);
    }

    /** {@code text} that runs {@code command} when clicked. */
    public static NativeText running(String text, String command, String hover) {
        return new NativeText().append(text, command, true, hover);
    }

    /** {@code text} that puts {@code command} in the chat box when clicked. */
    public static NativeText suggesting(String text, String command, String hover) {
        return new NativeText().append(text, command, false, hover);
    }

    public NativeText append(String text) {
        parts.add(new Part(text, null, false, null));
        return this;
    }

    public NativeText append(String text, String command, boolean run, String hover) {
        parts.add(new Part(text, command, run, hover));
        return this;
    }

    public List<Part> parts() {
        return Collections.unmodifiableList(parts);
    }

    /** The text alone, colour codes kept. */
    public String plain() {
        StringBuilder out = new StringBuilder();
        for (Part part : parts) out.append(part.text);
        return out.toString();
    }
}
