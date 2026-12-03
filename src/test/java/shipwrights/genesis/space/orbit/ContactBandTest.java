package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ContactBandTest {
    private static final Optional<String> FRAME = Optional.of("star");
    private static final CelestialMotion CENTRES = new CelestialMotion() {
        public Vector3dc position(String id, Epoch t) { return new Vector3d(0, id.equals("marker") ? 10000 : 0, 0); }
        public Vector3dc velocity(String id, Epoch t) { return new Vector3d(); }
        public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 0; }
        public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 0; }
    };

    @Test
    void shortPassInsideSafetyToleranceWithBothEndpointsOutside() {
        var system = OrbitalSystem.builder().add("star", Optional.empty(), 34000, 1e6, 10)
                .add("marker", FRAME, 0, 200, 100).build();
        var state = new StateVector(new Vector3d(-0.0002, 10000, 100 + 9.9e-9), new Vector3d(100, 0, 0));
        var event = assertInstanceOf(EventFinder.Found.class, EventFinder.next(system, CENTRES, FRAME, state, 0, 4e-6, 200)).event();
        assertEquals(EventFinder.Kind.MINIMUM_RADIUS, event.kind());
        assertEquals("marker", event.body());
        double band = 100 + 1e-8, impact = state.position().z();
        double chord = Math.sqrt((band - impact) * (band + impact));
        double expectedTime = (-state.position().x() - chord) / state.velocity().x();
        assertTrue(event.time() > 0 && event.time() < 2e-6);
        assertEquals(expectedTime, event.time(), 1e-7);
    }

    @Test
    void tangentAtExactPenetrationThresholdDoesNotEnter() {
        var system = OrbitalSystem.builder().add("star", Optional.empty(), 34000, 1000, 0).build();
        var state = new StateVector(new Vector3d(0, 1000 - 1e-8, 0), new Vector3d(200, 0, 0));
        assertInstanceOf(EventFinder.Clear.class, EventFinder.next(system, CENTRES, Optional.empty(), state, 0, 1, 200));
    }

    @Test
    void movingCentreFirstContactMatchesRelativeChord() {
        var system = OrbitalSystem.builder().add("marker", Optional.empty(), 0, 0, 100).build();
        CelestialMotion eph = new CelestialMotion() {
            public Vector3dc position(String id, Epoch t) { return new Vector3d(250 * t.since(Epoch.at(0)), 0, 0); }
            public Vector3dc velocity(String id, Epoch t) { return new Vector3d(250, 0, 0); }
            public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 250; }
            public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 0; }
        };
        var ship = new StateVector(new Vector3d(250, 96, 0), new Vector3d(-50, 0, 0));
        var event = assertInstanceOf(EventFinder.Found.class,
                EventFinder.next(system, eph, Optional.empty(), ship, 0, 3, 4096)).event();
        double band = 100 + 1e-8, chord = Math.sqrt((band - 96) * (band + 96));
        assertEquals("marker", event.body());
        assertEquals(EventFinder.Kind.MINIMUM_RADIUS, event.kind());
        assertEquals((250 - chord) / 300, event.time(), 1e-7);
    }

    @Test
    void nearTangentUsesOnePenetrationThreshold() {
        var system = OrbitalSystem.builder().add("star", Optional.empty(), 34000, 100, 0).build();
        for (double penetration : new double[]{0.8e-8, 1.2e-8}) {
            var state = new StateVector(new Vector3d(-0.002, 100 - penetration, 0), new Vector3d(100, 0, 0));
            var result = EventFinder.next(system, CENTRES, Optional.empty(), state, 0, 4e-5, 200);
            if (penetration < 1e-8) assertInstanceOf(EventFinder.Clear.class, result);
            else assertEquals(EventFinder.Kind.ENTRY, assertInstanceOf(EventFinder.Found.class, result).event().kind());
        }
    }
}
