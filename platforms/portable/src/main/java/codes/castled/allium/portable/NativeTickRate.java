package codes.castled.allium.portable;

/**
 * Ticks per second over the last minute, measured from the server tick callback rather than read
 * from the game, whose tick-time API differs between versions ({@code /gc}).
 */
public final class NativeTickRate {
    /** A minute of ticks at full speed. */
    static final int WINDOW = 1200;

    private final long[] times = new long[WINDOW];
    private int next;
    private int count;

    /** Records a finished tick at {@code nanos} ({@link System#nanoTime()}). */
    public synchronized void tick(long nanos) {
        times[next] = nanos;
        next = (next + 1) % WINDOW;
        if (count < WINDOW) count++;
    }

    /** The average ticks per second since the oldest recorded tick, at most 20; null before two ticks. */
    public synchronized Double perSecond() {
        if (count < 2) return null;
        long newest = times[(next - 1 + WINDOW) % WINDOW];
        long oldest = times[count < WINDOW ? 0 : next];
        long elapsed = newest - oldest;
        if (elapsed <= 0) return null;
        double rate = (count - 1) * 1_000_000_000D / elapsed;
        return Math.min(20D, rate);
    }
}
