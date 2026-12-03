package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.OptionalDouble;

/// Inclination is measured in radians from the −Y normal and is zero for radial motion.
/// The semimajor axis is negative for hyperbolas and positive infinity for parabolas.
public record OrbitalElements(double specificEnergy, Vector3dc angularMomentum, Vector3dc eccentricityVector,
                              double semiMajorAxis, double periapsis, OptionalDouble apoapsis,
                              OptionalDouble period, double inclination, Type type) {
    private static final double ROUND_OFF = 8 * Math.ulp(2.0);

    public enum Type { CIRCULAR, ELLIPTIC, PARABOLIC, HYPERBOLIC }

    public OrbitalElements {
        angularMomentum = new Vector3d(angularMomentum);
        eccentricityVector = new Vector3d(eccentricityVector);
    }

    @Override
    public Vector3dc angularMomentum() {
        return new Vector3d(angularMomentum);
    }

    @Override
    public Vector3dc eccentricityVector() {
        return new Vector3d(eccentricityVector);
    }

    public double eccentricity() {
        return StateVector.length(eccentricityVector);
    }

    public static OrbitalElements of(double mu, StateVector state) {
        if (!(mu > 0) || !Double.isFinite(mu) || state == null || !state.isFinite()) {
            throw new IllegalArgumentException("Expected finite state and positive finite mu");
        }
        Vector3dc position = state.position();
        Vector3dc velocity = state.velocity();
        double r = StateVector.length(position);
        if (!(r > 0) || !Double.isFinite(r)) throw new IllegalArgumentException("Invalid radius");
        double speed = Math.sqrt(mu / r);
        Vector3d unit = StateVector.divide(position, r);
        Vector3d v = StateVector.divide(velocity, speed);
        Vector3d h = angularMomentum(position, velocity);
        Vector3d scaledH = StateVector.divide(StateVector.divide(h, r), speed);
        Vector3d e = v.cross(scaledH, new Vector3d()).sub(unit);
        double ecc = StateVector.length(e);
        double alpha = displayInverseAxis(v);
        double energy = -0.5 * alpha * speed * speed;
        double a = alpha == 0 ? Double.POSITIVE_INFINITY : r / alpha;
        double q = r * (scaledH.lengthSquared() / (1 + ecc));
        double tilt = h.x() == 0 && h.y() == 0 && h.z() == 0 ? 0 : Math.atan2(Math.hypot(h.x(), h.z()), -h.y());
        Type type = alpha < 0 ? Type.HYPERBOLIC : alpha == 0 ? Type.PARABOLIC : ecc <= ROUND_OFF ? Type.CIRCULAR : Type.ELLIPTIC;
        OptionalDouble apo = alpha > 0 ? OptionalDouble.of(a * (1 + ecc)) : OptionalDouble.empty();
        OptionalDouble period = alpha > 0 ? OptionalDouble.of(period(r / speed, alpha)) : OptionalDouble.empty();
        if (!StateVector.isFinite(h) || !Double.isFinite(ecc) || !Double.isFinite(energy) || !Double.isFinite(q)
                || (alpha != 0 && !Double.isFinite(a)) || !Double.isFinite(apo.orElse(0))
                || !Double.isFinite(period.orElse(1)) || period.orElse(1) <= 0) {
            throw new IllegalArgumentException("Orbital elements exceed numeric range");
        }
        return new OrbitalElements(energy, h, e, a, q, apo, period, tilt, type);
    }

    static Vector3d angularMomentum(Vector3dc p, Vector3dc v) {
        return new Vector3d(minor(p.y(), v.z(), p.z(), v.y()), minor(p.z(), v.x(), p.x(), v.z()),
                minor(p.x(), v.y(), p.y(), v.x()));
    }

    private static double minor(double a, double b, double c, double d) {
        double cd = c * d;
        return Math.fma(a, b, -cd) - Math.fma(c, d, -cd);
    }

    private static double displayInverseAxis(Vector3dc velocity) {
        double alpha = 2 - velocity.lengthSquared();
        return Math.abs(alpha) <= ROUND_OFF ? 0 : alpha;
    }

    static double period(double timeScale, double alpha) {
        return (2 * Math.PI / (alpha * Math.sqrt(alpha))) * timeScale;
    }
}
