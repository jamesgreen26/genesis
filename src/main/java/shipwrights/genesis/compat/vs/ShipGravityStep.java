package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.impl.config.VSCoreConfig;
import shipwrights.genesis.space.orbit.ActiveOrbit;
import shipwrights.genesis.space.orbit.StateVector;

record ShipGravityStep(int substeps, boolean floatVelocity) {
    private static final double PREDICTION_NOISE = 1e-8;
    private static final int KONSTANT_ULPS = 12;

    ShipGravityStep {
        if (substeps < 1) throw new IllegalArgumentException("Invalid VS substep count: " + substeps);
    }

    static ShipGravityStep configured() {
        String backend = "unknown backend";
        try {
            var config = VSCoreConfig.SERVER.getPhysics();
            backend = config.getPhysicsBackend().name();
            return switch (backend) {
                case "KRUNCH_CLASSIC" -> new ShipGravityStep(config.getPhysicsSubSteps(), false);
                case "KRUNCH_KONSTANT" -> new ShipGravityStep((int) config.getClass().getMethod("getKonstantSubSteps").invoke(config), true);
                default -> throw new IllegalArgumentException("Unsupported backend");
            };
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            LogUtils.getLogger().warn("Orbital ship gravity disabled for {}: {}. Restart after changing physics settings.", backend, failure.toString());
            return null;
        }
    }

    Vector3dc apply(ActiveOrbit orbit, PhysShip body, StateVector actual, double mu, double radius, double cap, double dt) {
        var position = body.getKinematics().getPosition();
        double mass = body.getMass();
        double weight = (substeps + 1.0) / (2 * substeps);
        var kick = orbit.step(actual, mu, radius, cap, dt, weight);
        var force = kick.mul(mass / dt, new Vector3d());
        if (!force.isFinite() || !(mass > 0)) throw new IllegalArgumentException("Invalid gravity force");
        var velocity = actual.velocity();
        var after = predict(position, velocity, force, dt, mass);
        double ceiling = Math.max(cap, velocity.length());
        if (after.length() > ceiling) {
            Vector3d safe = new Vector3d();
            double lo = 0, hi = 1;
            for (int i = 0; i < 24; i++) {
                double scale = (lo + hi) * 0.5;
                var candidate = force.mul(scale, new Vector3d());
                if (predict(position, velocity, candidate, dt, mass).length() <= Math.nextDown(ceiling)) {
                    safe.set(candidate);
                    lo = scale;
                } else hi = scale;
            }
            force.set(safe);
            after = predict(position, velocity, force, dt, mass);
        }
        Vector3d tolerance = new Vector3d();
        for (int axis = 0; axis < 3; axis++) {
            double speed = Math.max(Math.abs(velocity.get(axis)), Math.abs(after.get(axis)));
            double scale = Math.max(speed, Math.abs(force.get(axis) * dt / mass / substeps));
            double bound = floatVelocity ? KONSTANT_ULPS * Math.ulp((float) scale) : 0;
            tolerance.setComponent(axis, Math.max(PREDICTION_NOISE, bound));
        }
        orbit.expectVelocity(after, tolerance);
        if (force.lengthSquared() > 0) body.applyWorldForce(force, position);
        return force;
    }
    private Vector3dc predict(Vector3dc position, Vector3dc velocity, Vector3dc force, double dt, double mass) {
        var after = new Vector3d();
        double h = dt / substeps;
        for (int axis = 0; axis < 3; axis++) {
            double p = position.get(axis), v = velocity.get(axis);
            double j = force.get(axis) * dt / mass / substeps;
            for (int i = 0; i < substeps; i++) {
                if (floatVelocity) v = (float) (v + (float) j);
                else {
                    double next = p + (v + j) * h;
                    v = (next - p) / h;
                    p = next;
                }
            }
            after.setComponent(axis, v);
        }
        return after;
    }
}
