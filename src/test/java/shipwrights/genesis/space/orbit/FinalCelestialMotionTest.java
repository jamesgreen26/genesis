package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class FinalCelestialMotionTest {
    @Test
    void acceleratedCentreRecedingFromDeadbandTangentIsClear() {
        Epoch start = Epoch.at(0);
        var eph = new CelestialMotion() {
            public Vector3d position(String id, Epoch t) {
                double dt = t.since(start);
                return new Vector3d(0, -dt * dt / 2, 0);
            }
            public Vector3d velocity(String id, Epoch t) { return new Vector3d(0, -t.since(start), 0); }
            public double relativeSpeedBound(String id, Optional<String> primary, Epoch from, Epoch to) {
                return Math.max(Math.abs(from.since(start)), Math.abs(to.since(start)));
            }
            public double relativeAccelerationBound(String id, Optional<String> primary, Epoch from, Epoch to) { return 1; }
        };
        var system = OrbitalSystem.builder().add("root", Optional.empty(), 34000, 1000, 0).build();
        var ship = new StateVector(new Vector3d(0, 1000 - 1e-8, 0), new Vector3d(200, 0, 0));
        assertInstanceOf(EventFinder.Clear.class, EventFinder.next(system, eph, Optional.empty(), ship, start, start.plus(1), 1000));
    }
}
