package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.*;

class CoastArcTest {
    @Test
    void checkpointPreservesEpochAndCircularPhase() {
        var t = Epoch.ofTicks(Long.MAX_VALUE).plus(1e-7);
        assertEquals(t, Epoch.restore(t.approximate(), t.remainder()));
        var system = OrbitalSystem.builder().root("p", 160000, 1, OptionalDouble.of(1000)).build();
        var motion = CelestialMotion.stationary(new Vector3d());
        var start = new CoastArc(t, Optional.of("p"), new StateVector(new Vector3d(64, 0, 0), new Vector3d(0, 0, 50)), null);
        var end = start.advance(system, motion, t.plus(8), 1);
        assertEquals(0, end.relative().position().distance(64 * Math.cos(6.25), 0, 64 * Math.sin(6.25)), 1e-8);
    }
    @Test
    void nonDimensionalContactStopsOutsideForAllLaterEpochs() {
        var system = OrbitalSystem.builder().root("sun", 1000, 10, OptionalDouble.of(200)).build();
        var motion = CelestialMotion.stationary(new Vector3d());
        var t = Epoch.at(0);
        var start =
                new CoastArc(t, Optional.of("sun"), new StateVector(new Vector3d(35, 0, 0), new Vector3d(-8, 0, 0)), null);
        var end = start.advance(system, motion, t.plus(4), 2);
        assertEquals("sun", end.contact());
        assertTrue(end.relative().position().length() > 12);
        assertEquals(0, end.relative().velocity().length());
        assertSame(end, end.advance(system, motion, t.plus(40), 2));
    }
}
