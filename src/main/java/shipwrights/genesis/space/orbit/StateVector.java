package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;

/// Primary-relative position is in blocks and velocity is in blocks/s.
public record StateVector(Vector3dc position, Vector3dc velocity) {
    public StateVector {
        position = new Vector3d(position);
        velocity = new Vector3d(velocity);
    }

    @Override
    public Vector3dc position() {
        return new Vector3d(position);
    }

    @Override
    public Vector3dc velocity() {
        return new Vector3d(velocity);
    }

    boolean isFinite() {
        return isFinite(position) && isFinite(velocity);
    }

    static boolean isFinite(Vector3dc vector) {
        return Double.isFinite(vector.x()) && Double.isFinite(vector.y()) && Double.isFinite(vector.z());
    }

    static double length(Vector3dc vector) {
        return Math.hypot(Math.hypot(vector.x(), vector.y()), vector.z());
    }

    static Vector3d divide(Vector3dc vector, double divisor) {
        return new Vector3d(vector.x() / divisor, vector.y() / divisor, vector.z() / divisor);
    }
}
