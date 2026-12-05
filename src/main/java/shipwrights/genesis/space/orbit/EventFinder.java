package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;
import shipwrights.genesis.space.orbit.OrbitalSystem.Body;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/// Contacts are ordered in the direction of travel, including backward in time.
public final class EventFinder {
    private static final double LOCAL_WINDOW = 4096;
    private static final double TIME_TOLERANCE = 1e-7;
    private static final Comparator<Boundary> ORDER = Comparator
            .comparingInt((Boundary b) -> b.kind == Kind.MINIMUM_RADIUS ? 0 : b.kind == Kind.ARRIVAL ? 1 : 2)
            .thenComparing(Comparator.comparingInt((Boundary b) -> b.body.depth()).reversed())
            .thenComparingDouble(b -> b.body.soi()).thenComparing(b -> b.body.id());

    private EventFinder() {}

    public enum Kind { ENTRY, EXIT, MINIMUM_RADIUS, ARRIVAL }

    public record Event(Kind kind, String body, Epoch epoch, StateVector state) {
        public double time() { return epoch.approximate(); }
    }

    /// States are relative to the original primary.
    public sealed interface Result permits Found, Clear, Deferred, Failure {}

    public record Found(Event event) implements Result {}

    public record Clear(Epoch epoch, StateVector state) implements Result {
        public double time() { return epoch.approximate(); }
    }

    public record Deferred(Epoch epoch, StateVector state) implements Result {
        public double time() { return epoch.approximate(); }
    }

    public record Failure(Epoch epoch, StateVector state, String diagnostic) implements Result {
        public double time() { return epoch.approximate(); }
    }

    /// An empty primary denotes inertial motion.
    public static Result next(OrbitalSystem system, CelestialMotion motion, Optional<String> primary,
                              StateVector state, double t0, double t1, int budget) {
        if (!Double.isFinite(t0) || !Double.isFinite(t1)) return new Failure(Epoch.at(0), state, "Nonfinite epoch");
        return next(system, motion, primary, state, Epoch.at(t0), Epoch.at(t1), budget);
    }

    public static Result next(OrbitalSystem system, CelestialMotion motion, Optional<String> primary,
                              StateVector state, Epoch t0, Epoch t1, int budget) {
        return next(system, motion, primary, state, t0, t1, new Budget(budget));
    }

    static final class Budget {
        private int remaining;

        private final BooleanSupplier cancelled;

        Budget(int remaining) { this(remaining, null); }
        Budget(int remaining, BooleanSupplier cancelled) {
            this.remaining = remaining;
            this.cancelled = cancelled;
        }

        boolean take() {
            if (remaining <= 0 || cancelled != null && cancelled.getAsBoolean()) return false;
            remaining--;
            return true;
        }
    }

    static Result next(OrbitalSystem system, CelestialMotion motion, Optional<String> primary,
                       StateVector state, Epoch t0, Epoch t1, Budget budget) {
        Body owner = primary.map(system::body).orElse(null);
        if (!Double.isFinite(t1.since(t0)) || !state.isFinite() || primary.isPresent() && (owner == null || !owner.isPrimary())) {
            return new Failure(t0, state, "Invalid state, interval or primary");
        }
        List<Boundary> surfaces = boundaries(system, owner);
        Epoch time = t0;
        StateVector at = state;
        if (!budget.take()) return new Deferred(t0, state);
        double sign = t1.compareTo(t0) >= 0 ? 1 : -1;
        double mu = owner == null ? 0 : owner.mu();
        try {
            Sample initial = evaluate(surfaces, 0, motion, primary, time, time, sign, at);
            if (initial.contact != null) return found(initial);
            if (owner != null) excludeUnreachable(surfaces, owner, state);
            Epoch anchor = t0;
            Trajectory arc = new Trajectory(mu, at);
            while (true) {
                double remaining = Math.abs(t1.since(time));
                Epoch horizon = !surfaces.isEmpty() && remaining > LOCAL_WINDOW ? time.plus(sign * LOCAL_WINDOW) : t1;
                if (!time.equals(t1) && horizon.equals(time)) return new Failure(time, at, "NUMERIC_RANGE: rebase search window");
                Sample lo = evaluate(surfaces, mu, motion, primary, time, horizon, sign, at);
                if (lo.contact != null) return found(lo);
                if (time.equals(t1)) return new Clear(t1, at);
                double dt = Math.min(lo.step, remaining) * sign;
                Epoch next = lo.step >= remaining ? t1 : time.plus(dt);
                if (sign * next.compareTo(t1) > 0) next = t1;
                if (Math.abs(time.since(anchor)) >= LOCAL_WINDOW || Math.abs(dt) >= LOCAL_WINDOW) {
                    arc = new Trajectory(mu, at);
                    anchor = time;
                }
                if (next.equals(t1) && !time.equals(anchor) && next.since(anchor) == time.since(anchor)) {
                    arc = new Trajectory(mu, at);
                    anchor = time;
                }
                boolean probe = next.since(anchor) == time.since(anchor);
                if (probe) {
                    next = time.plus(sign * Math.min(TIME_TOLERANCE / 2, remaining));
                    if (sign * next.compareTo(t1) > 0) next = t1;
                    if (next.equals(time) || Math.abs(next.since(time)) > TIME_TOLERANCE) {
                        return new Failure(time, at, "NUMERIC_RANGE: cannot resolve a local time step");
                    }
                }
                Sample hi = evaluate(surfaces, mu, motion, primary, next, next, sign, arc.at(next.since(anchor)));
                if (hi.contact != null) {
                    for (int i = 0; Math.abs(hi.time.since(lo.time)) > TIME_TOLERANCE; i++) {
                        Epoch mid = lo.time.plus(hi.time.since(lo.time) / 2);
                        if (mid.equals(lo.time) || mid.equals(hi.time)) {
                            return new Failure(lo.time, lo.state, "NUMERIC_RANGE: cannot bisect contact");
                        }
                        if (i > 0 && i % 48 == 0 && !budget.take()) return new Deferred(lo.time, lo.state);
                        Sample trial = evaluate(surfaces, mu, motion, primary, mid, mid, sign, arc.at(mid.since(anchor)));
                        if (trial.contact == null) lo = trial;
                        else hi = trial;
                    }
                    return found(hi);
                }
                if (probe) return new Failure(time, at, "Cannot certify a contact or a clear step at this boundary with the supplied bounds");
                time = next;
                at = hi.state;
                if (time.equals(t1)) return new Clear(t1, at);
                if (!budget.take()) return new Deferred(time, at);
            }
        } catch (ArithmeticException failure) {
            return new Failure(time, at, failure.getMessage());
        }
    }

    private static void excludeUnreachable(List<Boundary> surfaces, Body owner, StateVector state) {
        OrbitalElements elements;
        try {
            elements = OrbitalElements.of(owner.mu(), state);
        } catch (IllegalArgumentException unavailable) {
            return;
        }
        double conditioning = Math.max(1, Math.abs(elements.semiMajorAxis()) / StateVector.length(state.position()));
        surfaces.removeIf(boundary -> boundary.conditions.stream().anyMatch(group -> group.stream()
                .allMatch(shell -> unreachable(shell, owner, elements, conditioning))));
    }

    private static boolean unreachable(Shell shell, Body owner, OrbitalElements elements, double conditioning) {
        if (!owner.equals(shell.body) || shell.trackedBody != null) return false;
        double guard = Math.max(1e-8, 256 * conditioning * Math.ulp(shell.radius));
        if (shell.kind == Kind.EXIT) return elements.apoapsis().orElse(Double.POSITIVE_INFINITY) < shell.radius - guard;
        return elements.periapsis() > shell.radius + 2 * guard;
    }

    private static Found found(Sample sample) {
        return new Found(new Event(sample.contact.kind, sample.contact.body.id(), sample.time, sample.state));
    }

    private record Shell(Kind kind, Body body, double radius, String trackedBody, boolean retained) {
        Shell(Kind kind, Body body, double radius, String trackedBody) { this(kind, body, radius, trackedBody, false); }
        Shell(Kind kind, Body body, double radius) { this(kind, body, radius, null); }
    }

    private record Boundary(Kind kind, Body body, List<List<Shell>> conditions) {}
    private record Sample(Epoch time, StateVector state, double step, Boundary contact) {}

    private static List<Boundary> boundaries(OrbitalSystem system, Body owner) {
        List<Boundary> surfaces = new ArrayList<>();
        Optional<String> previous = Optional.ofNullable(owner).map(Body::id);
        for (Body body : system.bodies()) {
            boolean current = body.equals(owner);
            boolean preferred = owner == null || body.depth() > owner.depth() || body.depth() == owner.depth()
                    && (body.soi() < owner.soi() || body.soi() == owner.soi() && body.id().compareTo(owner.id()) < 0);
            if (body.minimumRadius() > 0 && Double.isFinite(body.minimumRadius())) {
                surfaces.add(single(Kind.MINIMUM_RADIUS, body, body, body.minimumRadius()));
            }
            if (body.arrivalRadius().isPresent()) surfaces.add(single(Kind.ARRIVAL, body, body, body.arrivalRadius().getAsDouble()));
            if (current) {
                for (Body gate : lineage(system, body)) {
                    if (Double.isFinite(gate.soi())) surfaces.add(single(Kind.EXIT, body, gate, system.gateRadius(gate, previous)));
                }
                String unknown = unknownAncestor(system, body);
                if (unknown != null) {
                    List<List<Shell>> gates = system.roots().stream().map(r -> List.of(new Shell(Kind.EXIT, r, r.soi()),
                            new Shell(Kind.EXIT, r, r.soi(), unknown))).toList();
                    surfaces.add(new Boundary(Kind.EXIT, body, gates));
                }
            } else if (preferred && body.isPrimary()) {
                addEntry(system, surfaces, body, previous);
            }
        }
        surfaces.sort(ORDER);
        return surfaces;
    }

    private static Boundary single(Kind kind, Body body, Body gate, double radius) {
        return new Boundary(kind, body, List.of(List.of(new Shell(kind, gate, radius))));
    }

    private static List<Body> lineage(OrbitalSystem system, Body body) {
        List<Body> chain = new ArrayList<>();
        for (Body member = body; member != null; member = member.parent().map(system::body).orElse(null)) {
            chain.add(0, member);
        }
        return chain;
    }

    private static String unknownAncestor(OrbitalSystem system, Body body) {
        return system.rootId(body.id()) != null ? null : lineage(system, body).get(0).id();
    }

    private static void addEntry(OrbitalSystem system, List<Boundary> surfaces, Body body, Optional<String> previous) {
        List<List<Shell>> conditions = new ArrayList<>();
        for (Body gate : lineage(system, body)) {
            double radius = system.gateRadius(gate, previous);
            conditions.add(List.of(new Shell(Kind.ENTRY, gate, radius, null, radius > gate.soi())));
        }
        String ancestor = unknownAncestor(system, body);
        if (ancestor == null) surfaces.add(new Boundary(Kind.ENTRY, body, conditions));
        else for (Body root : system.roots()) {
            List<List<Shell>> branch = new ArrayList<>();
            branch.add(List.of(new Shell(Kind.ENTRY, root, root.soi())));
            branch.add(List.of(new Shell(Kind.ENTRY, root, root.soi(), ancestor)));
            branch.addAll(conditions);
            surfaces.add(new Boundary(Kind.ENTRY, body, branch));
        }
    }

    static Optional<String> afterExit(OrbitalSystem system, CelestialMotion eph, Event exit, StateVector global) {
        List<Boundary> choices = new ArrayList<>();
        for (Body body : system.bodies()) {
            if (body.isPrimary() && !body.id().equals(exit.body())) addEntry(system, choices, body, Optional.of(exit.body()));
        }
        choices.sort(ORDER);
        Sample at = evaluate(choices, 0, eph, Optional.empty(), exit.epoch(), exit.epoch(), 1, global);
        return Optional.ofNullable(at.contact).map(b -> b.body.id());
    }

    private static Sample evaluate(List<Boundary> surfaces, double mu, CelestialMotion motion, Optional<String> primary,
                                   Epoch time, Epoch end, double sign, StateVector state) {
        if (surfaces.isEmpty()) return new Sample(time, state, Math.abs(end.since(time)), null);
        Vector3dc p = state.position(), v = state.velocity();
        double r = StateVector.length(p), speed = StateVector.length(v);
        double accel = mu == 0 || r == 0 ? 0 : 4 * (mu / r) / r;
        double step = Math.abs(end.since(time));
        if (mu != 0) step = Math.min(step, duration(r / 2, speed, accel));
        double shipSpeed = speed + accel * step;
        for (Boundary boundary : surfaces) {
            double clear = -1;
            for (List<Shell> alternatives : boundary.conditions) {
                double any = Double.POSITIVE_INFINITY;
                for (Shell shell : alternatives) {
                    any = Math.min(any, shellStep(shell, p, v, motion, primary, time, end, sign, shipSpeed, accel, time.equals(end)));
                }
                clear = Math.max(clear, any);
                if (clear >= 0) break;
            }
            if (clear < 0) return new Sample(time, state, 0, boundary);
            step = Math.min(step, clear);
        }
        if (!Double.isFinite(step)) throw new ArithmeticException("Nonfinite conservative advance");
        return new Sample(time, state, step, null);
    }

    private static double shellStep(Shell surface, Vector3dc p, Vector3dc v, CelestialMotion motion, Optional<String> primary,
                                    Epoch time, Epoch end, double sign, double shipSpeed, double accel, boolean instant) {
        String id = surface.body.id();
        if (surface.trackedBody != null) {
            primary = Optional.of(surface.trackedBody);
            p = new Vector3d();
            v = new Vector3d();
            shipSpeed = 0;
            accel = 0;
        }
        boolean current = primary.filter(id::equals).isPresent();
        Vector3dc delta = current ? p : relative(p, motion, primary, id, time, false);
        double d = StateVector.length(delta);
        boolean exit = surface.kind == Kind.EXIT;
        if (!Double.isFinite(d)) throw new ArithmeticException("Nonfinite boundary separation for " + id);
        if (surface.radius == Double.POSITIVE_INFINITY) return exit ? Double.POSITIVE_INFINITY : -1;
        double epsilon = Math.max(1e-8, 32 * Math.ulp(surface.radius));
        boolean safety = surface.kind == Kind.MINIMUM_RADIUS || surface.kind == Kind.ARRIVAL;
        if (!safety) epsilon = OrbitalSystem.soiTolerance(surface.radius);
        boolean inclusive = safety || surface.retained;
        double limit = inclusive || exit ? surface.radius + epsilon : surface.radius - epsilon;
        double clearance = exit ? limit - d : d - limit;
        if (inclusive ? clearance <= 0 : clearance < 0) return -1;
        if (instant) return 0;
        Epoch from = time.compareTo(end) <= 0 ? time : end, to = time.compareTo(end) <= 0 ? end : time;
        double bodySpeed = current ? 0 : speedBound(motion, id, primary, from, to);
        double bodyAccel = bodySpeed == 0 ? 0 : motion.relativeAccelerationBound(id, primary, from, to);
        if (!(bodySpeed >= 0) || !(bodyAccel >= 0) || !Double.isFinite(bodySpeed)) {
            throw new ArithmeticException("Missing certified motion bound for " + id);
        }

        double totalSpeed = bodySpeed + shipSpeed;
        double epochSpacing = Math.max(time.resolution(), end.resolution());
        if (epochSpacing * totalSpeed > epsilon) {
            throw new ArithmeticException("NUMERIC_RANGE: rebase epochs to resolve " + id + " contact");
        }
        double safe = totalSpeed == 0 ? Double.POSITIVE_INFINITY : clearance / totalSpeed;
        if (d > 0 && Double.isFinite(bodyAccel)) {
            Vector3dc velocity = current ? v : relative(v, motion, primary, id, time, true);
            double radial = delta.dot(velocity) / d * sign;
            double curvature = exit ? 2 * totalSpeed * totalSpeed / d : 0;
            if (!exit && !inclusive && clearance == 0 && radial >= 0) {
                safe = Math.max(safe, tangentHorizon(d, StateVector.length(velocity), accel + bodyAccel));
            }
            double projected = duration(clearance, exit ? radial : -radial, accel + bodyAccel + curvature);
            if (exit && totalSpeed > 0) projected = Math.min(projected, d / (2 * totalSpeed));
            safe = Math.max(safe, projected);
        }
        return safe;
    }

    private static double speedBound(CelestialMotion eph, String id, Optional<String> frame, Epoch from, Epoch to) {
        double speed = eph.relativeSpeedBound(id, frame, from, to);
        if (speed != Double.POSITIVE_INFINITY || frame.isEmpty()) return speed;
        return eph.relativeSpeedBound(id, Optional.empty(), from, to)
                + eph.relativeSpeedBound(frame.get(), Optional.empty(), from, to);
    }

    private static double tangentHorizon(double r, double speed, double acceleration) {
        if (acceleration == 0) return Double.POSITIVE_INFINITY;
        return speed * (speed / r) > 1.5 * acceleration ? r / speed : 0;
    }

    private static double duration(double gap, double closing, double curvature) {
        if (curvature == 0) return closing <= 0 ? Double.POSITIVE_INFINITY : gap / closing;
        if (gap == 0 && closing >= 0) return 0;
        double disc = Math.hypot(closing, 2 * Math.sqrt(gap) * Math.sqrt(curvature));
        return closing < 0 ? (disc - closing) / (2 * curvature) : 2 * gap / (closing + disc);
    }

    private static Vector3dc relative(Vector3dc local, CelestialMotion eph, Optional<String> primary, String id, Epoch t, boolean velocity) {
        Vector3dc center = velocity ? eph.velocity(id, t) : eph.position(id, t);
        Vector3d offset = new Vector3d(center);
        primary.ifPresent(p -> offset.sub(velocity ? eph.velocity(p, t) : eph.position(p, t)));
        return new Vector3d(local).sub(offset);
    }

    record Trajectory(double mu, StateVector initial) {
        StateVector at(double t) {
            if (mu == 0) {
                StateVector state = new StateVector(new Vector3d(initial.position()).fma(t, initial.velocity()), initial.velocity());
                if (!state.isFinite()) throw new ArithmeticException("Nonfinite inertial trajectory");
                return state;
            }
            PropagationResult result = KeplerPropagator.propagate(mu, initial, t);
            if (result instanceof PropagationResult.Success success) return success.state();
            throw new ArithmeticException(((PropagationResult.Failure) result).diagnostic());
        }
    }
}
