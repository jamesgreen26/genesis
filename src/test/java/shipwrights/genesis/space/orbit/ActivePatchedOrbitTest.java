package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ActivePatchedOrbitTest {
    private static final Epoch ZERO = Epoch.at(0);
    private static final double DT = 1.0 / 60;
    private static final OrbitalSystem SYSTEM = OrbitalSystem.builder().add("star", Optional.empty(), 8192, 900, 2)
            .add("planet", Optional.of("star"), 6400, 42, 2).build();
    private static final CelestialMotion MOTION = new CelestialMotion() {
        public Vector3dc position(String id, Epoch t) {
            double a = t.since(ZERO) / 16;
            return id.equals("star") ? new Vector3d() : new Vector3d(128 * Math.cos(a), 0, 128 * Math.sin(a));
        }
        public Vector3dc velocity(String id, Epoch t) {
            double a = t.since(ZERO) / 16;
            return id.equals("star") ? new Vector3d() : new Vector3d(-8 * Math.sin(a), 0, 8 * Math.cos(a));
        }
        public double relativeSpeedBound(String id, Optional<String> frame, Epoch a, Epoch b) { return 8; }
        public double relativeAccelerationBound(String id, Optional<String> frame, Epoch a, Epoch b) { return 0.5; }
    };

    @Test
    void frameAccelerationIsIntegratedOnceAndFreezeRemovesIt() {
        for (double rate : new double[]{1, 0}) {
            var motion = new ClockedMotion(MOTION, ZERO, rate);
            var frame = Optional.of("planet");
            var rel = new StateVector(new Vector3d(16, 0, 0), new Vector3d(0, 0, 20));
            var global = OrbitalFrame.global(rel, frame, motion, ZERO);
            var ship = new ActiveOrbit(null);
            var dv = ship.stepPatched(global, SYSTEM, motion, ZERO, 400, DT, 0.5625);
            var end = ((PropagationResult.Success) KeplerPropagator.propagate(6400, rel, DT)).state();
            var expected = OrbitalFrame.global(end, frame, motion, ZERO.plus(DT));
            assertEquals(0, expected.velocity().distance(global.velocity().add(dv, new Vector3d())), 1e-11);
            assertEquals(0, ship.reference().position().distance(end.position()), 1e-11);
            assertEquals("planet", ship.primary());
        }
    }

    @Test
    void heldNativeBodyAccumulatesNoTrackingImpulse() {
        var motion = new ClockedMotion(MOTION, ZERO, 0);
        var state = new StateVector(new Vector3d(144, 0, 0), new Vector3d(0, 0, 20));
        var one = ((PropagationResult.Success) KeplerPropagator.propagate(6400,
                new StateVector(new Vector3d(16, 0, 0), state.velocity()), DT)).state();
        var orbit = new ActiveOrbit(null);
        for (int i = 0; i < 600; i++) {
            var kick = orbit.stepPatched(state, SYSTEM, motion, ZERO.plus(i * DT), 400, DT, 0.5625);
            assertEquals(0, one.velocity().distance(new Vector3d(state.velocity()).add(kick)), 1e-11);
            assertEquals(0, one.position().distance(orbit.reference().position()), 1e-11);
        }
    }

    @Test
    void continuousHandoffsMatchOneShotReferenceInBothDirections() {
        for (boolean entering : new boolean[]{false, true}) {
            var motion = new ClockedMotion(MOTION, ZERO, 0);
            var actual = new StateVector(new Vector3d(128 + (entering ? 50 : 33), 0, 0), new Vector3d(entering ? -32 : 32, 0, 0));
            var initial = actual;
            var startFrame = Optional.of(entering ? "star" : "planet");
            var orbit = new ActiveOrbit(null);
            Epoch t = ZERO;
            for (int i = 0; i < 36; i++) {
                orbit.stepPatched(actual, SYSTEM, motion, t, 400, DT, 0.5625);
                actual = orbit.globalReference();
                var seed = orbit.navigationSeed(1, i, new OrbitalClock.Step(ZERO, ZERO, 0), false);
                assertNotNull(seed);
                var published = OrbitalFrame.global(seed.relative(), seed.primary(), motion, seed.sky());
                assertEquals(0, published.position().distance(actual.position()), 1e-12);
                assertEquals(0, published.velocity().distance(actual.velocity()), 1e-12);
                assertNull(orbit.navigationSeed(1, i, new OrbitalClock.Step(t, t.plus(DT/2), .5), true));
                orbit.expectVelocity(actual.velocity(), new Vector3d(1e-8));
                t = t.plus(DT);
            }
            assertEquals(entering ? "planet" : "star", orbit.primary());
            var one = OrbitJump.advance(SYSTEM, motion, startFrame, initial, ZERO, t);
            assertEquals(0, one.position().distance(actual.position()), 1e-6);
            assertEquals(0, one.velocity().distance(actual.velocity()), 1e-6);
        }
    }

    @Test
    void jumpingBackRecoversStateAndContactStopsInsteadOfTunnelling() {
        var frame = Optional.of("planet");
        var state = OrbitalFrame.global(new StateVector(new Vector3d(16, 0, 0), new Vector3d(0, 0, 20)), frame, MOTION, ZERO);
        var forward = OrbitJump.advance(SYSTEM, MOTION, frame, state, ZERO, ZERO.plus(3));
        var back = OrbitJump.advance(SYSTEM, MOTION, frame, forward, ZERO.plus(3), ZERO);
        assertEquals(0, state.position().distance(back.position()), 1e-9);
        var incoming = OrbitalFrame.global(new StateVector(new Vector3d(4, 0, 0), new Vector3d(-200, 0, 0)), frame, MOTION, ZERO);
        var stop = OrbitJump.advance(SYSTEM, MOTION, frame, incoming, ZERO, ZERO.plus(5));
        assertEquals(2.00001, stop.position().distance(MOTION.position("planet", ZERO.plus(5))), 1e-7);
        assertEquals(0, stop.velocity().distance(MOTION.velocity("planet", ZERO.plus(5))), 1e-9);
        var parked = OrbitJump.landing(SYSTEM, MOTION, frame, incoming, ZERO, ZERO.plus(5));
        assertTrue(parked.parked());
        assertEquals(0, parked.frozen(MOTION, ZERO.plus(5)).global().velocity().length());
    }

    @Test
    void foreignNonGravitatingSurfaceStopsAShipInsideItsStarsSoi() {
        var system = OrbitalSystem.builder().add("star", Optional.empty(), 1, 900, 2)
                .add("planet", Optional.of("star"), 0, 0, 8).build();
        var motion = new ClockedMotion(MOTION, ZERO, 0);
        var ship = new ActiveOrbit(null);
        double x = 158, vx = -400;
        for (int i = 0; i < 120; i++) {
            var state = new StateVector(new Vector3d(x, 0, 0), new Vector3d(vx, 0, 0));
            double kick = ship.stepPatched(state, system, motion, ZERO.plus(i * DT), 400, DT, 0.5625).x();
            for (int sub = 0; sub < 8; sub++) {
                vx += kick / 8;
                x += vx * DT / 8;
                assertTrue(x >= 136);
            }
            ship.expectVelocity(new Vector3d(vx, 0, 0), new Vector3d(1e-8));
        }
        assertEquals("star", ship.primary());
        assertEquals(136, x, 1e-4);
        assertEquals(0, vx, 1e-5);
    }

    @Test
    void contactParkingRejectsASecondSurfaceSweepingAcrossTheStop() {
        var system = OrbitalSystem.builder().add("star", Optional.empty(), 1, 900, 10)
                .add("rock", Optional.of("star"), 0, 0, 1).build();
        var motion = new CelestialMotion() {
            public Vector3dc position(String id, Epoch t) {
                return id.equals("star") ? new Vector3d() : new Vector3d(10, 10 * (t.since(ZERO) - 1), 0);
            }
            public Vector3dc velocity(String id, Epoch t) { return new Vector3d(0, id.equals("star") ? 0 : 10, 0); }
            public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 10; }
            public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 0; }
        };
        var state = new StateVector(new Vector3d(9, 0, 0), new Vector3d());
        assertThrows(ArithmeticException.class, () -> OrbitJump.advance(system, motion, Optional.of("star"), state, ZERO, ZERO.plus(2)));
    }

    @Test
    void approachingSurfacesAreEnforcedTogetherAtEverySubstepEvenAboveCap() {
        for (boolean two : new boolean[]{false, true}) {
            var builder = OrbitalSystem.builder().add("left", Optional.empty(), 0, 0, 1);
            if (two) builder.add("slope", Optional.empty(), 0, 0, 1);
            var system = builder.build();
            var motion = new CelestialMotion() {
                private Vector3d normal(String id) { return id.equals("left") ? new Vector3d(1, 0, 0) : new Vector3d(-0.5, Math.sqrt(0.75), 0); }
                public Vector3dc position(String id, Epoch t) { return normal(id).mul(-1.07 + 10 * t.since(ZERO)); }
                public Vector3dc velocity(String id, Epoch t) { return normal(id).mul(10); }
                public double relativeSpeedBound(String id, Optional<String> f, Epoch a, Epoch b) { return 20; }
                public double relativeAccelerationBound(String id, Optional<String> f, Epoch a, Epoch b) { return 0; }
            };
            var orbit = new ActiveOrbit(null);
            var state = new StateVector(new Vector3d(), new Vector3d());
            var kick = orbit.stepPatched(state, system, motion, ZERO, 1, DT, 0.5625);
            assertTrue(orbit.safetyOverride());
            Vector3d p = new Vector3d(), v = new Vector3d();
            for (int i = 1; i <= 8; i++) {
                v.fma(1.0 / 8, kick);
                p.fma(DT / 8, v);
                for (var body : system.bodies()) {
                    var centre = motion.position(body.id(), ZERO.plus(i * DT / 8));
                    var normal = motion.position(body.id(), ZERO).negate(new Vector3d()).normalize();
                    assertTrue(p.distance(centre) >= 1);
                    assertTrue(v.sub(motion.velocity(body.id(), ZERO), new Vector3d()).dot(normal) <= 2 + 1e-8);
                }
            }
        }
    }

    @Test
    void lateStationaryContactIsClearAtEverySubstep() {
        var system = OrbitalSystem.builder().add("star", Optional.empty(), 1, 100, 1).build();
        var fixed = CelestialMotion.stationary(new Vector3d());
        var orbit = new ActiveOrbit(null);
        var state = new StateVector(new Vector3d(1.067, 0, 0), new Vector3d(-10, 0, 0));
        double dv = orbit.stepPatched(state, system, fixed, ZERO, 400, DT, 0.5625).x();
        double r = 1.067, v = -10;
        for (int i = 0; i < 8; i++) {
            v += dv / 8;
            r += DT / 8 * v;
            assertTrue(r >= 1);
            assertTrue(v <= 2 + 1e-9);
        }
    }

    @Test
    void infeasiblyLateContactStopsInsteadOfRebounding() {
        var system = OrbitalSystem.builder().add("star", Optional.empty(), 40000000, 5000, 980).build();
        var fixed = CelestialMotion.stationary(new Vector3d());
        for (int n : new int[]{8, 20}) {
            var orbit = new ActiveOrbit(null);
            double w = (n + 1.0) / (2 * n), r = 982, v = -400;
            for (int tick = 0; tick < 180; tick++) {
                var actual = new StateVector(new Vector3d(r, 0, 0), new Vector3d(v, 0, 0));
                double dv = orbit.stepPatched(actual, system, fixed, ZERO.plus(tick * DT), 400, DT, w).x();
                for (int sub = 0; sub < n; sub++) {
                    v += dv / n;
                    r += v * DT / n;
                    assertTrue(r >= 982 - DT * (1 - w) * 400 - 1e-8);
                    assertTrue(v <= 2 + 1e-8);
                }
                if (tick == 0) assertEquals(0, v, 1e-8);
                orbit.expectVelocity(new Vector3d(v, 0, 0), new Vector3d(1e-8));
            }
            assertEquals(980.00001, r, 1e-6);
            assertEquals(0, v, 1e-8);
        }
    }

    @Test
    void exactTouchExcludedButLandedPrimaryInExitShellRetained() {
        var motion = new ClockedMotion(MOTION, ZERO, 0);
        assertEquals(Optional.of("star"), SYSTEM.primaryAfterRebase(new Vector3d(170, 0, 0), ZERO, motion, Optional.empty()));
        var landed = new StateVector(new Vector3d(170.02, 0, 0), new Vector3d());
        var frame = Optional.of("planet");
        var jump = OrbitJump.landing(SYSTEM, motion, frame, landed, ZERO, ZERO);
        var orbit = new ActiveOrbit(null);
        orbit.resume(jump, ZERO);
        orbit.stepPatched(landed, SYSTEM, motion, ZERO, 400, DT, 0.5625);
        assertEquals("planet", orbit.primary());
    }

    @Test
    void frozenJumpAndQueuedJobsPreserveEpochAccounting() {
        var clock = new OrbitalClock();
        var jobs = new OrbitalClock.Jumps();
        var frame = Optional.of("planet");
        var from = Epoch.ofTicks(99);
        var to = from.plus(5);
        var input = OrbitalFrame.global(new StateVector(new Vector3d(16, 0, 0), new Vector3d(0, 0, 20)), frame, MOTION, from);
        var arrival = OrbitJump.landing(SYSTEM, MOTION, frame, input, from, to).frozen(MOTION, to);
        clock.restart(to, new OrbitalClock.Publication(200, false));
        var interval = clock.sample(new OrbitalClock.Publication(200, false), DT);
        assertEquals(to, interval.start());
        assertEquals(to, interval.end());
        assertEquals(0, arrival.global().position().distance(OrbitalFrame.global(arrival.relative(), frame, MOTION, interval.start()).position()));
        jobs.observe(new OrbitalClock.Publication(100, true), 0, 0);
        var first = jobs.observe(new OrbitalClock.Publication(200, true), 0, 1);
        jobs.observe(new OrbitalClock.Publication(201, true), 0, 2);
        jobs.observe(new OrbitalClock.Publication(300, false), 0, 3);
        jobs.complete(first);
        var second = jobs.observe(new OrbitalClock.Publication(300, false), 1, 4);
        assertEquals(99, second.next().day() - second.previous().day());
        assertEquals(201, second.previous().day());
        clock.restart(to, first.next());
        clock.sample(first.next(), DT);
        clock.moveBase(first.next(), second.previous());
        Epoch observed = clock.sample(second.previous(), DT).start();
        assertEquals(0.05, observed.since(to), 1e-12);
        clock.restart(observed.plus(99 / 20.0), second.next());
        assertEquals(5, clock.sample(second.next(), DT).start().since(to), 1e-12);
    }

    @Test
    void queuedJumpDoesNotLoseSecondDeltaOrFreezeFlag() {
        var jobs = new OrbitalClock.Jumps();
        assertNull(jobs.observe(new OrbitalClock.Publication(100, true), 1, 1));
        var first = jobs.observe(new OrbitalClock.Publication(200, true), 2, 2);
        assertSame(first, jobs.observe(new OrbitalClock.Publication(300, false), 2, 3));
        assertEquals(100, first.next().day() - first.previous().day());
        assertTrue(first.next().cycling());
        jobs.complete(first);
        var second = jobs.observe(new OrbitalClock.Publication(300, false), 4, 4);
        assertEquals(100, second.next().day() - second.previous().day());
        assertFalse(second.next().cycling());
        jobs.complete(second);
        assertNull(jobs.observe(new OrbitalClock.Publication(300, false), 5, 5));
    }

    @Test
    void instantaneousParkingChecksBodiesOmittedFromTheFlightArc() {
        var full = OrbitalSystem.builder().add("star", Optional.empty(), 1, 900, 100)
                .add("planet", Optional.of("star"), 0, 0, 1).build();
        var arc = full.retaining(Set.of("star"));
        var motion = new CelestialMotion() {
            public Vector3dc position(String id, Epoch t) { return new Vector3d(id.equals("star") ? 0 : 100, 0, 0); }
            public Vector3dc velocity(String id, Epoch t) { return new Vector3d(); }
            public double relativeSpeedBound(String id, Optional<String> frame, Epoch a, Epoch b) { return 0; }
            public double relativeAccelerationBound(String id, Optional<String> frame, Epoch a, Epoch b) { return 0; }
        };
        var inside = new StateVector(new Vector3d(1, 0, 0), new Vector3d());
        assertThrows(ArithmeticException.class, () -> OrbitJump.landing(arc, full, motion, Optional.of("star"), inside, ZERO, ZERO.plus(1)));
    }

    @Test
    void nonfiniteSurfaceMotionFailsRatherThanIteratingReach() {
        var broken = new CelestialMotion() {
            public Vector3dc position(String id, Epoch t) { return new Vector3d(Double.NaN); }
            public Vector3dc velocity(String id, Epoch t) { return new Vector3d(); }
            public double relativeSpeedBound(String id, Optional<String> frame, Epoch a, Epoch b) { return 0; }
            public double relativeAccelerationBound(String id, Optional<String> frame, Epoch a, Epoch b) { return 0; }
        };
        var state = new StateVector(new Vector3d(0, 100, 0), new Vector3d());
        assertThrows(IllegalArgumentException.class, () -> new ActiveOrbit(null).stepPatched(state, SYSTEM, broken, ZERO, 400, DT, 0.5625));
    }

    @Test
    void clockStopsExtrapolatingDuringStallAndDistinguishesSignedJumps() {
        var clock = new OrbitalClock();
        var pub = new OrbitalClock.Publication(500, true);
        for (int i = 0; i < 120; i++) {
            var interval = clock.sample(pub, DT);
            assertTrue(interval.end().since(Epoch.ofTicks(500)) <= 0.0500000001);
            if (i > 3) assertEquals(0, interval.rate(), 1e-12);
        }
        assertFalse(new OrbitalClock.Publication(501, true).jumpFrom(pub));
        assertTrue(new OrbitalClock.Publication(100, true).jumpFrom(pub));
        assertTrue(new OrbitalClock.Publication(800, true).jumpFrom(pub));
        clock.reset();
        assertEquals(Epoch.ofTicks(100), clock.sample(new OrbitalClock.Publication(100, true), DT).start());
        var frozen = clock.sample(new OrbitalClock.Publication(100, false), DT);
        assertEquals(frozen.start(), frozen.end());
    }
}
