package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static shipwrights.genesis.space.orbit.EventFinder.Kind.ENTRY;

class EventFinderTest {
    private static final double SOI = 200, MINIMUM_RADIUS = 100, MU = 3.4e4, SPEED = 400;
    private static final double CLOSEST_TIME = 3.125, END = 30;
    private static final double CONTACT = 1e-8, TIME_BRACKET = 1e-7;
    private static final int BUDGET = 1 << 17;
    private static final Optional<String> FREE = Optional.empty();
    private static final OrbitalSystem SYSTEM = OrbitalSystem.builder().add("moon", FREE, MU, SOI, MINIMUM_RADIUS).build();
    private static final CelestialMotion CENTERS = new CelestialMotion() {
        @Override
        public Vector3d position(String id, Epoch time) {
            return new Vector3d(1000, -500, 200).fma(time.since(Epoch.at(0)), velocity(id, time));
        }

        @Override
        public Vector3d velocity(String id, Epoch time) {
            return new Vector3d(12, -8, 3);
        }

        @Override
        public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) {
            return frame.isPresent() ? 0 : velocity(id, from).length();
        }

        @Override
        public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) {
            return 0;
        }
    };

    private static StateVector approach(double impact) {
        return new StateVector(new Vector3d(CENTERS.position("moon", 0)).add(-SPEED * CLOSEST_TIME, impact, 0),
                new Vector3d(CENTERS.velocity("moon", 0)).add(SPEED, 0, 0));
    }

    private static EventFinder.Event entry(OrbitalSystem system, StateVector initial) {
        var result = EventFinder.next(system, CENTERS, FREE, initial, 0, END, BUDGET);
        var event = assertInstanceOf(EventFinder.Found.class, result).event();
        assertEquals(ENTRY, event.kind());
        return event;
    }

    @Test
    void shortFlybyFindsFirstIntersectionDespiteOutsideEndpoints() {
        double impact = 0.9 * SOI;
        var initial = approach(impact);
        assertTrue(initial.position().distance(CENTERS.position("moon", 0)) > SOI);
        assertTrue(new Vector3d(initial.position()).fma(END, initial.velocity()).distance(CENTERS.position("moon", END)) > SOI);
        var event = entry(SYSTEM, initial);
        assertEquals("moon", event.body());
        double expected = CLOSEST_TIME - Math.sqrt(SOI * SOI - impact * impact) / SPEED;
        assertEquals(expected, event.time(), TIME_BRACKET);
        assertEquals(SOI, event.state().position().distance(CENTERS.position("moon", event.time())), CONTACT + SPEED * TIME_BRACKET);
    }

    @Test
    void tangentToEntryDoesNotChangePrimary() {
        assertInstanceOf(EventFinder.Clear.class, EventFinder.next(SYSTEM, CENTERS, FREE, approach(SOI), 0, END, BUDGET));
    }

    @Test
    void tangentToExitAtApoapsisDoesNotChangePrimary() {
        double apoapsis = SOI * 1.001, periapsis = (MINIMUM_RADIUS + SOI) / 2;
        var initial = atApsis(periapsis, apoapsis);
        assertInstanceOf(EventFinder.Clear.class, EventFinder.next(SYSTEM, CENTERS, Optional.of("moon"), initial,
                0, 1.5 * halfPeriod(periapsis, apoapsis), BUDGET));
    }

    @Test
    void tangentToMinimumRadiusAtPeriapsisIsInclusive() {
        double apoapsis = 0.9 * SOI;
        var initial = atApsis(apoapsis, MINIMUM_RADIUS);
        double expected = halfPeriod(apoapsis, MINIMUM_RADIUS);
        var result = EventFinder.next(SYSTEM, CENTERS, Optional.of("moon"), initial, 0, 1.5 * expected, BUDGET);
        var event = assertInstanceOf(EventFinder.Found.class, result).event();
        assertEquals(EventFinder.Kind.MINIMUM_RADIUS, event.kind());
        assertEquals("moon", event.body());
        double eccentricity = (apoapsis - MINIMUM_RADIUS) / (apoapsis + MINIMUM_RADIUS);
        double curvature = MU * eccentricity / (MINIMUM_RADIUS * MINIMUM_RADIUS);
        assertEquals(expected, event.time(), Math.sqrt(2 * CONTACT / curvature) + TIME_BRACKET);
        assertEquals(MINIMUM_RADIUS, event.state().position().length(), 2 * CONTACT);
    }

    private static StateVector atApsis(double radius, double other) {
        double speed = Math.sqrt(MU * (2 / radius - 2 / (radius + other)));
        return new StateVector(new Vector3d(radius, 0, 0), new Vector3d(0, speed, 0));
    }

    private static double halfPeriod(double first, double second) {
        return Math.PI * Math.sqrt(Math.pow((first + second) / 2, 3) / MU);
    }

    @Test
    void simultaneousEqualSizeEntriesUseIdNotInsertionOrder() {
        var system = OrbitalSystem.builder().add("z", FREE, MU, SOI, MINIMUM_RADIUS)
                .add("a", FREE, MU, SOI, MINIMUM_RADIUS).build();
        assertEquals("a", entry(system, approach(SOI / 2)).body());
    }

    @Test
    void oneUnitOfSearchBudgetDefersRatherThanSkippingFlyby() {
        var initial = approach(SOI / 2);
        assertInstanceOf(EventFinder.Deferred.class, EventFinder.next(SYSTEM, CENTERS, FREE, initial, 0, END, 1));
        var pending = PatchedConicPropagator.advance(SYSTEM, CENTERS, FREE, initial, 0, END, 1);
        assertEquals(PatchedConicPropagator.Status.DEFERRED, pending.status());
        double entryTime = CLOSEST_TIME - Math.sqrt(SOI * SOI - SOI * SOI / 4) / SPEED;
        assertTrue(pending.time() >= 0 && pending.time() <= entryTime + TIME_BRACKET);
        assertEquals(FREE, pending.primary());
        double ulp = Math.ulp(initial.position().length());
        assertEquals(0, new Vector3d(initial.position()).fma(pending.time(), initial.velocity()).distance(pending.state().position()), 8 * ulp);
        assertEquals(0, initial.velocity().distance(pending.state().velocity()));
    }

    @Test
    void shallowFastEntryRecrossesExitBandOnceWithoutChatter() {
        // A hundredth of a block inside: resolved, but much shallower than the exit band.
        double impact = SOI - 0.01;
        var result = PatchedConicPropagator.advance(SYSTEM, CENTERS, FREE, approach(impact), 0, END, BUDGET);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status());
        assertEquals(FREE, result.primary());
        assertEquals(END, result.time());
        assertEquals(2, result.events().size());
        var enter = result.events().get(0);
        var exit = result.events().get(1);
        assertEquals(ENTRY, enter.kind());
        assertEquals(EventFinder.Kind.EXIT, exit.kind());
        assertEquals("moon", enter.body());
        assertEquals("moon", exit.body());
        assertTrue(enter.time() < exit.time() && exit.time() - enter.time() < 0.05);
        assertEquals(SOI * 1.001, exit.state().position().length(), CONTACT + SPEED * TIME_BRACKET);
    }
}
