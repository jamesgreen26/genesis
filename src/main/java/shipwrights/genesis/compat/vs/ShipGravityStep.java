package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.impl.config.VSCoreConfig;
import shipwrights.genesis.space.orbit.ActiveOrbit;
import shipwrights.genesis.space.orbit.CelestialMotion;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.OrbitalSystem;
import shipwrights.genesis.space.orbit.StateVector;
import shipwrights.genesis.space.orbit.SurfaceVelocity.Plane;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.BiPredicate;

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

    Vector3dc applyPatched(ActiveOrbit orbit, PhysShip body, StateVector actual, OrbitalSystem system, CelestialMotion motion,
                      Epoch epoch, double cap, double dt) {
        return applyPatched(orbit,body,actual,system,motion,epoch,cap,dt,List.of());
    }

    Vector3dc applyPatched(ActiveOrbit orbit, PhysShip body, StateVector actual, OrbitalSystem system, CelestialMotion motion,
                           Epoch epoch, double cap, double dt, List<Plane> barriers) {
        double weight = (substeps + 1.0) / (2 * substeps);
        var kick = orbit.stepPatched(actual, system, motion, epoch, cap, dt, weight, barriers);
        return applyKick(orbit, body, actual, kick, cap, dt,!barriers.isEmpty());
    }

    void surface(PhysShip body, double dt, double cap, List<Plane> planes) {
        var k = body.getKinematics();
        var orbit = new ActiveOrbit(null);
        var actual = new StateVector(k.getPosition(), k.getVelocity());
        applyKick(orbit,body,actual,orbit.constrainOnly(actual.velocity(),planes,cap),cap,dt,true);
    }

    private Vector3dc applyKick(ActiveOrbit orbit, PhysShip body, StateVector actual, Vector3dc kick, double cap, double dt, boolean strictCap) {
        var position = body.getKinematics().getPosition();
        double mass = body.getMass();
        var force = kick.mul(mass / dt, new Vector3d());
        if (!force.isFinite() || !(mass > 0)) throw new IllegalArgumentException("Invalid gravity force");
        var velocity = actual.velocity();
        var after = predict(position, velocity, force, dt, mass);
        double ceiling = Math.max(cap, velocity.length());
        if (!orbit.safeVelocity(after) || after.length() > ceiling) {
            var desired = velocity.add(kick, new Vector3d());
            double nativeCeiling = orbit.safetyOverride() ? Math.max(ceiling, desired.length()) : ceiling;
            var repaired = nativeCommand(position, velocity, desired, mass, dt, nativeCeiling,
                    (candidate, tickQuantum) -> (!strictCap || candidate.length() <= ceiling) && orbit.safeNativeVelocity(candidate, tickQuantum.div(substeps, new Vector3d())), orbit);
            force.set(repaired.force);
            after = repaired.velocity;
            if (repaired.quantizedOverride) orbit.noteNativeCapOverride();
        }
        Vector3d tolerance = new Vector3d();
        for (int axis = 0; axis < 3; axis++) {
            double speed = Math.max(Math.abs(velocity.get(axis)), Math.abs(after.get(axis)));
            double scale = Math.max(speed, Math.abs(force.get(axis) * dt / mass / substeps));
            double bound = floatVelocity ? KONSTANT_ULPS * Math.ulp((float) scale) : 0;
            tolerance.setComponent(axis, PREDICTION_NOISE + bound);
        }
        orbit.expectVelocity(after, tolerance);
        if (force.lengthSquared() > 0) body.applyWorldForce(force, position);
        return force;
    }

    record Command(Vector3dc force, Vector3dc velocity, boolean quantizedOverride) {}
    private record Axis(double force, double velocity) {}

    Command nativeCommand(Vector3dc p, Vector3dc v, Vector3dc desired, double mass, double dt, double ceiling,
                          BiPredicate<Vector3dc, Vector3dc> safe) {
        return nativeCommand(p, v, desired, mass, dt, ceiling, safe, null);
    }

    private Command nativeCommand(Vector3dc p, Vector3dc v, Vector3dc desired, double mass, double dt, double ceiling,
                                  BiPredicate<Vector3dc, Vector3dc> safe, ActiveOrbit orbit) {
        double h = dt / substeps;
        Vector3d quantum = new Vector3d();

        for (int i = 0; i < 3; i++) {
            double pos = p.get(i), pre = v.get(i), target = desired.get(i);
            double q = Math.ulp(Math.abs(pos) + dt * Math.max(Math.abs(pre), Math.abs(target))) / h;
            if (floatVelocity) q += Math.ulp((float) Math.max(Math.abs(pre), Math.abs(target)));
            q *= substeps;
            quantum.setComponent(i, q);
        }
        Command best = searchAxes(p, v, desired, desired, mass, dt, ceiling, quantum, safe);
        if ((best == null || best.quantizedOverride) && orbit != null) {
            var interior = orbit.nativeInterior(desired, ceiling, quantum.div(substeps, new Vector3d()));
            var alternate = interior == null ? null : searchAxes(p, v, desired, interior, mass, dt, ceiling, quantum, safe);
            if (alternate != null && (best == null || alternate.velocity.length() < best.velocity.length())) best = alternate;
        }
        if (orbit != null && (best == null || best.quantizedOverride)) {
            var solution = searchBoxes(orbit, p, v, desired, mass, dt, ceiling, quantum, safe);
            if (solution != null) best = solution;
            else if (best == null) best = searchBoxes(orbit, p, v, desired, mass, dt, ceiling + quantum.length(), quantum, safe);
        }
        if (best == null || best.velocity.length() > ceiling + quantum.length() + 16 * Math.ulp(ceiling))
            throw new IllegalArgumentException("No surface-safe native velocity within one cap quantum");
        return new Command(best.force, best.velocity, best.velocity.length() > ceiling);
    }

    private record Box(Vector3d lo, Vector3d hi, Vector3dc projection, double cost) {}

    private Command searchBoxes(ActiveOrbit orbit, Vector3dc p, Vector3dc v, Vector3dc desired, double mass, double dt,
                                double ceiling, Vector3dc q, BiPredicate<Vector3dc, Vector3dc> safe) {
        var queue = new PriorityQueue<Box>(Comparator.comparingDouble(Box::cost));
        Vector3d low = new Vector3d(-ceiling), high = new Vector3d(ceiling);
        var root = orbit.nativeBox(desired, ceiling, q.div(substeps, new Vector3d()), low, high);
        if (root == null) return null;
        queue.add(new Box(low, high, root, root.distanceSquared(desired)));
        Command incumbent = null;
        double bestCost = Double.POSITIVE_INFINITY;
        for (int count = 0; count < 256 && !queue.isEmpty(); count++) {
            var box = queue.remove();
            if (box.cost >= bestCost) break;
            var found = searchAxes(p, v, desired, box.projection, mass, dt, ceiling, q, safe);
            if (found != null && !found.quantizedOverride && found.velocity.distanceSquared(desired) < bestCost) {
                incumbent = found;
                bestCost = found.velocity.distanceSquared(desired);
            }
            var force = box.projection.sub(v, new Vector3d()).mul(mass / dt);
            var prediction = predict(p, v, force, dt, mass);
            var error = prediction.sub(box.projection, new Vector3d());
            int axis = error.maxComponent();
            if (error.get(axis) == 0) continue;
            double x = box.projection.get(axis), pre = v.get(axis), pos = p.get(axis);
            double f = force.get(axis), width = Math.max(q.get(axis) * mass / dt, 4 * Math.ulp(f));
            double loForce = f, hiForce = f;
            for (int i = 0; i < 24 && predictAxis(pos, pre, loForce, mass, dt) >= x; i++) { loForce -= width; width *= 2; }
            for (int i = 0; i < 24 && predictAxis(pos, pre, hiForce, mass, dt) <= x; i++) { hiForce += width; width *= 2; }
            for (int i = 0; i < 64; i++) {
                double mid = loForce + (hiForce - loForce) * 0.5;
                if (mid == loForce || mid == hiForce) break;
                if (predictAxis(pos, pre, mid, mass, dt) < x) loForce = mid; else hiForce = mid;
            }
            for (int side : new int[]{-1, 1}) {
                var lo = new Vector3d(box.lo);
                var hi = new Vector3d(box.hi);
                if (side < 0) hi.setComponent(axis, Math.min(hi.get(axis), predictAxis(pos, pre, loForce, mass, dt)));
                else lo.setComponent(axis, Math.max(lo.get(axis), predictAxis(pos, pre, hiForce, mass, dt)));
                if (lo.get(axis) > hi.get(axis) || lo.equals(box.lo) && hi.equals(box.hi)) continue;
                var projection = orbit.nativeBox(desired, ceiling, q.div(substeps, new Vector3d()), lo, hi);
                if (projection != null && projection.distanceSquared(desired) < bestCost)
                    queue.add(new Box(lo, hi, projection, projection.distanceSquared(desired)));
            }
        }
        return incumbent;
    }

    private Command searchAxes(Vector3dc p, Vector3dc v, Vector3dc desired, Vector3dc centre, double mass, double dt,
                               double ceiling, Vector3dc quantum, BiPredicate<Vector3dc, Vector3dc> safe) {
        List<List<Axis>> choices = new ArrayList<>(3);
        for (int i = 0; i < 3; i++) {
            double pos = p.get(i), pre = v.get(i), target = centre.get(i), q = quantum.get(i);
            var axes = new ArrayList<Axis>();
            choices.add(axes);
            double force = (target - pre) * mass / dt;
            Axis seed = new Axis(force, predictAxis(pos, pre, force, mass, dt));
            axes.add(seed);
            for (int sign : new int[]{-1, 1}) {
                Axis previous = seed;
                for (int j = 0; j < 5; j++) {
                    double near = previous.force, width = Math.max(q * mass / dt, 4 * Math.ulp(near));
                    double far = near + sign * width;
                    for (int k = 0; k < 16 && predictAxis(pos, pre, far, mass, dt) == previous.velocity; k++) {
                        width *= 2;
                        far = near + sign * width;
                    }
                    if (!Double.isFinite(far) || predictAxis(pos, pre, far, mass, dt) == previous.velocity) break;
                    for (int k = 0; k < 40; k++) {
                        double mid = near + (far - near) * 0.5;
                        if (mid == near || mid == far) break;
                        if (predictAxis(pos, pre, mid, mass, dt) == previous.velocity) near = mid; else far = mid;
                    }
                    previous = new Axis(far, predictAxis(pos, pre, far, mass, dt));
                    axes.add(previous);
                }
            }
            axes.add(new Axis(0, predictAxis(pos, pre, 0, mass, dt)));
        }
        Command best = null;
        double cost = Double.POSITIVE_INFINITY, excess = Double.POSITIVE_INFINITY;
        for (Axis x : choices.get(0)) for (Axis y : choices.get(1)) for (Axis z : choices.get(2)) {
            var candidate = new Vector3d(x.velocity, y.velocity, z.velocity);
            if (!safe.test(candidate, quantum)) continue;
            double over = Math.max(0, candidate.length() - ceiling), d = candidate.distanceSquared(desired);
            if (over > excess || over == excess && d >= cost) continue;
            excess = over;
            cost = d;
            best = new Command(new Vector3d(x.force, y.force, z.force), candidate, over > 0);
        }
        return best;
    }

    private double predictAxis(double p, double v, double force, double mass, double dt) {
        double h = dt / substeps, j = force * dt / mass / substeps;
        for (int i = 0; i < substeps; i++) {
            double kicked = floatVelocity ? (float) (v + (float) j) : v + j;
            double next = p + kicked * h;
            double reconstructed = (next - p) / h;
            v = floatVelocity ? (float) reconstructed : reconstructed;
            p = next;
        }
        return v;
    }

    Vector3dc predict(Vector3dc position, Vector3dc velocity, Vector3dc force, double dt, double mass) {
        var after = new Vector3d();
        for (int axis = 0; axis < 3; axis++) after.setComponent(axis,
                predictAxis(position.get(axis), velocity.get(axis), force.get(axis), mass, dt));
        return after;
    }
}
