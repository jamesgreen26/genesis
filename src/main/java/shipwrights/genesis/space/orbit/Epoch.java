package shipwrights.genesis.space.orbit;

/// Time in seconds, stored as the nearest double and its signed remainder.
public final class Epoch implements Comparable<Epoch> {
    private final double high;
    private final double low;

    private Epoch(double high, double low) {
        this.high = high == 0 ? 0 : high;
        this.low = low == 0 ? 0 : low;
    }

    public static Epoch at(double seconds) {
        if (!Double.isFinite(seconds)) throw new IllegalArgumentException("Nonfinite epoch");
        return new Epoch(seconds, 0);
    }

    /// Each game tick is 1/20 of a second.
    public static Epoch ofTicks(long ticks) {
        double roundedTicks = ticks;
        long tail = ticks % 2048;
        double lostTicks = tail - (roundedTicks - (double) (ticks - tail));
        double seconds = roundedTicks / 20;
        return normalized(seconds, (Math.fma(-20, seconds, roundedTicks) + lostTicks) / 20);
    }

    public Epoch plus(double dt) {
        if (!Double.isFinite(dt)) throw new IllegalArgumentException("Nonfinite time offset");
        double sum = finiteHead(high + dt);
        double carry = sumError(high, dt, sum);
        double tail = carry + low;
        double head = finiteHead(sum + tail);
        double remainder = sumError(sum, tail, head);
        double extra = sumError(carry, low, tail);
        double residual = remainder + extra;
        double error = sumError(remainder, extra, residual);
        if (residual != 0 && Math.signum(error) == Math.signum(residual)) {
            double adjacent = Math.nextAfter(head, Math.copySign(Double.POSITIVE_INFINITY, residual));
            double gap = adjacent - head;
            if (residual * 2 == gap && Double.isFinite(adjacent)) {
                return normalized(adjacent, (residual - gap) + error);
            }
        }
        return normalized(head, residual);
    }

    /// Returns signed seconds since the other epoch.
    public double since(Epoch other) {
        double sum = finiteHead(high - other.high);
        double tail = low - other.low;
        double carry = sumError(high, -other.high, sum);
        double middle = tail + carry;
        if (!Double.isFinite(middle)) return middle;
        double head = finiteHead(sum + middle);
        double error = sumError(sum, middle, head) + (sumError(tail, carry, middle) + sumError(low, -other.low, tail));
        return head + error;
    }

    public double remainder() { return low; }

    public static Epoch restore(double high, double low) {
        if (!Double.isFinite(high) || !Double.isFinite(low)) throw new IllegalArgumentException("Invalid saved epoch");
        Epoch value = normalized(high, low);
        if (value.high != high || value.low != low) throw new IllegalArgumentException("Noncanonical saved epoch");
        return value;
    }

    public double approximate() {
        return high;
    }

    /// Bounds the spacing between adjacent epochs in seconds for this high part.
    public double resolution() {
        return Math.ulp(0.5 * Math.ulp(high));
    }

    private static double finiteHead(double sum) {
        return Double.isInfinite(sum) ? Math.copySign(Double.MAX_VALUE, sum) : sum;
    }

    private static double sumError(double a, double b, double sum) {
        return Math.abs(a) >= Math.abs(b) ? b - (sum - a) : a - (sum - b);
    }

    private static Epoch normalized(double a, double b) {
        double sum = a + b;
        if (!Double.isFinite(sum)) throw new ArithmeticException("Epoch overflow");
        return new Epoch(sum, sumError(a, b, sum));
    }

    @Override
    public int compareTo(Epoch other) {
        int order = Double.compare(high, other.high);
        return order != 0 ? order : Double.compare(low, other.low);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof Epoch other && high == other.high && low == other.low;
    }

    @Override
    public int hashCode() {
        return 31 * Double.hashCode(high) + Double.hashCode(low);
    }
}
