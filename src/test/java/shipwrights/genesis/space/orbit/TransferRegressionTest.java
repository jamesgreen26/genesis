package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static shipwrights.genesis.space.orbit.EventFinder.Kind.ENTRY;
import static shipwrights.genesis.space.orbit.EventFinder.Kind.EXIT;

class TransferRegressionTest {
    private static final Optional<String> FREE = Optional.empty(), ROOT = Optional.of("root");
    private static final double MU = 34000, BRACKET = 1e-7;
    private static final int BUDGET = 4096;

    private static class Linear implements CelestialMotion {
        private final Map<String, Vector3d> origins, velocities;

        Linear(Map<String, Vector3d> origins, Map<String, Vector3d> velocities) {
            this.origins = origins;
            this.velocities = velocities;
        }

        public Vector3d position(String id, Epoch t) {
            return new Vector3d(origins.get(id)).fma(t.since(Epoch.at(0)), velocity(id, t));
        }

        public Vector3d velocity(String id, Epoch t) { return new Vector3d(velocities.getOrDefault(id, new Vector3d())); }

        public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) {
            return velocity(id, from).distance(frame.map(p -> velocity(p, from)).orElseGet(Vector3d::new));
        }

        public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 0; }
    }

    private static Linear fixed(Map<String, Vector3d> origins) { return new Linear(origins, Map.of()); }

    @Test
    void coincidentTouchDoesNotStealOtherRootsEntry() {
        var system = OrbitalSystem.builder().add("touch", FREE, MU, 100, 0).add("enter", FREE, MU, 200, 0).build();
        var eph = fixed(Map.of("touch", new Vector3d(-200, 100, 0), "enter", new Vector3d()));
        var ship = new StateVector(new Vector3d(-400, 0, 0), new Vector3d(200, 0, 0));
        var result = PatchedConicPropagator.advance(system, eph, FREE, ship, 0, 1 + BRACKET, BUDGET);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status(), result::diagnostic);
        assertEquals(Optional.of("enter"), result.primary());
        assertEquals(1, result.events().size());
        var e = result.events().get(0);
        assertEquals(ENTRY, e.kind());
        assertEquals("enter", e.body());
        assertEquals(1, e.time(), BRACKET);
    }

    @Test
    void inactiveGrandchildStillStopsFlightAtItsPhysicalSurface() {
        var system = OrbitalSystem.builder().add("root", FREE, MU, 1e6, 100)
                .add("planet", ROOT, MU, 1000, 100).add("marker", Optional.of("planet"), 0, 150, 100).build();
        var eph = fixed(Map.of("root", new Vector3d(), "planet", new Vector3d(50000, 0, 0), "marker", new Vector3d(10000, 0, 0)));
        var ship = new StateVector(new Vector3d(9000, 0, 0), new Vector3d(200, 0, 0));
        var result = PatchedConicPropagator.advance(system, eph, ROOT, ship, 0, 10, BUDGET);
        assertEquals(PatchedConicPropagator.Status.MINIMUM_RADIUS, result.status());
        assertEquals(ROOT, result.primary());
        assertEquals(1, result.events().size());
        assertEquals("marker", result.events().get(0).body());
        assertEquals(9900, result.state().position().x(), 200 * BRACKET);
    }

    @Test
    void singularInitialPositionReturnsImmediatePhysicalContact() {
        var system = OrbitalSystem.builder().add("root", FREE, MU, 1000, 100).build();
        var eph = fixed(Map.of("root", new Vector3d()));
        var ship = new StateVector(new Vector3d(), new Vector3d(10, 0, 0));
        var result = PatchedConicPropagator.advance(system, eph, ROOT, ship, 0, 1, BUDGET);
        assertEquals(PatchedConicPropagator.Status.MINIMUM_RADIUS, result.status());
        assertEquals(0, result.time());
        assertEquals(1, result.events().size());
        assertEquals(EventFinder.Kind.MINIMUM_RADIUS, result.events().get(0).kind());
        assertEquals("root", result.events().get(0).body());
        assertEquals(ship, result.state());
    }

    @Test
    void childHandoffInsideRetainedRootsHysteresisBand() {
        var system = OrbitalSystem.builder().add("root", FREE, MU, 10000, 100).add("child", ROOT, MU, 200, 0).build();
        var eph = fixed(Map.of("root", new Vector3d(), "child", new Vector3d(10005, 0, 0)));
        var ship = new StateVector(new Vector3d(10005, -300, 100), new Vector3d(0, 100, 0));
        var result = PatchedConicPropagator.advance(system, eph, ROOT, ship, 0, 6, BUDGET);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status(), result::diagnostic);
        assertEquals(6, result.time());
        assertEquals(List.of(ENTRY, EXIT), result.events().stream().map(EventFinder.Event::kind).toList());
        assertEquals(List.of("child", "child"), result.events().stream().map(EventFinder.Event::body).toList());
        var enter = result.events().get(0);
        assertTrue(enter.state().position().length() > 10000 && enter.state().position().length() < 10010);
        assertEquals(200, enter.state().position().distance(eph.position("child", enter.time())), 100 * BRACKET);
        assertEquals(200 * 1.001, result.events().get(1).state().position().length(), 100 * BRACKET);
    }

    @Test
    void movingRootEscapeMatchesBarkersEquationThenGlobalInertialDrift() {
        double q = 500, soi = 1000, end = 300;
        var system = OrbitalSystem.builder().add("root", FREE, MU, soi, 100).build();
        var eph = new Linear(Map.of("root", new Vector3d(4000, -2000, 600)), Map.of("root", new Vector3d(8, 12, -3)));
        var ship = new StateVector(new Vector3d(q, 0, 0), new Vector3d(0, Math.sqrt(2 * MU / q), 0));
        double d = Math.sqrt(soi * 1.001 / q - 1), k = Math.sqrt(2 * q * q * q / MU);
        double exit = k * (d + d * d * d / 3);
        var globalVelocity = new Vector3d(-d, 1, 0).mul(2 * q / (k * (1 + d * d))).add(eph.velocity("root", exit));
        var globalEnd = new Vector3d(eph.position("root", exit)).add(q * (1 - d * d), 2 * q * d, 0).fma(end - exit, globalVelocity);
        var result = PatchedConicPropagator.advance(system, eph, ROOT, ship, 0, end, BUDGET);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status(), result::diagnostic);
        assertEquals(FREE, result.primary());
        assertEquals(end, result.time());
        assertEquals(1, result.events().size());
        assertEquals(EXIT, result.events().get(0).kind());
        assertEquals(exit, result.events().get(0).time(), BRACKET);
        double velocityError = 2 * MU / (soi * soi) * BRACKET;
        assertEquals(0, globalVelocity.distance(result.state().velocity()), velocityError);
        assertEquals(0, globalEnd.distance(result.state().position()), end * velocityError);
    }

    @Test
    void backwardFlightVisitsForwardFramesInReverseWithHysteresis() {
        double soi = 500, speed = 200, end = 17;
        var system = OrbitalSystem.builder().add("left", FREE, MU, soi, 100).add("right", FREE, MU, soi, 100).build();
        var eph = fixed(Map.of("left", new Vector3d(), "right", new Vector3d(1200, 0, 0)));
        var ship = new StateVector(new Vector3d(-1000, 300, 0), new Vector3d(speed, 0, 0));
        var forward = PatchedConicPropagator.advance(system, eph, FREE, ship, 0, end, BUDGET);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, forward.status(), forward::diagnostic);
        assertEquals(FREE, forward.primary());
        assertEquals(List.of("left", "left", "right", "right"), forward.events().stream().map(EventFinder.Event::body).toList());
        var back = PatchedConicPropagator.advance(system, eph, FREE, forward.state(), end, 0, BUDGET);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, back.status(), back::diagnostic);
        assertEquals(FREE, back.primary());
        assertEquals(0, back.time());
        assertEquals(List.of(ENTRY, EXIT, ENTRY, EXIT), back.events().stream().map(EventFinder.Event::kind).toList());
        double timeShift = 0.001 * soi / (speed / 2);
        for (int i = 0; i < 4; i++) {
            var reverse = back.events().get(i);
            var outbound = forward.events().get(3 - i);
            assertEquals(outbound.body(), reverse.body());
            assertNotEquals(outbound.kind(), reverse.kind());
            assertEquals(outbound.time(), reverse.time(), timeShift);
        }
        double impulseError = 4 * timeShift * MU / (soi * soi);
        assertEquals(0, ship.velocity().distance(back.state().velocity()), 2 * impulseError);
        assertEquals(0, ship.position().distance(back.state().position()), 2 * end * impulseError);
    }

    @Test
    void dimensionArrivalStopsBeforeMinimumRadius() {
        var system = OrbitalSystem.builder().add("root", FREE, MU, 1000, 100).withArrivalRadius("root", 150).build();
        var eph = fixed(Map.of("root", new Vector3d()));
        var ship = new StateVector(new Vector3d(200, 0, 0), new Vector3d(-50, 0, 0));
        var result = PatchedConicPropagator.advance(system, eph, ROOT, ship, 0, 3, BUDGET);
        assertEquals(PatchedConicPropagator.Status.ARRIVAL, result.status());
        assertEquals(ROOT, result.primary());
        assertEquals(1, result.events().size());
        var event = result.events().get(0);
        assertEquals(EventFinder.Kind.ARRIVAL, event.kind());
        assertEquals("root", event.body());
        assertEquals(event.time(), result.time());
        assertTrue(event.time() > 0 && event.time() < 1);
        assertEquals(150, result.state().position().length(), result.state().velocity().length() * BRACKET);
    }

    @Test
    void inwardBoundaryStartRequiresAnEpochThatResolvesContact() {
        var system = OrbitalSystem.builder().add("root", FREE, MU, 1000, 100).build();
        var eph = fixed(Map.of("root", new Vector3d()));
        var ship = new StateVector(new Vector3d(1000, 0, 0), new Vector3d(-200, 0, 0));
        for (double t : new double[]{1, 1e6}) {
            var start = Epoch.at(t);
            var event = assertInstanceOf(EventFinder.Found.class, EventFinder.next(system, eph, FREE, ship, start, start.plus(1), BUDGET)).event();
            assertEquals(ENTRY, event.kind());
            assertEquals("root", event.body());
            double elapsed = event.epoch().since(start);
            assertTrue(elapsed > 0 && elapsed <= BRACKET);
            assertEquals(new Vector3d(ship.position()).fma(elapsed, ship.velocity()), event.state().position());
            assertEquals(ship.velocity(), event.state().velocity());
        }
    }

    @Test
    void leavingMoonInsideRetainedRootMarginAgreesWithResolver() {
        var moon = Optional.of("moon");
        double center = 10210.2 + 5e-9, x = 10010 - 2e-9;
        var system = OrbitalSystem.builder().add("root", FREE, MU, 10000, 100).add("moon", ROOT, MU, 200, 100).build();
        var eph = fixed(Map.of("root", new Vector3d(), "moon", new Vector3d(center, 0, 0)));
        var ship = new StateVector(new Vector3d(x - center, 0, 0), new Vector3d(-100, 0, 0));
        // A tenth of a nanosecond carries the ship one contact tolerance past its starting point.
        var result = PatchedConicPropagator.advance(system, eph, moon, ship, 0, 1e-10, BUDGET);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status(), result::diagnostic);
        assertEquals(List.of(EXIT), result.events().stream().map(EventFinder.Event::kind).toList());
        var exit = result.events().get(0);
        assertEquals("moon", exit.body());
        var global = new Vector3d(exit.state().position()).add(eph.position("moon", exit.time()));
        var resolved = system.primaryAt(global, exit.time(), eph, moon);
        assertEquals(ROOT, resolved);
        assertEquals(resolved, result.primary());
    }

    @Test
    void unreachableRemoteGravityBranchDoesNotRequireDescendantSpeedCertificate() {
        var system = OrbitalSystem.builder().add("root", FREE, MU, 10000, 100).add("remote", FREE, MU, 2000, 0)
                .add("child", Optional.of("remote"), MU, 1000, 0).build();
        var eph = new Linear(Map.of("root", new Vector3d(), "remote", new Vector3d(50000, 0, 0),
                "child", new Vector3d(50100, 0, 0)), Map.of()) {
            @Override
            public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) {
                return id.equals("child") ? Double.POSITIVE_INFINITY : 0;
            }
        };
        var ship = new StateVector(new Vector3d(1000, 0, 0), new Vector3d(0, Math.sqrt(MU / 1000), 0));
        var result = EventFinder.next(system, eph, ROOT, ship, 0, 1, BUDGET);
        assertInstanceOf(EventFinder.Clear.class, result);
    }
}
