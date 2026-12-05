package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import shipwrights.genesis.space.orbit.SurfaceVelocity.Plane;
import java.util.Optional;

public final class ActiveOrbit {
    private static final double RECOVERY_SPEED = 2;
    private static final double CONTACT_ROUNDOFF = 1e-5;
    private static final double REBASE_DISTANCE = 4;
    private static final double TRACKING_RATE = 1.5;
    private static final double MAX_CORRECTION_ACCELERATION = 8;
    private static final int RESIDUAL_WINDOW = 16;
    private static final int PERSISTENCE_BANDS = 4;

    private String primary;
    private StateVector globalReference, previousFrame;
    private Vector3dc previousPosition;
    private boolean initialized;
    private boolean rebased;

    private final Vector3d discrepancy = new Vector3d();
    public Vector3dc discrepancy() { return new Vector3d(discrepancy); }

    public boolean rebased() { return rebased; }
    private String recoveringBody;
    private boolean safetyOverride;
    public boolean safetyOverride() { return safetyOverride; }
    public void noteNativeCapOverride() { safetyOverride = true; }

    public void resume(OrbitJump.Landing landing, Epoch time) {
        primary = landing.primary().orElse(null);
        reference = landing.relative();
        globalReference = landing.global();
        initialized = true;
        previousFrame = null;
        previousPosition = null;
        predictedVelocity = globalReference.velocity();
        epoch = time;
        clearResiduals();
    }

    private List<Plane> surfaces = List.of();
    public boolean safeVelocity(Vector3dc v) { return SurfaceVelocity.safe(v, surfaces); }
    public boolean safeNativeVelocity(Vector3dc v, Vector3dc quantum) {
        if (!v.isFinite() || !quantum.isFinite()) return false;
        for (Plane plane : surfaces) {
            var n = plane.normal();
            double margin = plane.recoveryLimit() ? Math.abs(n.x()) * quantum.x() + Math.abs(n.y()) * quantum.y() + Math.abs(n.z()) * quantum.z() : 0;
            if (v.dot(n) < plane.minimum() - margin - 16 * Math.ulp(Math.max(1, Math.abs(plane.minimum())))) return false;
        }
        return true;
    }
    public Vector3dc nativeBox(Vector3dc desired, double cap, Vector3dc quantum, Vector3dc lo, Vector3dc hi) {
        List<Plane> planes = new ArrayList<>(surfaces.size() + 6);
        for (Plane plane : surfaces) {
            var n = plane.normal();
            double relax = plane.recoveryLimit() ? Math.abs(n.x()) * quantum.x() + Math.abs(n.y()) * quantum.y() + Math.abs(n.z()) * quantum.z() : 0;
            planes.add(new Plane(n, plane.minimum() - relax));
        }
        for (int axis = 0; axis < 3; axis++) {
            var direction = new Vector3d().setComponent(axis, 1);
            if (Double.isFinite(lo.get(axis))) planes.add(new Plane(direction, lo.get(axis)));
            if (Double.isFinite(hi.get(axis))) planes.add(new Plane(direction.negate(new Vector3d()), -hi.get(axis)));
        }
        return SurfaceVelocity.bounded(desired, planes, cap);
    }

    public Vector3dc nativeInterior(Vector3dc desired, double cap, Vector3dc quantum) {
        List<Plane> inward = new ArrayList<>(surfaces.size());
        for (Plane plane : surfaces) {
            var n = plane.normal();
            double radius = 0.5 * (Math.abs(n.x()) * quantum.x() + Math.abs(n.y()) * quantum.y() + Math.abs(n.z()) * quantum.z());
            inward.add(new Plane(n, plane.minimum() + (plane.recoveryLimit() ? -radius : radius)));
        }
        return SurfaceVelocity.bounded(desired, inward, Math.max(0, cap - quantum.length() / 2));
    }
    private Epoch epoch = Epoch.at(0);
    private StateVector reference;
    private Vector3dc predictedVelocity;
    private final Vector3d velocityTolerance = new Vector3d();
    private final Vector3d residualSum = new Vector3d();
    private final Vector3d residualBand = new Vector3d();
    private final int[] observations = new int[3];
    private boolean recovering;
    private boolean fallback;

    public StateVector globalReference() { return globalReference; }

    private long navigationRevision;
    public NavigationSeed navigationSeed(long ship, long sequence, OrbitalClock.Step clock, boolean cycling) {
        if (reference == null || safetyOverride || clock.rate() != (cycling ? 1 : 0)) return null;
        return new NavigationSeed(ship, sequence, navigationRevision, clock.end(), cycling, Optional.ofNullable(primary), reference);
    }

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

    public Vector3dc stepPatched(StateVector actual, OrbitalSystem system, CelestialMotion motion, Epoch start,
                                 double cap, double dt, double weight) {
        return stepPatched(actual,system,motion,start,cap,dt,weight,List.of());
    }

    public Vector3dc stepPatched(StateVector actual, OrbitalSystem system, CelestialMotion motion, Epoch start,
                                double cap, double dt, double weight, List<Plane> barriers) {
        if (!actual.isFinite() || !(dt > 0 && Double.isFinite(dt))) throw new IllegalArgumentException("Invalid physics step");
        if (!actual.position().isFinite() || !actual.velocity().isFinite() || !Double.isFinite(cap) || cap < 0
                || !Double.isFinite(dt) || dt <= 0 || !(weight >= 0.5 && weight <= 1)) throw new IllegalArgumentException("Invalid active physics state");
        Epoch end = start.plus(dt);
        Optional<String> frame = Optional.ofNullable(primary);
        StateVector localReference = reference;
        rebased = false;
        if (predictedVelocity != null) actual.velocity().sub(predictedVelocity, discrepancy);
        boolean held = actual.velocity().lengthSquared() > 0 && actual.position().equals(previousPosition);
        previousPosition = actual.position();
        if (held || !initialized || globalReference == null || globalReference.position().distance(actual.position()) > REBASE_DISTANCE) {
            rebased = true;
            frame = system.primaryAfterRebase(actual.position(), start, motion, frame);
            reference = actual;
            clearResiduals();
        } else {
            reference = globalReference;
            if (externalImpulse(actual.velocity())) {
                rebased = true;
                reference = actual;
                clearResiduals();
            } else absorbPersistentForce(actual);
        }
        StateVector globalStart = reference;
        StateVector currentFrame = OrbitalFrame.origin(frame, motion, start);
        StateVector relative = !rebased && globalStart == globalReference && currentFrame.equals(previousFrame) ? localReference
                : OrbitalFrame.relative(globalStart, frame, motion, start);
        var arc = PatchedConicPropagator.advance(system, motion, frame, relative, start, end, 1024);
        if (arc.status() != PatchedConicPropagator.Status.COMPLETE && arc.status() != PatchedConicPropagator.Status.MINIMUM_RADIUS)
            throw new IllegalArgumentException("Orbital advance " + arc.status() + ": " + arc.diagnostic());
        StateVector nominal = OrbitalFrame.global(arc.state(), arc.primary(), motion, arc.epoch());
        Vector3d correction = globalStart.velocity().sub(actual.velocity(), new Vector3d()).fma(Math.min(TRACKING_RATE, 1 / dt),
                globalStart.position().sub(actual.position(), new Vector3d()));
        if (correction.length() > MAX_CORRECTION_ACCELERATION * dt) correction.normalize(MAX_CORRECTION_ACCELERATION * dt);
        Vector3d next = new Vector3d(actual.velocity());
        if (frame.isPresent() || arc.primary().isPresent() || !arc.events().isEmpty())
            next.add(nominal.velocity()).sub(globalStart.velocity()).add(correction);
        boolean constrained = false;
        safetyOverride = false;
        double ceiling = Math.max(cap, actual.velocity().length());
        var desired = new Vector3d(next);
        List<Plane> planes = new ArrayList<>(barriers);
        Set<String> included = new HashSet<>();
        String recovery = null;
        int steps = weight > 0.5 ? (int) Math.round(1 / (2 * weight - 1)) : 1;
        double reachSpeed = Math.max(actual.velocity().length(), Math.min(ceiling, desired.length()));
        for (int pass = 0; ; pass++) {
            if (pass > system.bodies().size() + 1) throw new IllegalArgumentException("Surface reach did not converge");
            for (var body : system.bodies()) {
                if (!(body.minimumRadius() > 0) || included.contains(body.id())) continue;
                Vector3dc centre = motion.position(body.id(), start);
                Vector3d r = actual.position().sub(centre, new Vector3d());
                double radius = r.length();
                double gap = radius - body.minimumRadius();
                double bound = motion.relativeSpeedBound(body.id(), Optional.empty(), start, end);
                if (gap > (reachSpeed + bound) * (2 * dt) + CONTACT_ROUNDOFF && !body.id().equals(recoveringBody)) continue;
                included.add(body.id());
                Vector3d normal = radius > 0 ? r.div(radius) : new Vector3d(1, 0, 0);
                double v0 = normal.dot(actual.velocity());
                double centreV = normal.dot(motion.velocity(body.id(), end));
                double travel = normal.dot(motion.position(body.id(), end).sub(centre, new Vector3d()));
                if (!Double.isFinite(radius) || !(bound >= 0) || !Double.isFinite(travel) || !Double.isFinite(centreV))
                    throw new IllegalArgumentException("Invalid motion for " + body.id());
                double available = (gap - CONTACT_ROUNDOFF - travel) / dt + (1 - weight) * v0 + weight * centreV;
                double limit = centreV - Math.max(0, available);
                if (gap < 0 || body.id().equals(recoveringBody)) {
                    double current = v0 - normal.dot(motion.velocity(body.id(), start));
                    double target = gap > CONTACT_ROUNDOFF && body.id().equals(recoveringBody)
                            ? Math.max(-RECOVERY_SPEED, -Math.max(0, available))
                            : Math.max(0, Math.min(RECOVERY_SPEED, -available));
                    desired.fma(centreV + target - normal.dot(desired), normal);
                    limit = gap < 0 ? centreV : Math.min(limit, centreV + target);
                    if (Math.abs(target) > 1e-8) recovery = body.id();
                    constrained = true;
                }
                for (int i = 1; i <= steps; i++) {
                    double t = dt * i / steps;
                    double w = weight == 0.5 ? weight : (i + 1.0) / (2 * steps);
                    double displacement = normal.dot(motion.position(body.id(), start.plus(t)).sub(centre, new Vector3d()));
                    double barrier = -Math.max(gap - CONTACT_ROUNDOFF * 0.5, 0);
                    limit = Math.max(limit, ((displacement + barrier) / t - (1 - w) * v0) / w);
                }
                double current = v0 - normal.dot(motion.velocity(body.id(), start));
                double outwardLimit = centreV + Math.max(RECOVERY_SPEED, current);
                if (limit > outwardLimit) {
                    limit = centreV;
                    outwardLimit = centreV + Math.max(0, current);
                    recovery = body.id();
                } else if (limit > centreV + 1e-8 && current < 0) recovery = body.id();
                planes.add(new Plane(normal.negate(new Vector3d()), -outwardLimit, true));
                planes.add(new Plane(normal, limit));
            }
            next = barriers.isEmpty() ? SurfaceVelocity.closest(desired,planes,ceiling) : SurfaceVelocity.bounded(desired,planes,ceiling);
            if (next == null) {
                next = strictRecovery(desired,actual.velocity(),planes,ceiling);
            }
            if (next.length() <= reachSpeed + 1e-9) break;
            reachSpeed = next.length();
        }
        constrained |= next.distanceSquared(desired) > 0;
        recoveringBody = recovery;
        surfaces = List.copyOf(planes);
        safetyOverride = next.length() > ceiling + 1e-9;
        if (!next.isFinite()) throw new IllegalArgumentException("Nonfinite frame force");
        previousFrame = OrbitalFrame.origin(arc.primary(), motion, end);
        if (rebased || !arc.primary().equals(frame) || constrained) navigationRevision++;
        primary = arc.primary().orElse(null);
        epoch = end;
        initialized = true;
        globalReference = constrained || arc.status() != PatchedConicPropagator.Status.COMPLETE ? null : nominal;
        reference = globalReference == null ? null : arc.state();
        predictedVelocity = next;
        velocityTolerance.zero();
        return next.sub(actual.velocity(), new Vector3d());
    }

    private static Vector3d strictRecovery(Vector3dc desired, Vector3dc actual, List<Plane> planes, double ceiling) {
        for (int i=0;i<planes.size();i++) {
            var p = planes.get(i);
            planes.set(i,new Plane(p.normal(),Math.min(p.minimum(),actual.dot(p.normal())),p.recoveryLimit()));
        }
        var result = SurfaceVelocity.bounded(desired,planes,ceiling);
        return result == null ? new Vector3d(actual) : result;
    }

    public Vector3dc constrainOnly(Vector3dc velocity, List<Plane> barriers, double cap) {
        surfaces = List.copyOf(barriers);
        var ceiling = Math.max(velocity.length(),cap);
        var next = SurfaceVelocity.bounded(velocity,surfaces,ceiling);
        if (next == null) {
            var relaxed = new ArrayList<>(surfaces);
            next = strictRecovery(velocity,velocity,relaxed,ceiling);
            surfaces = List.copyOf(relaxed);
        }
        safetyOverride = next.length() > ceiling;
        return next.sub(velocity);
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
        if (absorbed) {
            navigationRevision++;
            reference = new StateVector(actual.position(), velocity);
        }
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
