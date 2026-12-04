package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;

import java.util.Optional;

public final class OrbitalFrame {
    private static final StateVector ZERO = new StateVector(new Vector3d(), new Vector3d());
    private OrbitalFrame() {}

    public static StateVector origin(Optional<String> primary, CelestialMotion motion, Epoch t) {
        return primary.map(id -> new StateVector(motion.position(id, t), motion.velocity(id, t))).orElse(ZERO);
    }

    public static StateVector global(StateVector state, Optional<String> primary, CelestialMotion motion, Epoch epoch) {
        return translate(state, primary, motion, epoch, 1);
    }

    public static StateVector relative(StateVector state, Optional<String> primary, CelestialMotion motion, Epoch epoch) {
        return translate(state, primary, motion, epoch, -1);
    }

    private static StateVector translate(StateVector state, Optional<String> primary, CelestialMotion motion, Epoch t, int sign) {
        if (primary.isEmpty()) return state;
        String id = primary.get();
        return new StateVector(new Vector3d(state.position()).fma(sign, motion.position(id, t)),
                new Vector3d(state.velocity()).fma(sign, motion.velocity(id, t)));
    }
}
