package shipwrights.genesis.space;

/// Hides the server correcting the client's day time. The client moves its day time on by itself each tick, and every
/// second takes the server's as it is; as the two tick out of step, that jumps it a tick or so either way, and every
/// celestial with it. This takes each jump back out, then fades it back in, so the time catches up smoothly instead.
public final class TimeSmoothing {

    /// How long a correction takes to fade to 1/e of itself, in milliseconds
    private static final double FADE_MILLIS = 500;

    /// Larger corrections, in ticks, are the time being set or skipped rather than drifting, and are shown at once
    private static final long MAX_SMOOTHED_TICKS = 100;

    /// How far the time shown is from the level's, in ticks, as of {@link #since}
    private double offset;
    private double since;

    /// The day time jumped by {@code ticks} at {@code nowMillis}
    public void jumped(long ticks, double nowMillis) {
        offset = Math.abs(ticks) > MAX_SMOOTHED_TICKS ? 0 : offset(nowMillis) - ticks;
        since = nowMillis;
    }

    /// How far, in ticks, the time shown at {@code nowMillis} is from the level's
    public double offset(double nowMillis) {
        if (offset == 0) return 0;
        return offset * Math.exp(-Math.max(0, nowMillis - since) / FADE_MILLIS);
    }

    /// A level whose day time is smoothed
    public interface Smoothed {
        /// How far, in ticks, the day time shown now is from the level's
        double genesis$dayTimeOffset();
    }
}
