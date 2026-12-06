package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Quaterniond;
import shipwrights.genesis.space.math.OBB;
import org.joml.Vector3dc;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static shipwrights.genesis.space.orbit.EventFinder.Kind.ENTRY;
import static shipwrights.genesis.space.orbit.EventFinder.Kind.EXIT;
import static shipwrights.genesis.space.orbit.EventFinder.Kind.MINIMUM_RADIUS;

class PatchedConicPropagatorTest {
    private static final String ROOT = "star", PLANET = "planet", MOON = "moon";
    private static final double STAR_MU = 1e8, PLANET_MU = 1.47e6, MOON_MU = 3.4e4;
    private static final double PLANET_SOI = 9600, MOON_SOI = 1000, MINIMUM = 100;
    private static final double EXIT_RATIO = 1.001;
    private static final double END = 40;
    private static final double BRACKET = 1e-7;
    private static final int BUDGET = 1 << 17;
    private static final OrbitalSystem SYSTEM = OrbitalSystem.builder()
            .add(ROOT, Optional.empty(), STAR_MU, 1e6, MINIMUM)
            .add(PLANET, Optional.of(ROOT), PLANET_MU, PLANET_SOI, MINIMUM)
            .add(MOON, Optional.of(PLANET), MOON_MU, MOON_SOI, MINIMUM).build();
    private static final CelestialMotion CENTERS = new CelestialMotion() {
        @Override
        public Vector3d position(String id, Epoch time) {
            var origin = switch (id) {
                case ROOT -> new Vector3d();
                case PLANET -> new Vector3d(100000, 2000, -3000);
                case MOON -> new Vector3d(105000, 2000, -3000);
                default -> throw new AssertionError(id);
            };
            return origin.fma(time.since(Epoch.at(0)), velocity(id, time));
        }

        @Override
        public Vector3d velocity(String id, Epoch time) {
            return switch (id) {
                case ROOT -> new Vector3d(2, -1, 3);
                case PLANET -> new Vector3d(12, 8, -4);
                case MOON -> new Vector3d(14, 9, -5);
                default -> throw new AssertionError(id);
            };
        }

        @Override
        public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) {
            return velocity(id, from).distance(frame.map(body -> velocity(body, from)).orElseGet(Vector3d::new));
        }

        @Override
        public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) {
            return 0;
        }
    };

    private static final StateVector TRANSFER = new StateVector(new Vector3d(3200, 350, 80), new Vector3d(200, 2, 0));

    @Test
    void navigationMarkersMatchIndependentMovingFrameReplay() {
        var seed = new NavigationSeed(1, 1, 1, Epoch.at(0), true, Optional.of(PLANET), TRANSFER);
        var shape = new NavigationForecast.Shape(OBB.createCube(1, new Quaterniond(), new Vector3d()), new Vector3d(), new Quaterniond(), new Vector3d());
        var path = NavigationForecast.predict(SYSTEM, CENTERS, seed, shape, List.of(), PLANET_SOI, () -> false);
        var expected = referenceTransfer().switches();
        assertTrue(path.markers().size() >= expected.size(), path::toString);
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(List.of(ENTRY, EXIT, EXIT).get(i), path.markers().get(i).kind());
            assertEquals(expected.get(i), path.points().get(path.markers().get(i).point()).time(), .05);
        }
    }

    @Test
    void encounterPreviewUsesTheNewPrimaryAtTheDisplayEpoch() {
        var epoch=Epoch.at(0);
        var seed=new NavigationSeed(1,1,1,epoch,true,Optional.of(PLANET),TRANSFER);
        var hull=new NavigationForecast.Shape(OBB.createCube(1,new Quaterniond(),new Vector3d()),new Vector3d(),new Quaterniond(),new Vector3d());
        var path=NavigationForecast.predict(SYSTEM,CENTERS,seed,hull,List.of(),PLANET_SOI,()->false);
        var entry=path.markers().get(0); var exit=path.markers().get(1);
        assertTrue(path.points().size()+path.previews().size()<=NavigationForecast.MAX_POINTS);
        assertFalse(path.previews().isEmpty());
        var moon=path.previews().stream().filter(p->p.point()>=entry.point() && p.point()<exit.point()).toList();
        assertTrue(moon.size()>1); assertTrue(moon.get(0).start());
        for(var q:moon) {
            var point=path.points().get(q.point()); var t=epoch.plus(point.time());
            var expected=new Vector3d(point.x(),point.y(),point.z()).add(CENTERS.position(PLANET,t)).sub(CENTERS.position(MOON,t))
                    .add(CENTERS.position(MOON,epoch)).sub(CENTERS.position(PLANET,epoch));
            assertTrue(expected.distance(new Vector3d(q.x(),q.y(),q.z()).mul(PLANET_SOI/32767d))<=PLANET_SOI/32767d);
        }
    }

    @Test
    void navigationArrivalUsesCubeFaceNotBoundingSphere() {
        var seed = new NavigationSeed(1, 1, 1, Epoch.at(0), true, Optional.empty(), new StateVector(new Vector3d(-100,0,0),new Vector3d(52,-1,3)));
        var q = new Quaterniond(); var zero = new Vector3d();
        var ship = new NavigationForecast.Shape(OBB.createCube(4,q,zero), zero,q,zero);
        var cube = new NavigationForecast.Shape(OBB.createCube(20,q,zero), zero,q,zero);
        var path = NavigationForecast.predict(OrbitalSystem.builder().build(), CENTERS, seed, ship,
                List.of(new NavigationForecast.Destination(ROOT,cube)), 200, () -> false);
        assertEquals(1,path.markers().size(),path::toString);
        var marker = path.markers().get(0);
        assertEquals(EventFinder.Kind.ARRIVAL,marker.kind());
        assertEquals((100-10-2-32)/50d,path.points().get(marker.point()).time(),.05);
    }

    @Test
    void movingMoonTransferMatchesDirectPatchedRk4AcrossThreeEvents() {
        var reference = referenceTransfer();
        var result = transferTo(END);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status(), result::toString);
        assertEquals(END, result.time());
        assertEquals(Optional.of(ROOT), result.primary());
        assertEquals(List.of(ENTRY, EXIT, EXIT), result.events().stream().map(EventFinder.Event::kind).toList());
        assertEquals(List.of(MOON, MOON, PLANET), result.events().stream().map(EventFinder.Event::body).toList());
        assertEquals(3, reference.switches.size());
        for (int i = 0; i < reference.switches.size(); ++i) {
            assertEquals(reference.switches.get(i), result.events().get(i).time(), 2 * BRACKET);
        }
        var actual = global(result.state(), ROOT, END);
        assertVector(reference.state.position(), actual.position(), 4 * END * BRACKET);
        assertVector(reference.state.velocity(), actual.velocity(), 4 * BRACKET);
    }

    @Test
    void eachFrameSwitchPreservesGlobalPositionAndVelocityToRoundoff() {
        var reference = referenceTransfer();
        var frames = List.of(PLANET, MOON, PLANET, ROOT);
        assertEquals(frames.size() - 1, reference.switches.size());
        for (int i = 0; i < reference.switches.size(); ++i) {
            var result = transferTo(reference.switches.get(i) + 10 * BRACKET);
            assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status(), result::toString);
            assertEquals(i + 1, result.events().size());
            var event = result.events().get(i);
            String next = frames.get(i + 1);
            assertEquals(Optional.of(next), result.primary());
            double dt = result.time() - event.time();
            assertTrue(dt >= 0 && dt < 12 * BRACKET);
            var before = global(event.state(), frames.get(i), event.time());
            var after = rk4(global(result.state(), next, result.time()), next, result.time(), -dt);
            assertVector(before.position(), after.position(), 32 * Math.ulp(before.position().length()));
            assertVector(before.velocity(), after.velocity(), 32 * Math.ulp(before.velocity().length()));
        }
    }

    @Test
    void inwardPassStopsAtMinimumInsteadOfCompletingRequestedInterval() {
        var initial = new StateVector(new Vector3d(140, 0, 0), new Vector3d(-30, 1, 0));
        var result = PatchedConicPropagator.advance(SYSTEM, CENTERS, Optional.of(PLANET), initial, 0, 1, BUDGET);
        assertEquals(PatchedConicPropagator.Status.MINIMUM_RADIUS, result.status());
        assertEquals(Optional.of(PLANET), result.primary());
        assertEquals(1, result.events().size());
        var event = result.events().get(0);
        assertEquals(MINIMUM_RADIUS, event.kind());
        assertEquals(PLANET, event.body());
        assertTrue(result.time() > 0 && result.time() < 1);
        assertEquals(event.time(), result.time());
        double tolerance = 1e-8 + event.state().velocity().length() * BRACKET;
        assertEquals(MINIMUM, event.state().position().length(), tolerance);
        assertEquals(MINIMUM, result.state().position().length(), tolerance);
    }

    private static PatchedConicPropagator.Result transferTo(double end) {
        return PatchedConicPropagator.advance(SYSTEM, CENTERS, Optional.of(PLANET), TRANSFER, 0, end, BUDGET);
    }

    private static StateVector global(StateVector relative, String frame, double time) {
        return new StateVector(new Vector3d(CENTERS.position(frame, time)).add(relative.position()),
                new Vector3d(CENTERS.velocity(frame, time)).add(relative.velocity()));
    }

    private record Reference(StateVector state, List<Double> switches) {}

    private static Reference referenceTransfer() {
        double step = 1.0 / 64;
        var state = global(TRANSFER, PLANET, 0);
        String frame = PLANET;
        var switches = new ArrayList<Double>();
        for (double t = 0; t < END;) {
            double h = Math.min(step, END - t);
            var end = rk4(state, frame, t, h);
            String next = referenceFrame(end.position(), frame, t + h);
            if (next.equals(frame)) {
                state = end;
                t += h;
            } else {
                double lo = 0, hi = h;
                while (hi - lo > BRACKET / 1024) {
                    double mid = (lo + hi) / 2;
                    if (referenceFrame(rk4(state, frame, t, mid).position(), frame, t + mid).equals(frame)) lo = mid;
                    else hi = mid;
                }
                state = rk4(state, frame, t, hi);
                t += hi;
                switches.add(t);
                frame = next;
            }
        }
        return new Reference(state, switches);
    }

    private static String referenceFrame(Vector3dc position, String frame, double t) {
        double moonRadius = MOON_SOI * (frame.equals(MOON) ? EXIT_RATIO : 1);
        if (position.distance(CENTERS.position(MOON, t)) <= moonRadius) return MOON;
        double planetRadius = PLANET_SOI * (frame.equals(PLANET) ? EXIT_RATIO : 1);
        if (position.distance(CENTERS.position(PLANET, t)) <= planetRadius) return PLANET;
        return ROOT;
    }

    private static Vector3d acceleration(Vector3dc position, String frame, double t) {
        var toBody = new Vector3d(CENTERS.position(frame, t)).sub(position);
        double mu = switch (frame) {
            case MOON -> MOON_MU;
            case PLANET -> PLANET_MU;
            case ROOT -> STAR_MU;
            default -> throw new AssertionError(frame);
        };
        return toBody.mul(mu / Math.pow(toBody.length(), 3));
    }

    private static StateVector rk4(StateVector start, String frame, double t, double h) {
        var p = start.position();
        var v1 = start.velocity();
        var a1 = acceleration(p, frame, t);
        var v2 = new Vector3d(v1).fma(h / 2, a1);
        var a2 = acceleration(new Vector3d(p).fma(h / 2, v1), frame, t + h / 2);
        var v3 = new Vector3d(v1).fma(h / 2, a2);
        var a3 = acceleration(new Vector3d(p).fma(h / 2, v2), frame, t + h / 2);
        var v4 = new Vector3d(v1).fma(h, a3);
        var a4 = acceleration(new Vector3d(p).fma(h, v3), frame, t + h);
        return new StateVector(rk4Sum(p, h, v1, v2, v3, v4), rk4Sum(v1, h, a1, a2, a3, a4));
    }

    private static Vector3d rk4Sum(Vector3dc initial, double h, Vector3dc k1, Vector3dc k2, Vector3dc k3, Vector3dc k4) {
        var sum = new Vector3d(k1).fma(2, k2).fma(2, k3).add(k4);
        return new Vector3d(initial).fma(h / 6, sum);
    }

    private static void assertVector(Vector3dc expected, Vector3dc actual, double tolerance) {
        assertEquals(0, expected.distance(actual), tolerance, () -> "expected " + expected + ", got " + actual);
    }
}
