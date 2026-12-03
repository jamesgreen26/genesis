package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;
import shipwrights.genesis.space.orbit.PropagationResult.Reason;

import java.util.Optional;

public final class KeplerPropagator {
    private static final double ESCAPE_BAND = 0.125;
    private static final double MAX_BINDING_ERROR = 0x1p-40;
    private static final double MAX_PHASE_ERROR = 1e-8;
    private static final int MAX_BRACKET = 128;
    private static final int MAX_NEWTON = 128;

    private KeplerPropagator() {}

    /// Advances by signed seconds; radial motion stops at the first central singularity.
    public static PropagationResult propagate(double mu, StateVector state, double dt) {
        if (state == null || !state.isFinite()) return failure(Reason.NONFINITE_INPUT, null, "Expected finite state");
        Vector3dc position = state.position();
        Vector3dc velocity = state.velocity();
        double r = StateVector.length(position);
        if (r == 0) return failure(Reason.SINGULAR_RADIUS, null, "Initial position is the primary");
        if (!(mu > 0) || !Double.isFinite(mu)) return failure(Reason.INVALID_MU, state, "Expected positive finite mu");
        if (!Double.isFinite(dt)) return failure(Reason.NONFINITE_INPUT, state, "Expected finite time step");
        if (dt == 0) return new PropagationResult.Success(state);
        double speed = Math.sqrt(mu / r);
        double timeScale = r / speed;
        Vector3d unit = StateVector.divide(position, r);
        Vector3d v = StateVector.divide(velocity, speed);
        double alpha = 2 - v.lengthSquared();
        double periodError = 16 * Math.ulp(1.0) / Math.min(1, Math.abs(alpha));
        if (Math.abs(alpha) <= ESCAPE_BAND && Double.isFinite(r)) {
            Binding binding = escapeInverseAxis(mu, position, velocity, r);
            if (binding == null) return failure(Reason.NUMERIC_RANGE, state, "Binding energy is unresolved");
            alpha = binding.inverseAxis;
            periodError = 16 * Math.ulp(1.0) + 2 * binding.relativeError;
        }
        if (!Double.isFinite(alpha) || !(timeScale > 0) || !Double.isFinite(timeScale)) {
            return failure(Reason.NUMERIC_RANGE, state, "Cannot normalize initial state");
        }
        double radial = unit.dot(v);
        Vector3d h = OrbitalElements.angularMomentum(position, velocity);
        if (h.x == 0 && h.y == 0 && h.z == 0) {
            double collision = collisionTime(alpha, radial * Math.signum(dt));
            if (Double.isFinite(collision) && Math.abs(dt) / timeScale >= collision - 8 * Math.ulp(collision)) {
                return failure(Reason.COLLISION, state, "Time step reaches radial collision");
            }
        }
        if (alpha > 0) {
            double period = OrbitalElements.period(timeScale, alpha);
            if (period == 0) return failure(Reason.NUMERIC_RANGE, state, "Period underflows");
            double turns = Math.abs(dt) / period;
            if (turns > 0.5 && turns * (2 * Math.PI * periodError) > MAX_PHASE_ERROR) {
                return failure(Reason.NUMERIC_RANGE, state, "Period uncertainty exceeds mean-anomaly budget");
            }
            dt = Math.IEEEremainder(dt, period);
        }
        double t = Math.abs(dt) / timeScale;
        if (t == 0) return new PropagationResult.Success(state);
        if (!Double.isFinite(t)) return failure(Reason.NUMERIC_RANGE, state, "Scaled time overflows");
        double sign = Math.signum(dt);
        double x = solve(alpha, sign * radial, t);
        if (!Double.isFinite(x)) return failure(Reason.NO_CONVERGENCE, state, "Universal anomaly not resolved within iteration budget");
        Universal u = universal(alpha, sign * x);
        double g = Math.fma(radial, u.two, u.one);
        Vector3d p = unit.mul(1 - u.two, new Vector3d()).fma(g, v);
        double radius = StateVector.length(p);
        if (!(radius > 0) || !Double.isFinite(radius)) return failure(Reason.NUMERIC_RANGE, state, "Invalid final radius");
        double gDot = Math.fma(radial, u.one, Math.fma(-alpha, u.two, 1)) / radius;
        Vector3d w = v.mul(gDot, new Vector3d()).fma(-u.one / radius, unit);
        p.mul(r);
        w.mul(speed);
        if (!StateVector.isFinite(p) || !StateVector.isFinite(w) || StateVector.length(p) == 0) {
            return failure(Reason.NUMERIC_RANGE, state, "Propagated state is not representable");
        }
        return new PropagationResult.Success(new StateVector(p, w));
    }

    private record Binding(double inverseAxis, double relativeError) {}

    private static Binding escapeInverseAxis(double mu, Vector3dc position, Vector3dc velocity, double r) {
        int pScale = Math.getExponent(position.get(position.maxComponent()));
        int vScale = Math.getExponent(velocity.get(velocity.maxComponent()));
        double scaledMu = Math.scalb(mu, -pScale - 2 * vScale);
        DoubleDouble p2 = squaredNorm(position, pScale);
        DoubleDouble v2 = squaredNorm(velocity, vScale);
        if (p2 == null || v2 == null) return null;
        DoubleDouble twiceMu = new DoubleDouble(2 * scaledMu, 0, 0);
        DoubleDouble rhs = p2.multiply(v2).multiply(v2);
        DoubleDouble difference = twiceMu.multiply(twiceMu).add(-rhs.hi).add(-rhs.lo);
        double numerator = difference.hi + difference.lo;
        double error = rhs.error + difference.error;
        if (error > MAX_BINDING_ERROR * Math.abs(numerator)) return null;
        double denominator = scaledMu * (2 * scaledMu + v2.hi * Math.scalb(r, -pScale));
        double alpha = numerator / denominator;
        if (!Double.isFinite(alpha) || (alpha == 0 && numerator != 0)) return null;
        return new Binding(alpha, error == 0 ? 0 : error / Math.abs(numerator));
    }

    private static DoubleDouble squaredNorm(Vector3dc v, int scale) {
        DoubleDouble norm = new DoubleDouble(0, 0, 0);
        for (int i = 0; i < 3; i++) {
            double x = Math.scalb(v.get(i), -scale);
            if (v.get(i) != 0 && Math.abs(x) < 0x1p-80) return null;
            norm = norm.addProduct(x, x);
        }
        return norm;
    }

    private record DoubleDouble(double hi, double lo, double error) {
        private static double sumTail(double a, double b, double sum) {
            double bPart = sum - a;
            return (a - (sum - bPart)) + (b - bPart);
        }

        private DoubleDouble add(double value) {
            double head = hi + value;
            double carry = sumTail(hi, value, head);
            double tail = lo + carry;
            double discarded = Math.abs(sumTail(lo, carry, tail));
            double sum = head + tail;
            return new DoubleDouble(sum, sumTail(head, tail, sum),
                    discarded == 0 ? error : Math.nextUp(error + discarded));
        }

        private DoubleDouble addProduct(double a, double b) {
            double product = a * b;
            return add(product).add(Math.fma(a, b, -product));
        }

        private DoubleDouble multiply(DoubleDouble b) {
            double bound = 2 * (error * (Math.abs(b.hi) + b.error) + b.error * Math.abs(hi));
            return new DoubleDouble(0, 0, bound).addProduct(hi, b.hi).addProduct(hi, b.lo)
                    .addProduct(lo, b.hi).addProduct(lo, b.lo);
        }
    }

    private static PropagationResult.Failure failure(Reason reason, StateVector state, String message) {
        return new PropagationResult.Failure(reason, Optional.ofNullable(state), message);
    }

    private static double collisionTime(double alpha, double radial) {
        if (radial >= 0 && alpha <= 0) return Double.POSITIVE_INFINITY;
        double k = Math.sqrt(Math.abs(alpha));
        double x;
        if (alpha > 0) {
            x = 2 * Math.atan2(k, Math.abs(radial)) / k;
        } else if (alpha < 0) {
            double s = k / Math.sqrt(2);
            x = 2 * Math.log1p(s + s * (s / (1 + Math.hypot(1, s)))) / k;
        } else {
            x = Math.sqrt(2);
        }
        double inward = universal(alpha, x).three;
        return radial > 0 ? OrbitalElements.period(1, alpha) - inward : inward;
    }

    private static double solve(double alpha, double radial, double t) {
        double lo = 0;
        double hi = Math.min(1, t);
        if (t > 1 && alpha == 0) hi = Math.cbrt(t);
        if (t > 1 && alpha < 0) hi = Math.min(Math.cbrt(t), Math.log1p(t) / Math.sqrt(-alpha));
        for (int i = 0; i < MAX_BRACKET; i++) {
            double residual = residual(universal(alpha, hi), hi, alpha, radial, t);
            if (!(residual < 0)) break;
            lo = hi;
            hi *= 2;
            if (i == MAX_BRACKET - 1) return Double.NaN;
        }
        double x = hi;
        for (int i = 0; i < MAX_NEWTON; i++) {
            Universal u = universal(alpha, x);
            double residual = residual(u, x, alpha, radial, t);
            if (residual == 0) return x;
            if (residual < 0) lo = x;
            else hi = x;
            double derivative = Math.fma(radial, u.one, Math.fma(1 - alpha, u.two, 1));
            double step = residual / derivative;
            if (derivative > 0 && Double.isFinite(derivative) && Math.abs(step) <= 4 * Math.ulp(x)) return x;
            double midpoint = lo + (hi - lo) / 2;
            if (hi - lo <= 4 * Math.ulp(hi)) return Double.isFinite(residual) ? midpoint : Double.NaN;
            double candidate = x - step;
            x = candidate > lo && candidate < hi && !(residual > t && candidate > midpoint) ? candidate : midpoint;
        }
        return Double.NaN;
    }

    private static double residual(Universal u, double x, double alpha, double radial, double t) {
        return Math.fma(1 - alpha, u.three, Math.fma(radial, u.two, x)) - t;
    }

    private record Universal(double one, double two, double three) {}

    private static Universal universal(double alpha, double x) {
        double k = Math.sqrt(Math.abs(alpha));
        double angle = k * x;
        if (Math.abs(angle) <= 0.5) {
            double z = -alpha * x * x;
            double c = 0.5, s = 1.0 / 6, cTerm = c, sTerm = s;
            for (int n = 1; n <= 8; n++) {
                cTerm *= z / ((2 * n + 1) * (2 * n + 2));
                sTerm *= z / ((2 * n + 2) * (2 * n + 3));
                c += cTerm;
                s += sTerm;
            }
            double two = x * (x * c);
            double three = x * (x * (x * s));
            return new Universal(x * Math.fma(z, s, 1), two, three);
        }
        double half = (alpha > 0 ? Math.sin(angle / 2) : Math.sinh(angle / 2)) / k;
        double one = (alpha > 0 ? Math.sin(angle) : Math.sinh(angle)) / k;
        return new Universal(one, 2 * half * half, (x - one) / alpha);
    }
}
