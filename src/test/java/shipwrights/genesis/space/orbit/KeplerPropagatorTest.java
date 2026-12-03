package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class KeplerPropagatorTest {
    private static final double CONSERVATION = 1e-8;
    private static final double LOCAL_PHASE = 2e-12;

    @Test
    void allConicsMatchIndependentTrueAnomalyAndFlightTime() {
        double[][] cases = {{34000, 100}, {1.47e6, 12000}, {1.47e6, 1e6}, {1e8, 2400}, {3e9, 1e6}};
        for (double[] fixture : cases) {
            double mu = fixture[0], q = fixture[1];
            for (double e : new double[]{0, .7, .95, 1 - 1e-7, 1, 1 + 1e-7, 1.5, 5}) {
                double p = q * (1 + e);
                double speed = Math.sqrt(mu / p);
                for (double tilt : new double[]{.41, 2.8}) {
                    StateVector initial = oriented(q, 0, 0, speed * (1 + e), tilt);
                    for (double d : new double[]{-.45, .45}) {
                        double angle = 2 * Math.atan(d);
                        double r = p / (1 + e * Math.cos(angle));
                        StateVector expected = oriented(r * Math.cos(angle), r * Math.sin(angle),
                                -speed * Math.sin(angle), speed * (e + Math.cos(angle)), tilt);
                        double dt = flightTime(q, e, speed, d);
                        StateVector actual = advance(mu, initial, dt);
                        assertState(expected, actual, LOCAL_PHASE);
                        assertState(initial, advance(mu, actual, -dt), LOCAL_PHASE);
                        assertEquals(energy(mu, initial), energy(mu, actual), LOCAL_PHASE * mu / q);
                        assertVector(momentum(initial), momentum(actual), LOCAL_PHASE);
                    }
                }
            }
        }
    }

    private static double flightTime(double q, double e, double speed, double d) {
        double ratio = (e - 1) / (e + 1) * d * d;
        double sum = 0, power = 1;
        for (int n = 0; n < 32; n++) {
            sum += (n + 1) * power * d * (1.0 / (2 * n + 1) + d * d / (2 * n + 3));
            power *= ratio;
        }
        return 2 * q / (speed * (1 + e)) * sum;
    }

    @Test
    void thousandPeriodsPlusKnownEccentricAnomaly() {
        double mu = 1.47e6, a = 100000, meanMotion = Math.sqrt(mu / a) / a;
        for (double e : new double[]{0, .7, .95}) {
            double b = a * Math.sqrt(1 - e * e);
            StateVector initial = oriented(a * (1 - e), 0, 0, b * meanMotion / (1 - e), 2.3);
            for (double anomaly : new double[]{-1.23, 2.1}) {
                double c = Math.cos(anomaly), s = Math.sin(anomaly);
                double rate = meanMotion / (1 - e * c);
                StateVector expected = oriented(a * (c - e), b * s, -a * s * rate, b * c * rate, 2.3);
                double dt = (Math.copySign(2000 * Math.PI, anomaly) + anomaly - e * s) / meanMotion;
                assertState(expected, advance(mu, initial, dt), 1e-9);
            }
            StateVector state = initial;
            double step = 2 * Math.PI / meanMotion * (1000.0 / 1024);
            double energy = energy(mu, initial);
            for (int i = 0; i < 1024; i++) {
                state = advance(mu, state, step);
                assertEquals(energy, energy(mu, state), CONSERVATION * Math.abs(energy));
                assertVector(momentum(initial), momentum(state), CONSERVATION);
            }
        }
    }

    @Test
    void incomingHyperbolaCrossesPeriapsis() {
        double mu = 1e8, a = 50000, e = 1.5, anomaly = 2.3;
        double c = Math.cosh(anomaly), s = Math.sinh(anomaly), b = a * Math.sqrt(e * e - 1);
        double n = Math.sqrt(mu / a) / a, rate = n / (e * c - 1);
        StateVector incoming = oriented(a * (e - c), -b * s, a * s * rate, b * c * rate, .37);
        StateVector outgoing = oriented(a * (e - c), b * s, -a * s * rate, b * c * rate, .37);
        double dt = 2 * (e * s - anomaly) / n;
        assertState(outgoing, advance(mu, incoming, dt), LOCAL_PHASE);
        assertState(incoming, advance(mu, outgoing, -dt), LOCAL_PHASE);
    }

    @Test
    void hugeSignedCircularStepUsesPeriodBeforeSolving() {
        double r = 8192, mu = 8 * r * r, speed = 256;
        StateVector initial = oriented(r, 0, 0, speed, 0);
        assertSame(initial, advance(mu, initial, 0));
        BigDecimal tau = new BigDecimal("6.283185307179586476925286766559005768394338798750211641949889");
        for (double dt : new double[]{1e6, -1e6}) {
            double angle = new BigDecimal(dt / 32).remainder(tau).doubleValue();
            assertState(oriented(r * Math.cos(angle), r * Math.sin(angle), -speed * Math.sin(angle),
                    speed * Math.cos(angle), 0), advance(mu, initial, dt), LOCAL_PHASE);
        }
        for (double dt : new double[]{4e17, -4e17, 1e200, -Double.MAX_VALUE}) {
            assertFailure(mu, initial, dt, PropagationResult.Reason.NUMERIC_RANGE, true);
        }
    }

    @Test
    void phaseGuardStraddlesTheMeanAnomalyBudget() {
        double r = 8192, speed = 256, mu = r * speed * speed, timeScale = r / speed;
        var initial = oriented(r, 0, 0, speed, 0);
        double limit = timeScale * 1e-8 / (16 * Math.ulp(1.0));
        for (int sign : new int[]{1, -1}) {
            double dt = sign * limit * (1 - 1e-6), angle = dt / timeScale;
            var expected = oriented(r * Math.cos(angle), r * Math.sin(angle), -speed * Math.sin(angle), speed * Math.cos(angle), 0);
            assertState(expected, advance(mu, initial, dt), 1e-8);
            var failure = assertInstanceOf(PropagationResult.Failure.class, KeplerPropagator.propagate(mu, initial, sign * limit * (1 + 1e-6)));
            assertEquals(PropagationResult.Reason.NUMERIC_RANGE, failure.reason());
            assertSame(initial, failure.lastValid().orElseThrow());
            assertTrue(failure.diagnostic().contains("mean-anomaly") || failure.diagnostic().contains("phase"), failure::diagnostic);
        }
    }

    @Test
    void longNearEscapeStepsRespectBindingEnergyBelowDisplayResolution() {
        double r = 8192, mu = 8 * r * r, dt = 1e26;
        for (double tangential : new double[]{Math.nextDown(1.0), Math.nextUp(1.0)}) {
            double alpha = (1 - tangential) * (1 + tangential);
            assertNearEscapeReference(mu, r, alpha, tangential, oriented(r, 0, 256, 256 * tangential, 0), dt);
        }
        for (double vz : new double[]{Math.nextDown(3.0), Math.nextUp(3.0)}) {
            double alpha = (3 - vz) * (3 + vz) / 12.5;
            double tangential = (75 * vz - 100 * 4) / (125 * Math.sqrt(12.5));
            assertNearEscapeReference(1562.5, 125, alpha, tangential, oriented(75, 100, 4, vz, 0), dt);
        }
    }

    private static void assertNearEscapeReference(double mu, double r, double alpha, double tangential,
                                                  StateVector state, double dt) {
        boolean bound = alpha > 0;
        double a = r / Math.abs(alpha);
        double e = Math.sqrt(1 - alpha * tangential * tangential);
        double mean = dt / (r / Math.sqrt(mu / r)) * Math.pow(Math.abs(alpha), 1.5);
        if (bound) mean = Math.IEEEremainder(mean, 2 * Math.PI);
        double lo = bound ? -Math.PI : 0, hi = bound ? Math.PI : 10;
        for (int i = 0; i < 64; i++) {
            double mid = (lo + hi) / 2;
            double m = bound ? mid - e * Math.sin(mid) : e * Math.sinh(mid) - mid;
            if (m < mean) lo = mid;
            else hi = mid;
        }
        double anomaly = (lo + hi) / 2;
        double expectedR = a * (bound ? 1 - e * Math.cos(anomaly) : e * Math.cosh(anomaly) - 1);
        StateVector actual = advance(mu, state, dt);
        assertEquals(expectedR, actual.position().length(), LOCAL_PHASE * expectedR);
        double expectedSpeed = Math.sqrt(mu * (2 / expectedR - alpha / r));
        assertEquals(expectedSpeed, actual.velocity().length(), LOCAL_PHASE * expectedSpeed);
    }

    @Test
    void hugeEscapeStepsAgreeWithBarkerTimeAndHyperbolicAsymptote() {
        double q = 20000, mu = 1e8, circularSpeed = Math.sqrt(mu / q);
        for (int sign : new int[]{-1, 1}) {
            double d = sign * 1e30;
            double dt = Math.sqrt(2) * q / circularSpeed * (d + d * d * d / 3);
            double escape = Math.sqrt(2 * mu / q);
            StateVector parabola = advance(mu, oriented(q, 0, 0, escape, 0), dt);
            assertState(oriented(q * (1 - d * d), 2 * q * d, -escape * d / (1 + d * d),
                    escape / (1 + d * d), 0), parabola, LOCAL_PHASE);
            assertEquals(escape / (1 + d * d), parabola.velocity().z(), LOCAL_PHASE * escape / (1 + d * d));

            double e = 5, excess = Math.sqrt(e - 1) * circularSpeed;
            double vx = -sign * excess / e, vz = excess * Math.sqrt(1 - 1 / (e * e));
            StateVector hyperbola = advance(mu, oriented(q, 0, 0, circularSpeed * Math.sqrt(e + 1), 0), dt);
            assertState(oriented(dt * vx, dt * vz, vx, vz, 0), hyperbola, LOCAL_PHASE);
        }
    }

    @Test
    void radialFreeFallFromRestAndNearRadialRoundTrip() {
        double r = 10000, mu = 1e8, scale = r / Math.sqrt(mu / r);
        StateVector rest = oriented(r, 0, 0, 0, 0);
        double t = (Math.PI / 2 + 1) / Math.sqrt(8) * scale;
        for (int sign : new int[]{-1, 1}) {
            assertState(oriented(r / 2, 0, -sign * Math.sqrt(2 * mu / r), 0, 0), advance(mu, rest, sign * t), LOCAL_PHASE);
            double collision = Math.PI / Math.sqrt(8) * scale;
            for (double multiplier : new double[]{1, 1.1, 10000}) {
                assertFailure(mu, rest, sign * collision * multiplier, PropagationResult.Reason.COLLISION, true);
            }
        }
        for (double vx : new double[]{-200, -Math.sqrt(2 * mu / r), -20, 20, Math.sqrt(2 * mu / r), 200}) {
            for (double vz : new double[]{0, 1e-7}) {
                StateVector start = oriented(r, 0, vx, vz, 0);
                for (double dt : new double[]{-10, 10}) assertState(start, advance(mu, advance(mu, start, dt), -dt), LOCAL_PHASE);
            }
            assertFailure(mu, oriented(r, 0, vx, 0, 0), -Math.copySign(1e5, vx), PropagationResult.Reason.COLLISION, true);
        }
    }

    @Test
    void invalidOrUnrepresentableRequestsReturnStructuredFailures() {
        StateVector good = oriented(100, 0, 0, 10, 0);
        for (double mu : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertFailure(mu, good, 0, PropagationResult.Reason.INVALID_MU, true);
        }
        assertFailure(34000, good, Double.NaN, PropagationResult.Reason.NONFINITE_INPUT, true);
        assertFailure(34000, oriented(0, 0, 0, 0, 0), 0, PropagationResult.Reason.SINGULAR_RADIUS, false);
        assertFailure(34000, oriented(Double.NaN, 0, 0, 0, 0), 0, PropagationResult.Reason.NONFINITE_INPUT, false);
        assertFailure(34000, oriented(100, 0, Double.POSITIVE_INFINITY, 0, 0), 1, PropagationResult.Reason.NONFINITE_INPUT, false);
        assertFailure(34000, oriented(100, 0, Double.MAX_VALUE, 0, 0), 1, PropagationResult.Reason.NUMERIC_RANGE, true);
    }

    private static void assertFailure(double mu, StateVector state, double dt, PropagationResult.Reason reason, boolean hasLast) {
        PropagationResult result = KeplerPropagator.propagate(mu, state, dt);
        assertTrue(result instanceof PropagationResult.Failure, result::toString);
        PropagationResult.Failure failure = (PropagationResult.Failure) result;
        assertEquals(reason, failure.reason());
        assertFalse(failure.diagnostic().isBlank());
        if (hasLast) assertSame(state, failure.lastValid().orElseThrow());
        else assertTrue(failure.lastValid().isEmpty());
    }

    private static StateVector advance(double mu, StateVector state, double dt) {
        PropagationResult result = KeplerPropagator.propagate(mu, state, dt);
        assertTrue(result instanceof PropagationResult.Success, result::toString);
        return ((PropagationResult.Success) result).state();
    }

    private static StateVector oriented(double x, double z, double vx, double vz, double tilt) {
        return new StateVector(new Vector3d(x, z * Math.sin(tilt), z * Math.cos(tilt)),
                new Vector3d(vx, vz * Math.sin(tilt), vz * Math.cos(tilt)));
    }

    private static double energy(double mu, StateVector state) {
        return state.velocity().lengthSquared() / 2 - mu / state.position().length();
    }

    private static Vector3dc momentum(StateVector state) {
        return state.position().cross(state.velocity(), new Vector3d());
    }

    private static void assertState(StateVector expected, StateVector actual, double relative) {
        assertVector(expected.position(), actual.position(), relative);
        assertVector(expected.velocity(), actual.velocity(), relative);
    }

    private static void assertVector(Vector3dc expected, Vector3dc actual, double relative) {
        assertEquals(0, expected.distance(actual), expected.length() * relative, () -> expected + " vs " + actual);
    }
}
