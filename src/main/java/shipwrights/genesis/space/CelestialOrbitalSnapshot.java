package shipwrights.genesis.space;

import com.mojang.logging.LogUtils;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.slf4j.Logger;
import shipwrights.genesis.space.orbit.CelestialMotion;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.OrbitalClock;
import shipwrights.genesis.space.orbit.OrbitalSystem;
import shipwrights.genesis.space.orbit.StateVector;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/// Captures a registry generation's orbital system and motion in global axes.
public final class CelestialOrbitalSnapshot implements CelestialMotion {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final double UNKNOWN = Double.POSITIVE_INFINITY;
    private static final double SURFACE_MARGIN = 1;

    private final OrbitalSystem system;
    private final Map<String, Node> nodes;
    private final List<String> warnings;
    private final List<OrbitalSystem.Body> stationaryRoots;

    private CelestialOrbitalSnapshot(OrbitalSystem system, Map<String, Node> nodes, List<String> warnings) {
        this.system = system;
        this.nodes = Map.copyOf(nodes);
        var candidates = system.bodies().stream().filter(body -> body.isPrimary() && body.parent().isEmpty()
                        && nodes.get(body.id()).motion instanceof FixedMotion)
                .sorted(Comparator.comparing(OrbitalSystem.Body::id)).toList();
        List<OrbitalSystem.Body> accepted = new ArrayList<>();
        for (var candidate : candidates) {
            var conflict = candidates.stream().filter(other -> other != candidate && fixedCentre(candidate).distance(fixedCentre(other))
                    <= candidate.soi() + other.soi()).findFirst();
            if (conflict.isPresent()) warnings.add(candidate.id() + " overlaps " + conflict.get().id() + "; stationary ship gravity disabled for this root");
            else accepted.add(candidate);
        }
        stationaryRoots = List.copyOf(accepted);
        this.warnings = List.copyOf(warnings);
    }

    public static CelestialOrbitalSnapshot build(Registry<Celestial> registry, Set<ResourceLocation> dimensions,
                                                 boolean orbitalMechanics, double customSpeedBound) {
        OrbitalSystem.Builder builder = OrbitalSystem.builder();
        List<String> warnings = new ArrayList<>();
        Map<String, Celestial.TransformProvider> providers = new HashMap<>();
        for (var entry : registry.entrySet()) {
            ResourceLocation key = entry.getKey().location();
            String id = key.toString();
            Celestial body = entry.getValue();
            var provider = body.transformProvider();
            providers.put(id, provider);
            double radius = OrbitalSystem.minimumRadius(body.size(), SURFACE_MARGIN);
            OptionalDouble soi = body.sphereOfInfluence().map(OptionalDouble::of).orElseGet(OptionalDouble::empty);
            if (provider instanceof OrbitingTransformProvider orbit) {
                builder.body(id, orbit.parentId().toString(), body.mu(), radius, orbit.distance(), orbit.eccentricity(), soi);
            } else if (provider instanceof StaticTransformProvider) {
                builder.root(id, body.mu(), radius, soi);
            } else {
                try {
                    var parent = provider.parent();
                    if (parent.isPresent()) builder.body(id, parent.get().toString(), body.mu(), radius, soi);
                    else if (body.mu() > 0 && soi.isPresent()) builder.root(id, body.mu(), radius, soi);
                    else builder.independent(id, body.size(), body.spaceGravity(), SURFACE_MARGIN, soi);
                } catch (RuntimeException failure) {
                    warnings.add(id + " has invalid motion: " + failure.getMessage());
                    continue;
                }
            }
            if (dimensions.contains(key)) {
                builder.withArrivalRadius(id, OrbitalSystem.minimumRadius(body.size(), CelestialTravel.ARRIVAL_DISTANCE));
            }
        }
        Map<String, Node> nodes = new HashMap<>();
        OrbitalSystem system = builder.build((id, parentId) -> {
            var provider = providers.get(id);
            Node parent = parentId.map(nodes::get).orElse(null);
            try {
                Motion motion;
                if (provider instanceof OrbitingTransformProvider orbit) {
                    if (orbitalMechanics && registry.get(orbit.parentId()).mu() == 0) {
                        warnings.add(id + " uses its authored period because its parent has zero mu");
                    }
                    double period = orbit.effectivePeriod(registry, orbitalMechanics);
                    if (!Double.isFinite(period) || period == 0 || !(orbit.distance() > 0) || !Double.isFinite(orbit.distance())
                            || !(orbit.eccentricity() >= 0 && orbit.eccentricity() < 1)) {
                        throw new IllegalArgumentException("Invalid orbit");
                    }
                    motion = new OrbitMotion(orbit, period);
                } else if (provider instanceof StaticTransformProvider fixed) {
                    motion = new FixedMotion(new Vector3d(fixed.position()));
                } else {
                    parent = null;
                    OptionalDouble supplied = provider.speedBound(registry);
                    double speed = bound(supplied.orElse(customSpeedBound));
                    double acceleration = bound(provider.accelerationBound(registry).orElse(UNKNOWN));
                    CustomMotion custom = new CustomMotion(id, registry, provider, speed, acceleration, new AtomicBoolean());
                    double sampled = custom.sampledSpeed(Epoch.at(0), Epoch.at(1));
                    if (supplied.isEmpty()) {
                        warnings.add(id + " assumes the configured inertial speed bound " + speed + " blocks/s; sampled " + sampled + " blocks/s");
                    }
                    if (!Double.isFinite(sampled)) throw new IllegalArgumentException("Nonfinite sampled motion");
                    if (sampled > speed) {
                        warnings.add(id + " sampled motion violates its inertial speed bound");
                        custom.invalid.set(true);
                    }
                    motion = custom;
                }
                if (!motion.vector(new TickTime(0, 0), false).isFinite()) throw new IllegalArgumentException("Nonfinite position");
                nodes.put(id, new Node(parent, parent == null ? 1 : parent.depth + 1, motion));
                return true;
            } catch (RuntimeException failure) {
                warnings.add(id + " has invalid motion: " + failure.getMessage());
                return false;
            }
        });
        system.validationReport().warnings().forEach(warning -> warnings.add(warning.toString()));
        return new CelestialOrbitalSnapshot(system, nodes, warnings);
    }

    public Optional<CelestialOrbitalSnapshot> forecastMotion() {
        return nodes.values().stream().allMatch(n -> n.motion instanceof FixedMotion || n.motion instanceof OrbitMotion)
                ? Optional.of(this) : Optional.empty();
    }

    public CelestialOrbitalSnapshot physicsMotion(Epoch sample, boolean cycling) {
        if (cycling && nodes.values().stream().noneMatch(n -> n.motion instanceof CustomMotion)) return this;
        Map<String, Node> captured = new HashMap<>();
        Set<String> failed = new HashSet<>();
        List<String> diagnostics = new ArrayList<>();
        for (String id : nodes.keySet()) {
            try { capture(id, sample, cycling, captured, failed); }
            catch (RuntimeException failure) { diagnostics.add(id + ": " + failure.getMessage()); }
        }
        return new CelestialOrbitalSnapshot(system.retaining(captured.keySet()), captured, diagnostics);
    }

    private Node capture(String id, Epoch sample, boolean cycling, Map<String, Node> captured, Set<String> failed) {
        Node done = captured.get(id);
        if (done != null) return done;
        if (!failed.add(id)) throw new ArithmeticException("Unavailable motion for " + id);
        var parentId = system.body(id).parent();
        if (parentId.isPresent()) capture(parentId.get(), sample, cycling, captured, failed);
        Node original = nodes.get(id);
        Motion motion = original.motion;
        Node parent = null;
        if (!cycling) {
            Vector3dc point = position(id, sample);
            if (!point.isFinite()) throw new ArithmeticException("Nonfinite frozen position");
            motion = new FixedMotion(point);
        }
        else if (motion instanceof CustomMotion custom) {
            motion = new PiecewiseMotion(sample, segment(custom, sample.plus(-OrbitalClock.MAX_LAG), OrbitalClock.MAX_LAG),
                    segment(custom, sample, OrbitalClock.MAX_LEAD));
        } else if (original.parent != null) {
            parent = captured.get(parentId.orElseThrow());
        }
        Node node = new Node(parent, parent == null ? 1 : parent.depth + 1, motion);
        captured.put(id, node);
        return node;
    }

    private static SampledMotion segment(CustomMotion custom, Epoch sample, double span) {
        TickTime ticks = TickTime.of(sample);
        var p = new Vector3d(custom.provider.getPosition(custom.registry, ticks.ticks, ticks.partial));
        var v = new Vector3d(custom.provider.getVelocity(custom.registry, ticks.ticks, ticks.partial));
        TickTime end = TickTime.of(sample.plus(span));
        var q = new Vector3d(custom.provider.getPosition(custom.registry, end.ticks, end.partial));
        var w = new Vector3d(custom.provider.getVelocity(custom.registry, end.ticks, end.partial));
        if (!p.isFinite() || !q.isFinite() || !v.isFinite() || !w.isFinite() || Math.max(v.length(), w.length()) > custom.speed || p.distance(q) > custom.speed * span + 8 * Math.ulp(Math.max(p.length(), q.length())))
            throw new ArithmeticException("Invalid custom motion for " + custom.id);
        return new SampledMotion(sample, span, p, v, q, w, custom.speed);
    }

    private record PiecewiseMotion(Epoch split, SampledMotion before, SampledMotion after) implements Motion {
        public Vector3dc vector(TickTime t, boolean velocity) {
            Epoch epoch = Epoch.ofTicks(t.ticks).plus(t.partial / 20);
            return (epoch.compareTo(split) < 0 ? before : after).vector(t, velocity);
        }
        public double bound(Epoch from, Epoch to, boolean acceleration) {
            return Math.max(before.bound(from, to, acceleration), after.bound(from, to, acceleration));
        }
    }

    private record SampledMotion(Epoch origin, double span, Vector3dc p, Vector3dc v, Vector3dc q, Vector3dc w, double speed) implements Motion {
        private Vector3d middleVelocity() {
            return q.sub(p, new Vector3d()).mul(3 / span).sub(v).sub(w);
        }

        public Vector3dc vector(TickTime t, boolean velocity) {
            double u = Math.max(0, Math.min(1, Epoch.ofTicks(t.ticks).plus(t.partial / 20).since(origin) / span));
            double b = 1 - u;
            if (velocity) return new Vector3d(v).mul(b * b).fma(2 * b * u, middleVelocity()).fma(u * u, w);
            return new Vector3d(p).fma(u * u * (3 - 2 * u), q.sub(p, new Vector3d()))
                    .fma(span * u * b * b, v).fma(-span * u * u * b, w);
        }

        public double bound(Epoch from, Epoch to, boolean acceleration) {
            var middle = middleVelocity();
            return Math.nextUp(acceleration ? 2 / span * Math.max(middle.distance(v), w.distance(middle))
                    : Math.max(speed, Math.max(middle.length(), Math.max(v.length(), w.length()))));
        }
    }

    public OrbitalSystem reachableDuringJump(CelestialOrbitalSnapshot captured, StateVector ship, Optional<String> owner,
                                             Epoch from, Epoch to, Epoch publication) {
        if (captured.system.bodies().size() != system.bodies().size()) throw new ArithmeticException("Incomplete ephemeris: jump uncertified");
        Set<String> reachable = new HashSet<>();
        owner.ifPresent(reachable::add);
        double duration = Math.abs(to.since(from));
        double bodyDuration = Math.max(Math.abs(publication.since(from)), Math.abs(publication.since(to)));
        boolean changed;
        do {
            double acceleration = 0, parkingSpeed = 0;
            for (String id : reachable) {
                var body = system.body(id);
                parkingSpeed = Math.max(parkingSpeed, declaredBound(id, false));
                if (body.isPrimary()) acceleration = Math.max(acceleration, declaredBound(id, true)
                        + body.mu() / (body.minimumRadius() * body.minimumRadius()));
            }
            double travel = duration * (ship.velocity().length() + parkingSpeed + 0.5 * acceleration * duration);
            changed = false;
            for (var body : system.bodies()) {
                if (reachable.contains(body.id())) continue;
                double radius = Math.max(body.minimumRadius(), body.arrivalRadius().orElse(0));
                if (body.isPrimary()) radius = Math.max(radius, body.soi() * OrbitalSystem.EXIT_FACTOR);
                double reach = radius + travel + declaredBound(body.id(), false) * bodyDuration;
                double distance = ship.position().distance(captured.position(body.id(), publication));
                if (distance > reach + Math.max(1e-5, 32 * Math.ulp(distance))) continue;
                var member = body;
                do {
                    changed |= reachable.add(member.id());
                    member = member.parent().map(system::body).orElse(null);
                } while (member != null);
            }
        } while (changed);
        return system.retaining(reachable);
    }

    private double declaredBound(String id, boolean acceleration) {
        double sum = 0;
        for (Node n = nodes.get(id); n != null; n = n.parent) {
            double term = n.motion instanceof CustomMotion c ? (c.invalid.get() ? UNKNOWN : acceleration ? c.acceleration : c.speed)
                    : n.motion.bound(Epoch.at(0), Epoch.at(0), acceleration);
            sum = Math.nextUp(sum + term);
        }
        return sum;
    }

    public OrbitalSystem system() {
        return system;
    }

    public Optional<OrbitalSystem.Body> stationaryRootAt(Vector3dc position) {
        return stationaryRoots.stream().filter(body -> fixedCentre(body).distance(position) <= body.soi()).findFirst();
    }

    public Vector3dc fixedCentre(OrbitalSystem.Body body) {
        return new Vector3d(((FixedMotion) nodes.get(body.id()).motion).position);
    }

    public List<String> warnings() {
        return warnings;
    }

    @Override
    public Vector3dc position(String bodyId, Epoch time) {
        return vector(bodyId, time, false);
    }

    @Override
    public Vector3dc velocity(String bodyId, Epoch time) {
        return vector(bodyId, time, true);
    }

    private Vector3dc vector(String id, Epoch time, boolean velocity) {
        Node node = nodes.get(id);
        if (node == null) return new Vector3d(Double.NaN);
        TickTime ticks = TickTime.of(time);
        Vector3d result = new Vector3d();
        try {
            while (node != null) {
                result.add(node.motion.vector(ticks, velocity));
                node = node.parent;
            }
        } catch (RuntimeException failure) {
            throw new ArithmeticException("Cannot evaluate motion for " + id + ": " + failure.getMessage());
        }
        return result;
    }

    @Override
    public double relativeSpeedBound(String bodyId, Optional<String> primary, Epoch from, Epoch to) {
        return relativeBound(bodyId, primary, from, to, false);
    }

    @Override
    public double relativeAccelerationBound(String bodyId, Optional<String> primary, Epoch from, Epoch to) {
        return relativeBound(bodyId, primary, from, to, true);
    }

    private double relativeBound(String id, Optional<String> primary, Epoch from, Epoch to, boolean acceleration) {
        Node left = nodes.get(id), right = primary.map(nodes::get).orElse(null);
        if (left == null || primary.isPresent() && right == null) return UNKNOWN;
        double sum = 0;
        while (left != right) {
            Node next;
            if (right == null || left != null && left.depth >= right.depth) {
                next = left;
                left = left.parent;
            } else {
                next = right;
                right = right.parent;
            }
            double term = bound(next.motion.bound(from, to, acceleration));
            if (term == UNKNOWN) return UNKNOWN;
            if (term > 0) sum = sum == 0 ? term : Math.nextUp(sum + term);
        }
        return sum;
    }

    private static double bound(double value) {
        return value >= 0 ? value : UNKNOWN;
    }

    public static Time time(Epoch epoch) {
        var ticks = TickTime.of(epoch);
        return new Time(ticks.ticks, Math.min((float) ticks.partial, Math.nextDown(1f)));
    }

    private record TickTime(long ticks, double partial) {
        private static final Epoch FIRST = Epoch.ofTicks(Long.MIN_VALUE);
        private static final Epoch END = Epoch.ofTicks(Long.MAX_VALUE).plus(0.05);

        static TickTime of(Epoch epoch) {
            if (epoch.compareTo(FIRST) < 0 || epoch.compareTo(END) >= 0) throw new ArithmeticException("Epoch outside the game clock");
            long estimate = (long) (epoch.approximate() * 20);
            double offset = epoch.since(Epoch.ofTicks(estimate)) * 20;
            long ticks = Math.addExact(estimate, (long) offset);
            if (epoch.compareTo(Epoch.ofTicks(ticks)) < 0) ticks = Math.decrementExact(ticks);
            else if (ticks < Long.MAX_VALUE && epoch.compareTo(Epoch.ofTicks(ticks + 1)) >= 0) ticks++;
            double partial = epoch.since(Epoch.ofTicks(ticks)) * 20;
            return new TickTime(ticks, Math.min(partial, Math.nextDown(1.0)));
        }
    }

    private record Node(Node parent, int depth, Motion motion) {}

    private interface Motion {
        Vector3dc vector(TickTime time, boolean velocity);
        double bound(Epoch from, Epoch to, boolean acceleration);
    }

    private record FixedMotion(Vector3dc position) implements Motion {
        public Vector3dc vector(TickTime time, boolean velocity) { return velocity ? new Vector3d() : position; }
        public double bound(Epoch from, Epoch to, boolean acceleration) { return 0; }
    }

    private record OrbitMotion(OrbitingTransformProvider orbit, double period) implements Motion {
        public Vector3dc vector(TickTime t, boolean velocity) {
            return velocity ? orbit.localVelocity(t.ticks, t.partial, period) : orbit.localPosition(t.ticks, t.partial, period);
        }
        public double bound(Epoch from, Epoch to, boolean acceleration) {
            return acceleration ? orbit.localAccelerationBound(period) : orbit.localSpeedBound(period);
        }
    }

    private record CustomMotion(String id, Registry<Celestial> registry, Celestial.TransformProvider provider,
                                double speed, double acceleration, AtomicBoolean invalid) implements Motion {
        public Vector3dc vector(TickTime t, boolean velocity) {
            Vector3dc value = velocity ? provider.getVelocity(registry, t.ticks, t.partial) : provider.getPosition(registry, t.ticks, t.partial);
            if (value == null || !value.isFinite() || velocity && value.length() > speed) invalidate();
            return value;
        }

        public double bound(Epoch from, Epoch to, boolean wantAcceleration) {
            if (invalid.get()) return UNKNOWN;
            if (wantAcceleration) return acceleration;
            if (speed == UNKNOWN) return UNKNOWN;
            try {
                if (!(sampledSpeed(from, to) <= speed)) invalidate();
                return invalid.get() ? UNKNOWN : speed;
            } catch (RuntimeException failure) {
                invalidate();
                return UNKNOWN;
            }
        }

        private void invalidate() {
            if (invalid.compareAndSet(false, true)) LOGGER.warn("{} has violated its inertial motion bound; disabling its motion certificate", id);
        }

        private double sampledSpeed(Epoch from, Epoch to) {
            double duration = to.since(from);
            Epoch middle = from.plus(duration * 0.5);
            double peak = 0;
            Vector3d previous = null;
            Epoch previousTime = from;
            for (Epoch epoch : List.of(from, middle, to)) {
                TickTime ticks = TickTime.of(epoch);
                peak = Math.max(peak, provider.getVelocity(registry, ticks.ticks, ticks.partial).length());
                Vector3d position = new Vector3d(provider.getPosition(registry, ticks.ticks, ticks.partial));
                if (!position.isFinite()) return UNKNOWN;
                double dt = Math.abs(epoch.since(previousTime));
                if (dt > 0 && previous != null) peak = Math.max(peak, position.distance(previous) / dt);
                previous = position;
                previousTime = epoch;
            }
            return peak;
        }
    }
}
