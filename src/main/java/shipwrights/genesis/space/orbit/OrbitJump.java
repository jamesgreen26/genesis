package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;

import java.util.Optional;

public final class OrbitJump {
    private OrbitJump() {}

    public record Landing(Optional<String> primary, StateVector relative, StateVector global, boolean parked) {
        public Landing frozen(CelestialMotion motion, Epoch epoch) {
            var stoppedFrame = new ClockedMotion(motion, epoch, 0);
            var destination = parked ? new StateVector(global.position(), new Vector3d())
                    : OrbitalFrame.global(relative, primary, stoppedFrame, epoch);
            return new Landing(primary, OrbitalFrame.relative(destination, primary, stoppedFrame, epoch), destination, parked);
        }
    }

    public static StateVector advance(OrbitalSystem system, CelestialMotion motion, Optional<String> frame,
                                      StateVector global, Epoch from, Epoch to) {
        return landing(system, motion, frame, global, from, to).global();
    }

    public static Landing landing(OrbitalSystem system, CelestialMotion motion, Optional<String> frame,
                                      StateVector global, Epoch from, Epoch to) {
        return landing(system, system, motion, frame, global, from, to);
    }

    public static Landing landing(OrbitalSystem arcSystem, OrbitalSystem fullSystem, CelestialMotion motion, Optional<String> frame,
                                  StateVector global, Epoch from, Epoch to) {
        var start = OrbitalFrame.relative(global, frame, motion, from);
        var result = PatchedConicPropagator.advance(arcSystem, motion, frame, start, from, to, 16384);
        var reached = OrbitalFrame.global(result.state(), result.primary(), motion, result.epoch());
        if (result.status() == PatchedConicPropagator.Status.COMPLETE) {
            if (!reached.isFinite()) throw new ArithmeticException("Nonfinite jump endpoint");
            return new Landing(result.primary(), result.state(), reached, false);
        }
        if (result.status() != PatchedConicPropagator.Status.MINIMUM_RADIUS && result.status() != PatchedConicPropagator.Status.ARRIVAL)
            throw new IllegalArgumentException("Time jump " + result.status() + ": " + result.diagnostic());
        String id = result.events().get(result.events().size() - 1).body();
        var body = fullSystem.body(id);
        double radius = result.status() == PatchedConicPropagator.Status.ARRIVAL ? body.arrivalRadius().orElseThrow() : body.minimumRadius();
        var normal = reached.position().sub(motion.position(id, result.epoch()), new Vector3d());
        if (normal.lengthSquared() == 0) normal.set(1, 0, 0);
        normal.normalize(radius + 1e-5);
        var stop = new StateVector(new Vector3d(normal).add(motion.position(id, to)), motion.velocity(id, to));
        if (!stop.isFinite()) throw new ArithmeticException("Nonfinite contact endpoint");
        var projection = new Vector3d(normal).add(motion.position(id, result.epoch())).sub(reached.position());
        for (var other : fullSystem.bodies()) {
            if (other.id().equals(id)) continue;
            double exclusion = Math.max(other.minimumRadius(), other.arrivalRadius().orElse(0));
            if (exclusion <= 0) continue;
            var separation = motion.position(other.id(), result.epoch()).sub(reached.position(), new Vector3d());
            double length2 = projection.lengthSquared();
            double fraction = length2 == 0 ? 0 : Math.max(0, Math.min(1, separation.dot(projection) / length2));
            if (!(separation.fma(-fraction, projection).length() > exclusion))
                throw new ArithmeticException("Contact projection intersects " + other.id());
            Epoch t = result.epoch();
            for (int i = 0; ; i++) {
                var parked = new Vector3d(normal).add(motion.position(id, t));
                double gap = parked.distance(motion.position(other.id(), t)) - exclusion;
                if (!(gap > 0)) throw new ArithmeticException("Contact parking intersects " + other.id());
                double remaining = to.since(t);
                if (remaining == 0) break;
                double bound = motion.relativeSpeedBound(other.id(), Optional.of(id), t, to);
                if (!(bound >= 0 && Double.isFinite(bound))) throw new ArithmeticException("Uncertified contact parking speed");
                if (gap > bound * Math.abs(remaining)) break;
                var next = t.plus(Math.copySign(gap / (2 * bound), remaining));
                if (i >= 1024 || next.equals(t)) throw new ArithmeticException("Uncertified contact parking interval");
                t = next;
            }
        }
        var primary = fullSystem.primaryAfterRebase(stop.position(), to, motion, result.primary());
        return new Landing(primary, OrbitalFrame.relative(stop, primary, motion, to), stop, true);
    }
}
