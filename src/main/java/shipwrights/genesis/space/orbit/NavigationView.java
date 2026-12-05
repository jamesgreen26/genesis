package shipwrights.genesis.space.orbit;

import java.util.Optional;
import org.joml.Vector3d;
import org.joml.Vector3dc;

public record NavigationView(Zoom zoom, Optional<String> centre, StateVector anchor, double range, double radius) {
    public enum Zoom { PRIMARY, LOCAL, SYSTEM }
    public static double stableRange(double desired, double previous) {
        if (!(desired > 0 && Double.isFinite(desired))) desired = 100;
        if (previous > 0 && desired <= previous && desired >= previous * .375) return previous;
        return Math.scalb(
                1d, Math.getExponent(desired) + (Math.scalb(1d, Math.getExponent(desired)) < desired ? 1 : 0));
    }
    public Vector3d position(Vector3dc global, CelestialMotion motion, Epoch time) {
        var p = new Vector3d(global);
        centre.ifPresent(id -> p.sub(motion.position(id, time)));
        p.sub(anchor.position());
        if (zoom == Zoom.SYSTEM) {
            double d = p.length() / range;
            if (d > 0) p.mul(Math.log1p(32 * d) / (Math.log(33) * d));
        }
        return p;
    }
    public double step(double acceleration, double speed) {
        return step(acceleration, speed, 0);
    }
    public double step(double acceleration, double speed, double minimumRange) {
        double curvature = acceleration;
        if (zoom == Zoom.SYSTEM) {
            double k = range / 32;
            double slope = minimumRange > 0 ? Math.log1p(minimumRange / k) / minimumRange : 1 / k;
            double hessian =
                    minimumRange > 0 ? 1 / Math.pow(k + minimumRange, 2) + 3 * slope / minimumRange : 3 / (k * k);
            curvature = range / Math.log(33) * (slope * acceleration + Math.min(3 / (k * k), hessian) * speed * speed);
        }
        return curvature == 0 ? Double.POSITIVE_INFINITY : Math.sqrt(8 * range / (radius * 256 * curvature));
    }
}
