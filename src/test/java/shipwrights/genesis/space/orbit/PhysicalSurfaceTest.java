package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class PhysicalSurfaceTest {
    private static final Optional<String> ROOT = Optional.of("local");
    private static final OrbitalSystem SYSTEM = OrbitalSystem.builder().add("local", Optional.empty(), 34000, 20000, 10)
            .add("remote", Optional.empty(), 34000, 1000, 10)
            .independent("visitor", "remote", 34000, 100, 60).build();
    private static final StateVector START = new StateVector(new Vector3d(9000, 0, 0), new Vector3d(200, 0, 0));

    private static CelestialMotion centres(boolean available) {
        return new CelestialMotion() {
            public Vector3dc position(String id, Epoch t) {
                return new Vector3d(switch (id) { case "visitor" -> 10000; case "remote" -> 50000; default -> 0; }, 0, 0);
            }
            public Vector3dc velocity(String id, Epoch t) { return new Vector3d(); }
            public double relativeSpeedBound(String id, Optional<String> frame, Epoch t0, Epoch t1) {
                return id.equals("visitor") && (!available || frame.isPresent()) ? Double.POSITIVE_INFINITY : 0;
            }
            public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 0; }
        };
    }

    @Test
    void externalCustomDescendantStopsShipUsingInertialCertificates() {
        var r = PatchedConicPropagator.advance(SYSTEM, centres(true), ROOT, START, 0, 10, 200);
        assertEquals(PatchedConicPropagator.Status.MINIMUM_RADIUS, r.status());
        assertEquals("visitor", r.events().get(0).body());
        assertEquals(ROOT, r.primary());
        assertEquals(9940, r.state().position().x(), 200 * 1e-7);
    }

    @Test
    void physicalFallbackIncludesMovingPrimaryInClosingSpeed() {
        double radius = 9000, speed = Math.sqrt(34000 / radius), omega = speed / radius;
        var ship = new StateVector(new Vector3d(radius, 0, 0), new Vector3d(0, speed, 0));
        for (double visitorSpeed : new double[]{0, -50}) {
            var eph = new CelestialMotion() {
                public Vector3dc position(String id, Epoch t) {
                    return new Vector3d(switch (id) {
                        case "local" -> 300 * t.since(Epoch.at(0));
                        case "visitor" -> 10000 + visitorSpeed * t.since(Epoch.at(0));
                        case "remote" -> 50000;
                        default -> throw new AssertionError(id);
                    }, 0, 0);
                }
                public Vector3dc velocity(String id, Epoch t) {
                    return new Vector3d(id.equals("local") ? 300 : id.equals("visitor") ? visitorSpeed : 0, 0, 0);
                }
                public double relativeSpeedBound(String id, Optional<String> frame, Epoch a, Epoch b) {
                    if (id.equals("visitor") && frame.isPresent()) return Double.POSITIVE_INFINITY;
                    return velocity(id, a).distance(frame.map(p -> velocity(p, a)).orElseGet(Vector3d::new));
                }
                public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 0; }
            };
            double lo = 0, hi = (10000 - radius) / (300 - visitorSpeed);
            while (hi - lo > 1e-10) {
                double t = (lo + hi) / 2;
                double dx = (300 - visitorSpeed) * t + radius * Math.cos(omega * t) - 10000;
                double dy = radius * Math.sin(omega * t);
                if (Math.hypot(dx, dy) > 60 + 1e-8) lo = t;
                else hi = t;
            }
            var event = assertInstanceOf(EventFinder.Found.class, EventFinder.next(SYSTEM, eph, ROOT, ship, 0, 10, 200)).event();
            assertEquals(EventFinder.Kind.MINIMUM_RADIUS, event.kind());
            assertEquals("visitor", event.body());
            assertEquals(hi, event.time(), 1e-7);
            double distance = new Vector3d(event.state().position()).add(eph.position("local", event.time()))
                    .distance(eph.position("visitor", event.time()));
            assertEquals(60, distance, 1e-8 + (300 - visitorSpeed + speed) * 1e-7);
        }
    }

    @Test
    void unknownPhysicalBoundFailsClosedAndNamesBody() {
        var r = assertInstanceOf(EventFinder.Failure.class, EventFinder.next(SYSTEM, centres(false), ROOT, START, 0, 10, 200));
        assertTrue(r.diagnostic().contains("visitor"));
        assertEquals(0, r.time());
        assertEquals(START, r.state());
    }
}
