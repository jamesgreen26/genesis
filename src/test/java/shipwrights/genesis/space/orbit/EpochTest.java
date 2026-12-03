package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class EpochTest {
    @Test
    void rebasingLongSearchesRetainsNanoseconds() {
        for (double start : new double[]{1e10, -1e10, 1e14, -1e14}) {
            Epoch origin = Epoch.at(start);
            Epoch time = origin;
            BigDecimal expected = new BigDecimal(start);
            for (double dt : new double[]{1e-9, 1e7, -3e-9, 8e-9, -1e7, -6e-9}) {
                Epoch previous = time;
                time = time.plus(dt);
                expected = expected.add(new BigDecimal(dt));
                assertEquals(expected.doubleValue(), time.approximate());
                assertEquals(dt, time.since(previous), Math.max(time.resolution(), Math.ulp(dt)));
                assertTrue(expected.subtract(exactValue(time)).abs().doubleValue() < 1e-8 / 500);
            }
            assertEquals(expected.subtract(new BigDecimal(start)).doubleValue(), time.since(origin), time.resolution());
        }
    }

    @Test
    void adjacentTicksRemainDistinctAcrossTheLongClock() {
        for (long tick : new long[]{Long.MIN_VALUE, -(1L << 54) - 3, -1, 0, 1, (1L << 54) + 3, Long.MAX_VALUE - 1}) {
            Epoch first = Epoch.ofTicks(tick), second = Epoch.ofTicks(tick + 1);
            BigDecimal expected = BigDecimal.valueOf(tick).divide(BigDecimal.valueOf(20));
            assertTrue(exactValue(first).subtract(expected).abs().doubleValue() <= first.resolution());
            assertEquals(0.05, second.since(first), Math.max(Math.ulp(0.05), first.resolution()));
            assertTrue(second.compareTo(first) > 0);
        }
        assertEquals(Epoch.at(1), Epoch.ofTicks(20));
    }

    @Test
    void halfUlpTiesNormalizeAndOrderAcrossDifferentHighParts() {
        double base = 1e14, next = Math.nextUp(base), half = (next - base) / 2;
        Epoch middle = Epoch.at(base).plus(half);
        Epoch same = Epoch.at(next).plus(-half);
        assertEquals(base, middle.approximate());
        assertEquals(middle, same);
        assertEquals(0, middle.compareTo(same));
        assertEquals(middle.hashCode(), same.hashCode());
        double step = Math.ulp(Math.nextDown(half));
        Epoch later = Epoch.at(next).plus(-Math.nextDown(half));
        assertEquals(next, later.approximate());
        assertTrue(middle.compareTo(later) < 0);
        assertEquals(step, later.since(middle));
        assertEquals(-step, middle.since(later));
        assertEquals(later, middle.plus(step));
        assertEquals(Epoch.at(-0.0), Epoch.at(0.0));
    }

    @Test
    void resolutionBoundsActualStepsAtBinEdgesAndZero() {
        for (double power : new double[]{0, Double.MIN_NORMAL, 1, 0x1p47, -0x1p47}) {
            for (double base : new double[]{Math.nextDown(power), power, Math.nextUp(power)}) {
                double gap = Math.nextUp(base) - base;
                Epoch middle = Epoch.at(base).plus(gap / 2);
                Epoch next = gap / 2 == 0 ? Epoch.at(Math.nextUp(base))
                        : Epoch.at(Math.nextUp(base)).plus(-Math.nextDown(gap / 2));
                assertTrue(next.since(middle) > 0);
                assertTrue(next.since(middle) <= middle.resolution());
                assertTrue(middle.resolution() <= Math.max(Double.MIN_VALUE, Math.scalb(Math.ulp(base), -52)));
            }
        }
        assertEquals(Double.MIN_VALUE, Epoch.at(0).resolution());
    }

    @Test
    void doubleConvenienceSamplesMatchExactRepresentableEpochs() {
        double base = 1e14;
        var origin = Epoch.at(base);
        CelestialMotion eph = new CelestialMotion() {
            public Vector3d position(String body, Epoch t) {
                double dt = t.since(origin);
                return new Vector3d(dt * dt / 2, 0, 0);
            }
            public Vector3d velocity(String body, Epoch t) { return new Vector3d(t.since(origin), 0, 0); }
            public double relativeSpeedBound(String body, Optional<String> frame, Epoch from, Epoch to) {
                return Math.max(Math.abs(from.since(origin)), Math.abs(to.since(origin)));
            }
            public double relativeAccelerationBound(String body, Optional<String> frame, Epoch from, Epoch to) { return 1; }
        };
        for (double t : new double[]{Math.nextDown(base), base, Math.nextUp(base)}) {
            double dt = t - base;
            assertEquals(dt * dt / 2, eph.position("body", t).x());
            assertEquals(dt, eph.velocity("body", t).x());
        }
        var before = origin.plus(-1e-9);
        var after = origin.plus(2e-9);
        assertEquals(-1e-9, eph.velocity("body", before).x());
        assertEquals(2e-9, eph.relativeSpeedBound("body", Optional.empty(), before, after));
    }

    @Test
    void rejectsNonfiniteEpochsAndUnrepresentableSums() {
        assertThrows(IllegalArgumentException.class, () -> Epoch.at(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> Epoch.at(0).plus(Double.POSITIVE_INFINITY));
        assertThrows(ArithmeticException.class, () -> Epoch.at(Double.MAX_VALUE).plus(Double.MAX_VALUE));
        assertEquals(Double.POSITIVE_INFINITY, Epoch.at(Double.MAX_VALUE).since(Epoch.at(-Double.MAX_VALUE)));
    }

    private static BigDecimal exactValue(Epoch time) {
        double high = time.approximate();
        return new BigDecimal(high).add(new BigDecimal(time.since(Epoch.at(high))));
    }
}
