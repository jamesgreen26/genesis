package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.List;

public final class SurfaceVelocity {
    public static Vector3d inelastic(Vector3dc velocity, Vector3dc normal, double minimum) {
        var plane = new Plane(normal, minimum);
        var result = new Vector3d(velocity);
        double closing = plane.minimum - result.dot(plane.normal);
        if (closing > 0) result.fma(closing / plane.normal.lengthSquared(), plane.normal);
        return result;
    }
    public record Plane(Vector3dc normal, double minimum, boolean recoveryLimit) {
        public Plane(Vector3dc normal, double minimum) { this(normal, minimum, false); }
        public Plane {
            if (!normal.isFinite() || !(normal.length() > 0) || !Double.isFinite(normal.length()) || !Double.isFinite(minimum))
                throw new IllegalArgumentException("Nonfinite or degenerate velocity constraint");
        }
    }

    static boolean safe(Vector3dc v, List<Plane> planes) {
        if (!v.isFinite()) return false;
        for (var plane : planes) if (!(v.dot(plane.normal) >= plane.minimum - 16 * Math.ulp(Math.max(1, Math.abs(plane.minimum))))) return false;
        return true;
    }

    static Vector3d closest(Vector3dc desired, List<Plane> planes, double ceiling) {
        var result = bounded(desired, planes, ceiling);
        if (result == null && Double.isFinite(ceiling)) result = bounded(desired, planes, Double.POSITIVE_INFINITY);
        if (result == null) throw new IllegalArgumentException("Incompatible surface constraints");
        return result;
    }

    static Vector3d bounded(Vector3dc desired, List<Plane> planes, double ceiling) {
        if (!desired.isFinite() || !(ceiling >= 0) || !Double.isFinite(desired.length())) throw new IllegalArgumentException("Invalid velocity solve");
        if (desired.length() <= ceiling && safe(desired, planes)) return new Vector3d(desired);
        SurfaceVelocity search = new SurfaceVelocity(desired, planes, ceiling);
        search.face(0, 0, new Vector3d());
        return search.best;
    }

    private final Vector3dc desired;
    private final List<Plane> planes;
    private final double ceiling;
    private final Vector3d[] axes = new Vector3d[3];
    private Vector3d best;
    private double cost = Double.POSITIVE_INFINITY;

    private SurfaceVelocity(Vector3dc desired, List<Plane> planes, double ceiling) {
        this.desired = desired;
        this.planes = planes;
        this.ceiling = ceiling;
    }

    private void face(int first, int rank, Vector3d origin) {
        double radius = origin.length();
        if (!Double.isFinite(radius) || radius > ceiling + 8 * Math.ulp(ceiling)) return;
        Vector3d tangent = new Vector3d(desired);
        for (int i = 0; i < rank; i++) tangent.fma(-desired.dot(axes[i]), axes[i]);
        if (rank == 3) tangent.zero();
        double extent = Math.sqrt(Math.max(0, (ceiling - radius) * (ceiling + radius)));
        if (tangent.length() > extent) tangent.normalize(extent);
        Vector3d candidate = tangent.add(origin);
        double distance = desired.distanceSquared(candidate);
        if (distance >= cost) return;
        if (safe(candidate, planes)) {
            best = candidate;
            cost = distance;
            return;
        }
        if (rank == 3) return;
        for (int i = first; i < planes.size(); i++) {
            var plane = planes.get(i);
            Vector3d direction = new Vector3d(plane.normal);
            for (int k = 0; k < rank; k++) direction.fma(-direction.dot(axes[k]), axes[k]);
            double length = direction.length();
            if (length <= 8 * Math.ulp(plane.normal.length())) continue;
            axes[rank] = direction.div(length);
            face(i + 1, rank + 1, new Vector3d(origin).fma((plane.minimum - origin.dot(plane.normal)) / length, direction));
        }
    }
}
