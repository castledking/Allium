package codes.castled.allium.condition;

/** A condition that cannot be read. The message names the problem and its column. */
public final class ConditionSyntaxException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    private final int column;

    ConditionSyntaxException(String problem, int column) {
        super(problem + " at column " + column);
        this.column = column;
    }

    /** The 1-based column the problem starts at. */
    public int column() {
        return column;
    }
}
