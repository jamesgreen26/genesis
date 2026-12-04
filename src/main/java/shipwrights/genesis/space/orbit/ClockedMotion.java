package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.Optional;

public record ClockedMotion(CelestialMotion source, Epoch start, double rate) implements CelestialMotion {
    private Epoch at(Epoch t) { return start.plus(t.since(start) * rate); }

    public Vector3dc position(String id, Epoch t) { return source.position(id, at(t)); }
    public Vector3dc velocity(String id, Epoch t) {
        return rate == 0 ? new Vector3d() : new Vector3d(source.velocity(id, at(t))).mul(rate);
    }
    public double relativeSpeedBound(String id, Optional<String> frame, Epoch a, Epoch b) {
        return rate == 0 ? 0 : source.relativeSpeedBound(id, frame, at(a), at(b)) * rate;
    }
    public double relativeAccelerationBound(String id, Optional<String> frame, Epoch a, Epoch b) {
        return rate == 0 ? 0 : source.relativeAccelerationBound(id, frame, at(a), at(b)) * rate * rate;
    }
}
