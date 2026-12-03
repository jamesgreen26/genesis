package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class EpochResolutionTest {
    private static final Optional<String> FREE = Optional.empty();
    private static final double CONTACT = 1e-8, BRACKET = 1e-7;

    private static class Linear implements CelestialMotion {
        private final Epoch origin;
        private final double speed;

        Linear(Epoch origin, double speed) { this.origin = origin; this.speed = speed; }

        public Vector3d position(String body, Epoch t) { return new Vector3d(speed * t.since(origin), 0, 0); }
        public Vector3d velocity(String body, Epoch t) { return new Vector3d(speed, 0, 0); }
        public double relativeSpeedBound(String body, Optional<String> frame, Epoch from, Epoch to) { return speed; }
        public double relativeAccelerationBound(String body, Optional<String> frame, Epoch from, Epoch to) { return 0; }
    }

    @Test
    void physicalFlybyBetweenAdjacentDoubleEpochsIsFound() {
        var system = OrbitalSystem.builder().add("marker", FREE, 0, 0, 100).build();
        for (double base : new double[]{1e8, 1e14}) {
            var start = Epoch.at(base);
            var eph = new Linear(start, 500);
            double width = Math.ulp(base), x = 250 * width, y = Math.nextDown(100 + CONTACT);
            var ship = new StateVector(new Vector3d(x, y, 0), new Vector3d());
            assertTrue(Math.hypot(x, y) > 100 + CONTACT);
            var e = assertInstanceOf(EventFinder.Found.class, EventFinder.next(system, eph, FREE, ship, start, start.plus(width), 4096)).event();
            assertEquals(EventFinder.Kind.MINIMUM_RADIUS, e.kind());
            assertEquals("marker", e.body());
            double elapsed = e.epoch().since(start);
            double band = 100 + CONTACT, chord = Math.sqrt((band - y) * (band + y));
            assertTrue(elapsed > 0 && elapsed < width);
            assertEquals((x - chord) / 500, elapsed, BRACKET);
            assertTrue(ship.position().distance(eph.position("marker", e.epoch())) <= Math.nextUp(band));
        }
    }

    @Test
    void splitTimeFailsClosedWhenEvenTheRemainderCannotResolveContact() {
        double huge = 1e30;
        Epoch start = Epoch.at(huge).plus(Math.ulp(huge) / 4);
        var system = OrbitalSystem.builder().add("marker", FREE, 0, 0, 1).build();
        var eph = new Linear(start, 500);
        var ship = new StateVector(new Vector3d(5, 0, 0), new Vector3d());
        var failure = assertInstanceOf(EventFinder.Failure.class,
                EventFinder.next(system, eph, FREE, ship, start, start.plus(0.1), 4096));
        assertTrue(failure.diagnostic().contains("NUMERIC_RANGE"));
        assertEquals(start, failure.epoch());
        assertEquals(ship, failure.state());
    }

    @Test
    void movingOneBlockSurfaceAtCoarseEpochCannotBeSkipped() {
        Epoch start = Epoch.at(1e14);
        var system = OrbitalSystem.builder().add("marker", FREE, 0, 0, 1).build();
        var eph = new Linear(start, 500);
        double width = Math.ulp(1e14), x = 250 * width;
        var ship = new StateVector(new Vector3d(x, 0, 0), new Vector3d());
        var event = assertInstanceOf(EventFinder.Found.class,
                EventFinder.next(system, eph, FREE, ship, start, start.plus(width), 4096)).event();
        assertEquals(EventFinder.Kind.MINIMUM_RADIUS, event.kind());
        assertEquals("marker", event.body());
        assertEquals((x - 1 - CONTACT) / 500, event.epoch().since(start), BRACKET);
    }

    @Test
    void deferredStateResumesAtSubUlpEpoch() {
        var start = Epoch.at(1e14);
        var system = OrbitalSystem.builder().add("marker", FREE, 0, 0, 100).build();
        var eph = new Linear(start, 0) {
            public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 300; }
            public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) { return Double.POSITIVE_INFINITY; }
        };
        var ship = new StateVector(new Vector3d(100.1, 0, 0), new Vector3d(-100, 0, 0));
        var end = start.plus(0.01);
        var prefix = assertInstanceOf(EventFinder.Deferred.class, EventFinder.next(system, eph, FREE, ship, start, end, 1));
        assertTrue(prefix.epoch().compareTo(start) > 0);
        assertEquals(start.approximate(), prefix.time());
        assertEquals(ship.position().fma(prefix.epoch().since(start), ship.velocity(), new Vector3d()), prefix.state().position());
        var hit = assertInstanceOf(EventFinder.Found.class,
                EventFinder.next(system, eph, FREE, prefix.state(), prefix.epoch(), end, 4096)).event();
        assertEquals((100.1 - (100 + CONTACT)) / 100, hit.epoch().since(start), BRACKET);
    }

    @Test
    void doubleEndpointSearchStillResolvesOscillatingSubUlpMinimumRadius() {
        double base = 1e11, width = Math.ulp(base), omega = 2 * Math.PI / (width / 4);
        var start = Epoch.at(base);
        var eph = new Oscillating(start, omega);
        var system = OrbitalSystem.builder().add("marker", FREE, 0, 0, 100).build();
        var ship = new StateVector(new Vector3d(100 + CONTACT + 500 / omega, 0, 0), new Vector3d());
        var event = assertInstanceOf(EventFinder.Found.class,
                EventFinder.next(system, eph, FREE, ship, base, Math.nextUp(base), 4096)).event();
        assertEquals(EventFinder.Kind.MINIMUM_RADIUS, event.kind());
        assertEquals("marker", event.body());
        assertEquals(base, event.time());
        assertEquals(width / 16, event.epoch().since(start), BRACKET);
        assertTrue(ship.position().distance(eph.position("marker", event.epoch())) <= Math.nextUp(100 + CONTACT));
    }

    private record Oscillating(Epoch origin, double omega) implements CelestialMotion {
        public Vector3d position(String id, Epoch t) {
            return new Vector3d(500 / omega * (1 - Math.cos(omega * t.since(origin))), 0, 0);
        }
        public Vector3d velocity(String id, Epoch t) {
            return new Vector3d(500 * Math.sin(omega * t.since(origin)), 0, 0);
        }
        public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 500; }
        public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 500 * omega; }
    }

    @Test
    void immediateExitUsesSubUlpPrimaryVelocityAtHandoff() {
        var start = Epoch.at(1e8);
        var exit = start.plus(1e-12);
        var eph = new Oscillating(start, Math.PI / (2 * 1e-12));
        var system = OrbitalSystem.builder().add("root", FREE, 34000, 1000, 0).build();
        var ship = new StateVector(new Vector3d(1002, 0, 0), new Vector3d(10, 0, 0));
        var result = PatchedConicPropagator.advance(system, eph, Optional.of("root"), ship, exit, exit, 256);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status());
        assertEquals(FREE, result.primary());
        assertEquals(1, result.events().size());
        assertEquals(EventFinder.Kind.EXIT, result.events().get(0).kind());
        assertEquals(exit, result.events().get(0).epoch());
        assertEquals(510, result.state().velocity().x(), Math.ulp(510.0));
    }

    @Test
    void primaryAtUsesSubUlpRootDisplacement() {
        double base = 1e11, width = Math.ulp(base);
        var start = Epoch.at(base);
        var eph = new Linear(start, 500);
        var system = OrbitalSystem.builder().add("root", FREE, 34000, 1000, 0).build();
        var query = new Vector3d(1000 + 500 * width / 8, 0, 0);
        assertEquals(FREE, system.primaryAt(query, base, eph, FREE));
        assertEquals(Optional.of("root"), system.primaryAt(query, start.plus(width / 4), eph, FREE));
    }

    @Test
    void coarseRootEntryAndResidualArcKeepTheirDistinctEpochs() {
        var start = Epoch.at(1e14);
        var system = OrbitalSystem.builder().add("root", FREE, 34000, 1000, 100).build();
        var eph = new Linear(start, 0);
        var ship = new StateVector(new Vector3d(1001, 0, 0), new Vector3d(-100, 0, 0));
        double duration = Math.ulp(1e14);
        var end = start.plus(duration);
        var result = PatchedConicPropagator.advance(system, eph, FREE, ship, start, end, 4096);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status());
        assertEquals(Optional.of("root"), result.primary());
        assertEquals(0, result.epoch().since(end));
        assertEquals(1, result.events().size());
        var event = result.events().get(0);
        assertEquals(EventFinder.Kind.ENTRY, event.kind());
        assertEquals("root", event.body());
        assertEquals(0.01, event.epoch().since(start), BRACKET);
        assertEquals(new Vector3d(ship.position()).fma(event.epoch().since(start), ship.velocity()), event.state().position());
        assertEquals(end.approximate(), event.time());
        double rest = duration - 0.01, aMin = 34000.0 / (1000 * 1000), aMax = 34000.0 / (999 * 999);
        double drift = 1001 - 100 * duration, error = aMax * BRACKET;
        assertEquals(drift - 0.5 * aMin * rest * rest, result.state().position().x(),
                0.5 * (aMax - aMin) * rest * rest + error * rest);
        assertEquals(-100 - aMin * rest, result.state().velocity().x(), (aMax - aMin) * rest + error);
    }

    @Test
    void movingMoonContactAfterTenMillionSecondsUsesExactCelestialMotionEpoch() {
        double r = 500000, mu = 1e8, v = Math.sqrt(mu / r), travel = 1e7, residual = 6e-7;
        var start = Epoch.at(1e10);
        var expected = start.plus(travel).plus(residual);
        double angle = (v / r) * (travel + residual);
        var moonAtContact = new Vector3d(r * Math.cos(angle), r * Math.sin(angle), 200);
        var eph = new Linear(expected, 500) {
            public Vector3d position(String id, Epoch t) {
                return id.equals("moon") ? new Vector3d(moonAtContact).add(0, 0, -500 * t.since(expected)) : new Vector3d();
            }
            public Vector3d velocity(String id, Epoch t) { return id.equals("moon") ? new Vector3d(0, 0, -500) : new Vector3d(); }
        };
        var root = Optional.of("root");
        var system = OrbitalSystem.builder().add("root", FREE, mu, 1e6, 100).add("moon", root, 34000, 200, 100).build();
        var ship = new StateVector(new Vector3d(r, 0, 0), new Vector3d(0, v, 0));
        var event = assertInstanceOf(EventFinder.Found.class, EventFinder.next(system, eph, root, ship, start, expected.plus(1), 16384)).event();
        assertEquals(EventFinder.Kind.ENTRY, event.kind());
        assertEquals("moon", event.body());
        assertEquals(0, event.epoch().since(expected), BRACKET);
        assertEquals(200, event.state().position().distance(eph.position("moon", event.epoch())), CONTACT + (500 + v) * BRACKET);
    }
}
