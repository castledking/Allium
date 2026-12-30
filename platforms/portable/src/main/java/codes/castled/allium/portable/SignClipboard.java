package codes.castled.allium.portable;

/** An immutable snapshot of a sign face or one of its rows. Row numbers are zero-based, -1 means all. */
public final class SignClipboard {
    private final String[] text;
    private final int source;

    public SignClipboard(String[] lines, int source) {
        this.source = source;
        text = source < 0 ? lines.clone() : new String[]{lines[source]};
    }

    /** A single copied row defaults to its original slot. A full copy can also paste just one matching row. */
    public String[] paste(String[] current, int destination) {
        if (source < 0 && destination < 0) return text.clone();
        int row = destination < 0 ? source : destination;
        String[] result = current.clone();
        result[row] = text[source < 0 ? row : 0];
        return result;
    }
}
