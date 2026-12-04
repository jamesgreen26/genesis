package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ActiveOrbitTest {
    private static final double DT = 1.0 / 60;
    private static final double MU = 40000000;
    private static final StateVector START = new StateVector(new Vector3d(1000, 0, 0), new Vector3d(0, 0, 200));

    @Test
    void tracksRightEndpointSubstepsWithoutRebasingOnPlacementError() {
        for (int n : new int[]{8, 20}) {
            var orbit = new ActiveOrbit("primary");
            var actual = START;
            for (int i = 0; i < 2000; i++) {
                var dv = orbit.step(actual, MU, 1, 400, DT, 0.5);
                var next = actual.velocity().add(dv, new Vector3d());
                actual = new StateVector(actual.position().fma(DT, actual.velocity(), new Vector3d())
                        .fma(DT * (n + 1) / (2 * n), dv), next);
                assertTrue(actual.position().distance(orbit.reference().position()) < 0.1);
            }
            assertEquals(0, orbit.reference().position().distance(advance(START, orbit.epoch().approximate()).position()), 1e-7);
        }
    }

    @Test
    void absorbsExternalImpulseOnceWithoutAbsorbingTrackingVelocity() {
        var orbit = new ActiveOrbit("primary");
        orbit.step(START, MU, 1, 400, DT, 0.5);
        var before = orbit.reference();
        var burn = new Vector3d(-3, 2, 7);
        var after = new StateVector(before.position().fma(DT / 2, burn, new Vector3d()),
                before.velocity().add(burn, new Vector3d()));
        orbit.step(after, MU, 1, 400, DT, 0.5);
        assertEquals(0, advance(after, DT).velocity().distance(orbit.reference().velocity()), 1e-12);
        assertEquals(0, advance(after, DT).position().distance(orbit.reference().position()), 1e-10);
    }

    @Test
    void repeatedWeakThrustSurvivesNativeRounding() {
        var orbit = new ActiveOrbit("primary");
        var actual = START;
        Vector3d thrust = new Vector3d(0, 5e-5, 0);
        for (int i = 0; i < 120; i++) {
            var dv = orbit.step(actual, MU, 1, 400, DT, 0.5625);
            var nativeVelocity = actual.velocity().add(dv, new Vector3d());
            nativeVelocity.z = (float) nativeVelocity.z;
            var tolerance = new Vector3d();
            for (int axis = 0; axis < 3; axis++) tolerance.setComponent(axis,
                    Math.max(1e-8, 12 * Math.ulp((float) nativeVelocity.get(axis))));
            orbit.expectVelocity(nativeVelocity, tolerance);
            var reference = orbit.reference();
            actual = new StateVector(reference.position().fma(DT * 0.5625, thrust, new Vector3d()), nativeVelocity.add(thrust));
        }
        assertTrue(orbit.reference().velocity().distance(advance(START, 120 * DT).velocity()) > 0.005);
    }

    @Test
    void sustainedSubBandThrustOnFastAxisAccumulates() {
        var orbit = new ActiveOrbit("primary");
        var actual = new StateVector(new Vector3d(1000, 0, 0), new Vector3d(0, 0, 200));
        double applied = 0;
        for (int i = 0; i <= 96; i++) {
            var dv = orbit.step(actual, 1, 1, 400, DT, 0.5625);
            if (i == 96) break;
            Vector3d p = new Vector3d(actual.position()), v = new Vector3d(actual.velocity()), predicted = new Vector3d(v);
            for (int n = 0; n < 8; n++) {
                for (int axis = 0; axis < 3; axis++) {
                    predicted.setComponent(axis, (float) (predicted.get(axis) + (float) (dv.get(axis) / 8)));
                    double thrust = axis == 2 ? 0.0073 * DT : 0;
                    v.setComponent(axis, (float) (v.get(axis) + (float) ((dv.get(axis) + thrust) / 8)));
                }
                p.fma(DT / 8, v);
            }
            applied += v.z - predicted.z;
            orbit.expectVelocity(predicted, new Vector3d(1e-8, 1e-8, 12 * Math.ulp((float) predicted.z)));
            actual = new StateVector(p, v);
        }
        assertTrue(applied > 0.01);
        assertEquals(applied, orbit.reference().velocity().z() - 200, 0.001);
    }

    @Test
    void wallImpulseUsesObservedPositionRatherThanAssumingAnImpulseTime() {
        var orbit = new ActiveOrbit("primary");
        orbit.step(START, MU, 1, 400, DT, 0.525);
        var stopped = new StateVector(START.position(), new Vector3d());
        orbit.step(stopped, MU, 1, 400, DT, 0.525);
        assertEquals(advance(stopped, DT), orbit.reference());
    }

    @Test
    void insideAndLateContactRecoverWithoutRebound() {
        for (int n : new int[]{8, 20}) {
            for (double speed : new double[]{0, -400}) {
                var orbit = new ActiveOrbit("primary");
                double p = speed == 0 ? 978 : 982, v = speed;
                double initial = p;
                double min = p;
                for (int i = 0; i < 160; i++) {
                    double dv = orbit.step(new StateVector(new Vector3d(p, 0, 0), new Vector3d(v, 0, 0)), MU,
                            980, 400, DT, (n + 1.0) / (2 * n)).x();
                    for (int sub = 0; sub < n; sub++) {
                        v += dv / n;
                        p += v * DT / n;
                        min = Math.min(min, p);
                        assertTrue(v <= 2.00000001);
                    }
                }
                assertTrue(min < 980);
                assertTrue(min >= initial - DT * (1 - (n + 1.0) / (2 * n)) * Math.max(0, -speed) - 1e-9);
                assertEquals(980.00001, p, 1e-6);
                assertEquals(0, v, 1e-7);
            }
        }
    }

    @Test
    void boundedCorrectionAndDiscontinuousTeleport() {
        var orbit = new ActiveOrbit("primary");
        orbit.step(START, MU, 1, 400, DT, 0.5);
        var ref = orbit.reference();
        var expected = advance(ref, DT);
        var shifted = new StateVector(ref.position().add(3, 0, 0, new Vector3d()), ref.velocity());
        var kick = orbit.step(shifted, MU, 1, 400, DT, 0.5);
        assertEquals(8 * DT, expected.velocity().distance(shifted.velocity().add(kick, new Vector3d())), 1e-12);
        var teleport = new StateVector(new Vector3d(500, 20, 0), new Vector3d(1, 0, 50));
        orbit.step(teleport, MU, 1, 400, DT, 0.5);
        assertEquals(advance(teleport, DT), orbit.reference());
    }

    @Test
    void capOnlyLimitsGravityAndContactRemovesOnlyInwardSpeed() {
        for (double speed : new double[]{399.9, 500}) {
            var orbit = new ActiveOrbit("primary");
            var state = new StateVector(START.position(), new Vector3d(-speed, 0, 0));
            var dv = orbit.step(state, MU, 1, 400, DT, 0.5);
            assertEquals(Math.max(400, speed), state.velocity().add(dv, new Vector3d()).length(), 1e-10);
        }
        for (double radial : new double[]{-10, 0, 10}) {
            var orbit = new ActiveOrbit("primary");
            var state = new StateVector(START.position(), new Vector3d(radial, 4, 3));
            var dv = orbit.step(state, MU, 1000, 400, DT, 0.5);
            assertEquals(new Vector3d(Math.max(radial, 0), 4, 3), state.velocity().add(dv, new Vector3d()));
        }
    }

    @Test
    void konstantSubstepsStopBeforeTheSurfaceAcrossSpeedsAndEntryPhases() {
        for (int speed = 0; speed <= 400; speed += 5) {
            for (int phase = 0; phase < 256; phase++) {
                var orbit = new ActiveOrbit("primary");
                double p = 980 + DT * speed * (2 + phase / 256.0) + 0.1;
                double v = -speed;
                for (int i = 0; i < 150; i++) {
                    var state = new StateVector(new Vector3d(p, 0, 0), new Vector3d(v, 0, 0));
                    float kick = (float) (orbit.step(state, MU, 980, 400, DT, 0.5625).x() / 8);
                    for (int sub = 0; sub < 8; sub++) {
                        v = (float) (v + kick);
                        p += v * (DT / 8);
                        assertTrue(p >= 980);
                    }
                    orbit.expectVelocity(new Vector3d(v, 0, 0), new Vector3d());
                    if (Math.abs(v) < 1e-4 && p < 980.01) break;
                }
                assertTrue(p >= 980 && p < 980.01 && Math.abs(v) < 1e-4);
            }
        }
    }

    @Test
    void rejectsNonfiniteStateWithoutAdvancingTime() {
        var orbit = new ActiveOrbit("primary");
        assertThrows(IllegalArgumentException.class, () -> orbit.step(START, Double.NaN, 0, 100, DT, 0.5));
        assertEquals(Epoch.at(0), orbit.epoch());
        assertNull(orbit.reference());
    }

    private static StateVector advance(StateVector input, double dt) {
        return ((PropagationResult.Success) KeplerPropagator.propagate(MU, input, dt)).state();
    }
}
