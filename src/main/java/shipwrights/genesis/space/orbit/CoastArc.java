package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;

import java.util.Optional;

public record CoastArc(Epoch epoch, Optional<String> primary, StateVector relative, String contact) {
    public CoastArc {
        if (!relative.isFinite())
            throw new IllegalArgumentException("Invalid coast state");
    }

    public CoastArc advance(OrbitalSystem system, CelestialMotion motion, Epoch target, double hullRadius) {
        if (contact != null || target.equals(epoch))
            return this;
        var result = PatchedConicPropagator.advance(system, motion, primary, relative, epoch, target, 2048);
        return switch (result.status()) {
            case COMPLETE -> new CoastArc(target, result.primary(), result.state(), null);
            case MINIMUM_RADIUS, ARRIVAL -> {
                String id = result.events().get(result.events().size() - 1).body();
                var body = system.body(id);
                Epoch at = result.epoch();
                var global = OrbitalFrame.global(result.state(), result.primary(), motion, at);
                var radial = global.position().sub(motion.position(id, at), new Vector3d());
                if (radial.lengthSquared() == 0)
                    radial.set(1, 0, 0);
                radial.normalize(Math.max(body.minimumRadius(), body.arrivalRadius().orElse(0)) + hullRadius + 1e-4);
                yield new CoastArc(at, Optional.of(id), new StateVector(radial, new Vector3d()), id);
            }
            case DEFERRED, FAILURE ->
                throw new IllegalStateException("Coast search " + result.status() + ": " + result.diagnostic());
        };
    }

    public StateVector global(CelestialMotion motion, Epoch target) {
        return OrbitalFrame.global(relative, primary, motion, contact == null ? epoch : target);
    }
}
