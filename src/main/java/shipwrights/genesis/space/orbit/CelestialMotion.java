package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.Optional;

/// Motion uses global, nonrotating axes.
public interface CelestialMotion {
    static CelestialMotion stationary(Vector3dc centre) {
        var fixed = new Vector3d(centre);
        return new CelestialMotion() {
            public Vector3dc position(String id, Epoch t) { return new Vector3d(fixed); }
            public Vector3dc velocity(String id, Epoch t) { return new Vector3d(); }
            public double relativeSpeedBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 0; }
            public double relativeAccelerationBound(String id, Optional<String> frame, Epoch from, Epoch to) { return 0; }
        };
    }

    /// Returns a fresh global position in blocks.
    Vector3dc position(String bodyId, Epoch time);

    /// Returns a fresh global velocity in blocks/s.
    Vector3dc velocity(String bodyId, Epoch time);

    /// Bounds relative speed in blocks/s over the closed interval, or returns positive infinity if unknown. An empty primary denotes the inertial origin.
    double relativeSpeedBound(String bodyId, Optional<String> primary, Epoch from, Epoch to);

    /// Bounds relative acceleration in blocks/s² over the closed interval, or returns positive infinity if unknown.
    double relativeAccelerationBound(String bodyId, Optional<String> primary, Epoch from, Epoch to);

    default Vector3dc position(String bodyId, double time) { return position(bodyId, Epoch.at(time)); }

    default Vector3dc velocity(String bodyId, double time) { return velocity(bodyId, Epoch.at(time)); }
}
