package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OrbitalElementsTest {
    @Test
    void periapsisStateRecoversSignedEnergyAxesAndPlane() {
        double mu = 3e9, q = 100000, tilt = 2.4;
        for (double e : new double[]{0, .7, .95, 1 - 1e-7, 1, 1 + 1e-7, 1.5, 5}) {
            double speed = Math.sqrt(mu / q * (1 + e));
            StateVector state = new StateVector(new Vector3d(q, 0, 0),
                    new Vector3d(0, speed * Math.sin(tilt), speed * Math.cos(tilt)));
            OrbitalElements orbit = OrbitalElements.of(mu, state);
            assertEquals(e, orbit.eccentricity(), 4e-15);
            assertEquals(0, orbit.eccentricityVector().distance(new Vector3d(e, 0, 0)), 4e-15);
            assertEquals(0, orbit.angularMomentum().distance(new Vector3d(0, -q * speed * Math.cos(tilt),
                    q * speed * Math.sin(tilt))), 2e-15 * q * speed);
            assertEquals(mu / q * (e - 1) / 2, orbit.specificEnergy(), 2e-15 * mu / q);
            assertEquals(q, orbit.periapsis(), 2e-15 * q);
            assertEquals(tilt, orbit.inclination(), 2e-15);
            assertEquals(e == 0 ? OrbitalElements.Type.CIRCULAR : e < 1 ? OrbitalElements.Type.ELLIPTIC :
                    e == 1 ? OrbitalElements.Type.PARABOLIC : OrbitalElements.Type.HYPERBOLIC, orbit.type());
            if (e == 1) assertEquals(Double.POSITIVE_INFINITY, orbit.semiMajorAxis());
            else {
                double a = q / (1 - e);
                double relative = 4e-15 / Math.min(1, Math.abs(1 - e));
                assertEquals(a, orbit.semiMajorAxis(), relative * Math.abs(a));
                if (e < 1) {
                    double period = 2 * Math.PI * a * Math.sqrt(a / mu);
                    assertEquals(period, orbit.period().orElseThrow(), 2 * relative * period);
                    assertEquals(a * (1 + e), orbit.apoapsis().orElseThrow(), relative * a * (1 + e));
                }
            }
            assertEquals(e < 1, orbit.apoapsis().isPresent());
            assertEquals(e < 1, orbit.period().isPresent());
        }
    }

    @Test
    void radialStateHasZeroPeriapsisAndConventionalInclination() {
        OrbitalElements orbit = OrbitalElements.of(34000, new StateVector(new Vector3d(0, 100, 0), new Vector3d()));
        assertEquals(1, orbit.eccentricity());
        assertEquals(0, orbit.periapsis());
        assertEquals(0, orbit.inclination());
        assertEquals(100, orbit.apoapsis().orElseThrow());
        assertEquals(OrbitalElements.Type.ELLIPTIC, orbit.type());
    }

    @Test
    void vectorsCannotMutateElementsOrPropagatedStates() {
        Vector3d p = new Vector3d(100, 0, 0), v = new Vector3d(0, 0, 10);
        StateVector state = new StateVector(p, v);
        OrbitalElements orbit = OrbitalElements.of(34000, state);
        double e = orbit.eccentricity();
        p.zero();
        v.zero();
        ((Vector3d) orbit.angularMomentum()).zero();
        ((Vector3d) orbit.eccentricityVector()).zero();
        assertEquals(1000, orbit.angularMomentum().length());
        assertEquals(e, orbit.eccentricity());
        StateVector result = ((PropagationResult.Success) KeplerPropagator.propagate(34000, state, 1)).state();
        double r = result.position().length();
        ((Vector3d) result.position()).zero();
        assertEquals(r, result.position().length());
        assertEquals(100, state.position().length());
    }

    @Test
    void invalidElementsAreRejected() {
        StateVector rest = new StateVector(new Vector3d(100, 0, 0), new Vector3d());
        assertThrows(IllegalArgumentException.class, () -> OrbitalElements.of(0, rest));
        assertThrows(IllegalArgumentException.class, () -> OrbitalElements.of(Double.NaN, rest));
        assertThrows(IllegalArgumentException.class, () -> OrbitalElements.of(34000, new StateVector(new Vector3d(), new Vector3d())));
        assertThrows(IllegalArgumentException.class, () -> OrbitalElements.of(34000,
                new StateVector(rest.position(), new Vector3d(Double.NaN, 0, 0))));
    }
}
