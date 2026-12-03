package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.*;

class BoundarySearchTest {
    private static final Optional<String> FREE = Optional.empty();
    private static final Optional<String> STAR = Optional.of("star");
    private static final double BRACKET = 1e-7;

    private static CelestialMotion stationary(Map<String, Double> x) {
        return new CelestialMotion() {
            public Vector3dc position(String id, Epoch t) { return new Vector3d(x.getOrDefault(id, 0.0), 0, 0); }
            public Vector3dc velocity(String id, Epoch t) { return new Vector3d(); }
            public double relativeSpeedBound(String id, Optional<String> primary, Epoch from, Epoch to) { return 0; }
            public double relativeAccelerationBound(String id, Optional<String> primary, Epoch from, Epoch to) { return 0; }
        };
    }

    @Test
    void speedOnlyCertificateFindsAcceleratingCentreThatReturnsToStart() {
        var system = OrbitalSystem.builder().add("star", FREE, 1e8, 200, 50).build();
        var eph = new CelestialMotion() {
            public Vector3dc position(String id, Epoch t) { return new Vector3d(600 * Math.cos(t.since(Epoch.at(0)) / 2), 0, 0); }
            public Vector3dc velocity(String id, Epoch t) { return new Vector3d(-300 * Math.sin(t.since(Epoch.at(0)) / 2), 0, 0); }
            public double relativeSpeedBound(String id, Optional<String> p, Epoch from, Epoch to) { return 300; }
            public double relativeAccelerationBound(String id, Optional<String> p, Epoch from, Epoch to) { return Double.POSITIVE_INFINITY; }
        };
        var ship = new StateVector(new Vector3d(), new Vector3d());
        for (int sign : new int[]{1, -1}) {
            var event = assertInstanceOf(EventFinder.Found.class,
                    EventFinder.next(system, eph, FREE, ship, 0, sign * 4 * Math.PI, 256)).event();
            assertEquals(EventFinder.Kind.ENTRY, event.kind());
            assertEquals(sign * 2 * Math.acos(1.0 / 3), event.time(), BRACKET);
        }
    }

    @Test
    void oneUnitResumptionsCanFinishAnEntireFlyby() {
        var system = OrbitalSystem.builder().add("star", FREE, 34000, 300, 50).build();
        var eph = stationary(Map.of());
        double q = 150, k = Math.sqrt(2 * q * q * q / 34000), entry = 4, end = 60;
        var entryVelocity = new Vector3d(q / k, q / k, 0);
        var initial = new StateVector(new Vector3d(0, -2 * q, 0).fma(-entry, entryVelocity), entryVelocity);
        double d = Math.sqrt(300 * 1.001 / q - 1);
        double exit = entry + k * (4.0 / 3 + d + d * d * d / 3);
        var exitVelocity = new Vector3d(-d, 1, 0).mul(2 * q / (k * (1 + d * d)));
        var finalPosition = new Vector3d(q * (1 - d * d), 2 * q * d, 0).fma(end - exit, exitVelocity);
        var primary = FREE;
        var state = initial;
        double t = 0;
        var events = new ArrayList<EventFinder.Event>();
        for (int i = 0; i < 2000; i++) {
            var piece = PatchedConicPropagator.advance(system, eph, primary, state, t, end, 1);
            events.addAll(piece.events());
            if (piece.status() == PatchedConicPropagator.Status.COMPLETE) {
                assertEquals(List.of(EventFinder.Kind.ENTRY, EventFinder.Kind.EXIT), events.stream().map(EventFinder.Event::kind).toList());
                assertEquals(List.of("star", "star"), events.stream().map(EventFinder.Event::body).toList());
                assertEquals(entry, events.get(0).time(), BRACKET);
                assertEquals(exit, events.get(1).time(), 2 * BRACKET);
                assertEquals(FREE, piece.primary());
                assertEquals(end, piece.time());
                double velocityError = 2 * BRACKET * 34000 / (q * q);
                assertEquals(0, finalPosition.distance(piece.state().position()), end * velocityError);
                assertEquals(0, exitVelocity.distance(piece.state().velocity()), velocityError);
                return;
            }
            assertEquals(PatchedConicPropagator.Status.DEFERRED, piece.status());
            assertTrue(piece.time() > t || !piece.events().isEmpty());
            primary = piece.primary();
            state = piece.state();
            t = piece.time();
        }
        fail("Did not finish the flyby");
    }

    @Test
    void exteriorIndependentBodyCannotCaptureShipInsideRoot() {
        var system = OrbitalSystem.builder().add("star", FREE, 1e8, 10000, 100)
                .independent("outside", 34000, 100, OptionalDouble.of(2000)).build();
        var ship = new StateVector(new Vector3d(9500, 0, 0), new Vector3d(0, 50, 0));
        var result = PatchedConicPropagator.advance(system, stationary(Map.of("outside", 11000.0)), STAR, ship, 0, 1, 100);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status());
        assertEquals(STAR, result.primary());
        assertTrue(result.events().isEmpty());
    }

    @Test
    void nonGravitatingChildStillHasMinimumRadius() {
        var system = OrbitalSystem.builder().add("star", FREE, 1e8, 100000, 500)
                .add("marker", STAR, 0, 500, 150).build();
        var ship = new StateVector(new Vector3d(9000, 0, 0), new Vector3d(200, 0, 0));
        var result = PatchedConicPropagator.advance(system, stationary(Map.of("marker", 10000.0)), STAR, ship, 0, 10, 200);
        assertEquals(PatchedConicPropagator.Status.MINIMUM_RADIUS, result.status());
        assertEquals("marker", result.events().get(0).body());
        assertEquals(9850, result.state().position().x(), 200 * BRACKET);
    }
}
