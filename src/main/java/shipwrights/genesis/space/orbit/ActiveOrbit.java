package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.Arrays;

public final class ActiveOrbit {
    private static final double RECOVERY_SPEED = 2;
    private static final double CONTACT_ROUNDOFF = 1e-5;
    private static final double REBASE_DISTANCE = 4;
    private static final double TRACKING_RATE = 1.5;
    private static final double MAX_CORRECTION_ACCELERATION = 8;
    private static final int RESIDUAL_WINDOW = 16;
    private static final int PERSISTENCE_BANDS = 4;

    private final String primary;
    private Epoch epoch = Epoch.at(0);
    private StateVector reference;
    private Vector3dc predictedVelocity;
    private final Vector3d velocityTolerance = new Vector3d();
    private final Vector3d residualSum = new Vector3d();
    private final Vector3d residualBand = new Vector3d();
    private final int[] observations = new int[3];
    private boolean recovering;
    private boolean fallback;

    public boolean fallback() { return fallback; }

    public ActiveOrbit(String primary) {
        this.primary = primary;
    }

    public String primary() { return primary; }
    public Epoch epoch() { return epoch; }
    public StateVector reference() { return reference; }

    public void expectVelocity(Vector3dc velocity, Vector3dc tolerance) {
        predictedVelocity = new Vector3d(velocity);
        velocityTolerance.set(tolerance);
    }

    public Vector3dc step(StateVector actual, double mu, double minimumRadius, double cap, double dt, double weight) {
        if (!actual.isFinite() || !(dt > 0 && Double.isFinite(dt)) || !(mu > 0 && Double.isFinite(mu))
                || !(weight >= 0.5 && weight <= 1) || !(minimumRadius >= 0 && Double.isFinite(minimumRadius)) || !(cap >= 0 && Double.isFinite(cap)))
            throw new IllegalArgumentException("Nonfinite orbital parameters or ship state");
        Vector3dc p = actual.position(), v = actual.velocity();
        fallback = false;
        if (reference == null || reference.position().distance(p) > REBASE_DISTANCE
                || externalImpulse(v)) {
            reference = actual;
            clearResiduals();
        } else absorbPersistentForce(actual);
        double radius = p.length();
        if (!Double.isFinite(radius)) throw new IllegalArgumentException("Invalid radius");
        Vector3d next;
        StateVector nextReference = null;
        double gravityRadius = Math.max(minimumRadius, radius);
        Vector3d radial = radius > 0 ? p.div(radius, new Vector3d()) : new Vector3d(1, 0, 0);
        double g = gravityRadius > 0 ? mu / gravityRadius / gravityRadius : 0;
        if (!Double.isFinite(g)) throw new IllegalArgumentException("Nonfinite gravity");
        double inward = Math.max(0, -v.dot(radial));
        double available = (radius - minimumRadius - CONTACT_ROUNDOFF) / dt - (1 - weight) * inward;
        if (radius < minimumRadius || recovering) {
            double outward = v.dot(radial);
            double target = Math.max(0, Math.min(RECOVERY_SPEED,
                    (minimumRadius + CONTACT_ROUNDOFF - radius) / dt - (1 - weight) * outward));
            if (outward > RECOVERY_SPEED) target = outward;
            next = new Vector3d(v).fma(target - outward, radial);
            recovering = target > 0 && target <= RECOVERY_SPEED;
        } else if (available <= inward + (g + MAX_CORRECTION_ACCELERATION) * dt) {
            double inwardAfter = Math.max(0, Math.min(inward, available));
            next = new Vector3d(v).fma(inward - inwardAfter, radial);
        } else if (KeplerPropagator.propagate(mu, reference, dt) instanceof PropagationResult.Success success) {
            nextReference = success.state();
            Vector3d correction = reference.velocity().sub(v, new Vector3d())
                    .fma(Math.min(TRACKING_RATE, 1 / dt), reference.position().sub(p, new Vector3d()));
            double limit = MAX_CORRECTION_ACCELERATION * dt;
            if (correction.length() > limit) correction.normalize(limit);
            next = nextReference.velocity().sub(reference.velocity(), new Vector3d()).add(v).add(correction);
        } else {
            fallback = true;
            next = new Vector3d(v).fma(-g * dt, radial);
        }
        double ceiling = Math.max(cap, v.length());
        if (next.length() > ceiling) {
            next.normalize(ceiling);
            nextReference = null;
        }
        if (!next.isFinite()) throw new IllegalArgumentException("Nonfinite gravity velocity");
        reference = nextReference;
        predictedVelocity = next;
        velocityTolerance.zero();
        epoch = epoch.plus(dt);
        return next.sub(v, new Vector3d());
    }

    private void absorbPersistentForce(StateVector actual) {
        residualSum.add(actual.velocity().sub(predictedVelocity, new Vector3d()));
        residualBand.max(velocityTolerance);
        Vector3d velocity = new Vector3d(reference.velocity());
        boolean absorbed = false;
        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(residualSum.get(axis)) > PERSISTENCE_BANDS * residualBand.get(axis)) {
                velocity.setComponent(axis, velocity.get(axis) + residualSum.get(axis));
                absorbed = true;
            } else if (++observations[axis] < RESIDUAL_WINDOW) continue;
            residualSum.setComponent(axis, 0);
            residualBand.setComponent(axis, 0);
            observations[axis] = 0;
        }
        if (absorbed) reference = new StateVector(actual.position(), velocity);
    }

    private void clearResiduals() {
        Arrays.fill(observations, 0);
        residualSum.zero();
        residualBand.zero();
    }

    private boolean externalImpulse(Vector3dc velocity) {
        for (int i = 0; i < 3; i++) {
            if (Math.abs(velocity.get(i) - predictedVelocity.get(i)) > velocityTolerance.get(i)) return true;
        }
        return false;
    }
}
