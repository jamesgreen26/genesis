package shipwrights.genesis.space.orbit;

import org.joml.Vector3dc;
import shipwrights.genesis.space.orbit.ValidationReport.Code;
import shipwrights.genesis.space.orbit.ValidationReport.Warning;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiPredicate;

/// Lengths are in blocks and mu is in blocks³/s².
public final class OrbitalSystem {
    public static final double EXIT_FACTOR = 1.001;

    private final Map<String, Body> bodies;
    private final Map<String, String> rootIds;
    private final List<Body> roots;
    private final List<Body> primaries;
    private final ValidationReport report;

    private OrbitalSystem(Map<String, Body> bodies, Map<String, String> rootIds, List<Warning> warnings) {
        this.bodies = Collections.unmodifiableMap(bodies);
        this.rootIds = Map.copyOf(rootIds);
        primaries = bodies.values().stream().filter(Body::isPrimary).sorted(Comparator.comparingInt(Body::depth)
                .reversed().thenComparingDouble(Body::soi).thenComparing(Body::id)).toList();
        roots = primaries.stream().filter(b -> b.id().equals(rootIds.get(b.id()))).toList();
        report = new ValidationReport(warnings);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static double gravitationalParameter(double spaceGravity, double size) {
        if (!nonNegative(spaceGravity) || !nonNegative(size)) return Double.NaN;
        double radius = size / 2;
        return spaceGravity * radius * radius * 10;
    }

    public static double minimumRadius(double size, double margin) {
        if (!nonNegative(size) || !nonNegative(margin)) return Double.NaN;
        return size * (Math.sqrt(3) / 2) + margin;
    }

    public OrbitalSystem retaining(Set<String> ids) {
        if (ids.containsAll(bodies.keySet())) return this;
        Map<String, Body> copy = new LinkedHashMap<>(bodies);
        copy.keySet().retainAll(ids);
        Map<String, String> roots = new HashMap<>(rootIds);
        roots.keySet().retainAll(ids);
        return new OrbitalSystem(copy, roots, report.warnings());
    }

    public OrbitalSystem expandedArrivals(double hull) {
        if(hull==0)return this;
        Map<String,Body> copy=new LinkedHashMap<>();
        for(var b:bodies.values())copy.put(b.id,new Body(b.id,b.parent,b.mu,b.soi,b.minimumRadius,b.depth,b.isPrimary,b.authoredSoi,
                b.arrivalRadius.isPresent()?OptionalDouble.of(b.arrivalRadius.getAsDouble()+hull):OptionalDouble.empty()));
        return new OrbitalSystem(copy,rootIds,report.warnings());
    }

    public double accelerationBound(CelestialMotion motion, Epoch from, Epoch to) {
        double result=0;
        for(var body:bodies.values()) {
            if(!body.isPrimary())continue;
            if(!(body.minimumRadius()>0))return Double.POSITIVE_INFINITY;
            double gravity=body.mu()/Math.pow(body.minimumRadius(),2);
            double frame=motion.relativeAccelerationBound(body.id(),Optional.empty(),from,to);
            if(!(frame>=0) || !Double.isFinite(frame))return Double.POSITIVE_INFINITY;
            result=Math.max(result,gravity+frame);
        }
        return Math.nextUp(result);
    }

    public OrbitalSystem activeTravel(double arrivalDistance) {
        if (bodies.values().stream().noneMatch(b -> b.arrivalRadius.isPresent())) return this;
        Map<String, Body> copy = new LinkedHashMap<>();
        bodies.forEach((id, b) -> copy.put(id, new Body(id, b.parent, b.mu, b.soi,
                b.arrivalRadius.isPresent() ? Math.max(0, b.arrivalRadius.getAsDouble() - arrivalDistance) / Math.sqrt(3)
                        : b.minimumRadius, b.depth,
                b.isPrimary, b.authoredSoi, OptionalDouble.empty())));
        return new OrbitalSystem(copy, rootIds, report.warnings());
    }

    public Collection<Body> bodies() {
        return bodies.values();
    }

    public Body body(String id) {
        return bodies.get(id);
    }

    public String rootId(String id) {
        return rootIds.get(id);
    }

    List<Body> roots() {
        return roots;
    }

    public ValidationReport validationReport() {
        return report;
    }

    /// Selects the deepest containing primary, breaking ties by smallest SOI then lexicographic id.
    public Optional<String> primaryAt(Vector3dc position, double time, CelestialMotion motion, Optional<String> previous) {
        if (!Double.isFinite(time)) return Optional.empty();
        return primaryAt(position, Epoch.at(time), motion, previous);
    }

    public Optional<String> primaryAt(Vector3dc position, Epoch time, CelestialMotion motion, Optional<String> previous) {
        return resolve(position, time, motion, previous, false);
    }

    public Optional<String> primaryAfterRebase(Vector3dc position, Epoch time, CelestialMotion motion, Optional<String> previous) {
        return resolve(position, time, motion, previous, true);
    }

    private Optional<String> resolve(Vector3dc position, Epoch time, CelestialMotion motion, Optional<String> previous, boolean strict) {
        if (!finite(position)) return Optional.empty();
        Set<String> containing = new HashSet<>();
        for (Body root : roots) {
            if (contains(root, position, time, motion, pointRadius(root, previous, strict))) containing.add(root.id());
        }
        if (containing.isEmpty()) return Optional.empty();
        for (Body candidate : primaries) {
            String root = rootIds.get(candidate.id());
            if (root != null && !containing.contains(root)) continue;
            if (root == null) {
                Body ancestor = candidate;
                while (ancestor.parent().isPresent()) ancestor = bodies.get(ancestor.parent().get());
                Vector3dc center = motion.position(ancestor.id(), time);
                if (!finite(center) || roots.stream().noneMatch(r -> containing.contains(r.id())
                        && contains(r, position, time, motion, pointRadius(r, Optional.empty(), strict))
                        && contains(r, center, time, motion, pointRadius(r, Optional.empty(), strict)))) continue;
            }
            Body gate = candidate;
            while (gate != null && !gate.id().equals(root)) {
                if (!contains(gate, position, time, motion, pointRadius(gate, previous, strict))) break;
                gate = gate.parent().map(bodies::get).orElse(null);
            }
            if (gate == null || gate.id().equals(root)) return Optional.of(candidate.id());
        }
        return Optional.empty();
    }

    private double pointRadius(Body gate, Optional<String> previous, boolean strict) {
        double radius = gateRadius(gate, previous);
        if (Double.isInfinite(radius)) return radius;
        if (radius > gate.soi()) return radius + soiTolerance(radius);
        return strict ? Math.nextDown(radius - soiTolerance(radius)) : radius;
    }

    static double soiTolerance(double radius) {
        return Math.min(Math.max(1e-8, 32 * Math.ulp(radius)), radius * 1e-5);
    }

    double gateRadius(Body gate, Optional<String> previous) {
        Body owner = previous.map(bodies::get).orElse(null);
        if (owner == null || !owner.isPrimary()) return gate.soi();
        while (owner != null && owner.depth() >= gate.depth()) {
            if (owner.id().equals(gate.id())) return gate.soi() * EXIT_FACTOR;
            owner = owner.parent().map(bodies::get).orElse(null);
        }
        return gate.soi();
    }

    private static boolean contains(Body body, Vector3dc position, Epoch time, CelestialMotion motion, double radius) {
        Vector3dc center = motion.position(body.id(), time);
        if (!finite(center)) return false;
        if (!(radius > 0)) return false;
        return Math.hypot(Math.hypot(position.x() - center.x(), position.y() - center.y()), position.z() - center.z()) <= radius;
    }

    private static boolean finite(Vector3dc v) {
        return v != null && Double.isFinite(v.x()) && Double.isFinite(v.y()) && Double.isFinite(v.z());
    }

    private static boolean nonNegative(double v) {
        return Double.isFinite(v) && v >= 0;
    }

    private static boolean positive(double v) {
        return Double.isFinite(v) && v > 0;
    }

    public record Body(String id, Optional<String> parent, double mu, double soi, double minimumRadius, int depth,
                       boolean isPrimary, OptionalDouble authoredSoi, OptionalDouble arrivalRadius) {
        public Body(String id, Optional<String> parent, double mu, double soi, double minimumRadius, int depth, boolean isPrimary) {
            this(id, parent, mu, soi, minimumRadius, depth, isPrimary, OptionalDouble.empty(), OptionalDouble.empty());
        }
    }

    public static final class Builder {
        private final Map<String, Definition> definitions = new TreeMap<>();
        private final Map<String, Double> arrivalRadii = new TreeMap<>();
        private final List<Warning> inputWarnings = new ArrayList<>();

        private Builder() {
        }

        public Builder withArrivalRadius(String id, double radius) {
            arrivalRadii.put(id, radius);
            return this;
        }

        public Builder add(String id, Optional<String> parent, double mu, double soi, double minimumRadius) {
            return define(id, parent.orElse(null), mu, minimumRadius, OptionalDouble.of(soi), null, parent.isEmpty());
        }

        public Builder root(String id, double mu, double minimumRadius) {
            return root(id, mu, minimumRadius, OptionalDouble.empty());
        }

        /// Positive infinity denotes an unbounded root.
        public Builder root(String id, double mu, double minimumRadius, OptionalDouble soi) {
            return define(id, null, mu, minimumRadius, soi, null, true);
        }

        public Builder root(String id, double size, double spaceGravity, double margin, OptionalDouble soi) {
            return root(id, gravitationalParameter(spaceGravity, size), minimumRadius(size, margin), soi);
        }

        public Builder body(String id, String parent, double mu, double soi, double minimumRadius) {
            return define(id, Objects.requireNonNull(parent), mu, minimumRadius, OptionalDouble.of(soi), null, false);
        }

        public Builder body(String id, String parent, double mu, double minimumRadius, OptionalDouble soi) {
            return define(id, Objects.requireNonNull(parent), mu, minimumRadius, soi, null, false);
        }

        public Builder body(String id, String parent, double mu, double minimumRadius, double semiMajorAxis,
                            double eccentricity, OptionalDouble soi) {
            return define(id, Objects.requireNonNull(parent), mu, minimumRadius, soi, new Orbit(semiMajorAxis, eccentricity), false);
        }

        public Builder body(String id, String parent, double size, double spaceGravity, double margin,
                            double semiMajorAxis, double eccentricity, OptionalDouble soi) {
            return body(id, parent, gravitationalParameter(spaceGravity, size), minimumRadius(size, margin), semiMajorAxis, eccentricity, soi);
        }

        public Builder independent(String id, String ownerRoot, double mu, double soi, double minimumRadius) {
            return body(id, ownerRoot, mu, soi, minimumRadius);
        }

        public Builder independent(String id, double mu, double minimumRadius, OptionalDouble soi) {
            return define(id, null, mu, minimumRadius, soi, null, false);
        }

        public Builder independent(String id, double size, double spaceGravity, double margin, OptionalDouble soi) {
            if (spaceGravity > 0 && size == 0 && soi.isEmpty() && !definitions.containsKey(id)) {
                warn(inputWarnings, Code.NO_HIERARCHY_OR_SOI, id, null);
            }
            return independent(id, gravitationalParameter(spaceGravity, size), minimumRadius(size, margin), soi);
        }

        private Builder define(String id, String parent, double mu, double minimumRadius, OptionalDouble soi, Orbit orbit, boolean root) {
            Definition d = new Definition(id, parent, mu, minimumRadius, Objects.requireNonNull(soi), orbit, root);
            if (definitions.putIfAbsent(id, d) != null) warn(inputWarnings, Code.DUPLICATE_ID, id, null);
            return this;
        }

        public OrbitalSystem build() {
            return build((id, parent) -> true);
        }

        /// Includes bodies with usable motion, visiting parents before children.
        public OrbitalSystem build(BiPredicate<String, Optional<String>> hasMotion) {
            List<Warning> warnings = new ArrayList<>(inputWarnings);
            Map<String, Integer> depths = resolveDepths(warnings);
            Set<String> available = new HashSet<>();
            List<Definition> ordered = new ArrayList<>();
            var byDepth = definitions.values().stream().sorted(Comparator.comparingInt(d -> depths.get(d.id()))).toList();
            for (Definition d : byDepth) {
                if (depths.get(d.id()) < 0 || d.parent() != null && !available.contains(d.parent())
                        || !hasMotion.test(d.id(), Optional.ofNullable(d.parent()))) {
                    warn(warnings, Code.UNAVAILABLE_MOTION, d.id(), d.parent());
                    continue;
                }
                available.add(d.id());
                ordered.add(d);
            }
            Map<String, String> rootIds = new HashMap<>();
            Map<String, Double> radii = new HashMap<>();
            Map<String, Double> distances = new HashMap<>();
            Map<String, Double> rootReach = new TreeMap<>();
            for (Definition d : ordered) {
                d.validate(warnings);
                double soi = d.soi().orElse(0);
                if (d.root()) {
                    rootIds.put(d.id(), d.id());
                    if (d.soi().isEmpty()) {
                        rootReach.put(d.id(), 0.0);
                        distances.put(d.id(), 0.0);
                        soi = Double.POSITIVE_INFINITY;
                    }
                } else {
                    String root = rootIds.get(d.parent());
                    if (root != null) rootIds.put(d.id(), root);
                    if (d.soi().isEmpty() && positive(d.mu())) {
                        Definition parent = d.parent() == null ? null : definitions.get(d.parent());
                        if (parent == null || !positive(parent.mu()) || !d.hasOrbit()) {
                            warn(warnings, Code.NO_HIERARCHY_OR_SOI, d.id(), d.parent());
                        } else {
                            double ratio = d.mu() / parent.mu();
                            double scale = positive(ratio) ? Math.pow(ratio, 0.4) : Math.exp(0.4 * (Math.log(d.mu()) - Math.log(parent.mu())));
                            soi = d.orbit().axis() * scale;

                            if (!positive(soi)) warn(warnings, Code.INVALID_SOI, d.id(), null);
                        }
                    }
                    if (d.parent() != null && positive(soi) && soi >= radii.get(d.parent())) {
                        warn(warnings, Code.SOI_EXCEEDS_PARENT, d.id(), d.parent());
                        soi = Math.max(0, Math.nextDown(radii.get(d.parent())));
                    }
                    if (distances.containsKey(d.parent())) {
                        double distance = distances.get(d.parent()) + (d.hasOrbit() ? d.orbit().apoapsis() : Double.NaN);
                        distances.put(d.id(), distance);
                        double reach = distance + (positive(soi) ? soi : 0);
                        if (Double.isFinite(reach)) rootReach.merge(root, reach, Math::max);
                        else warn(warnings, Code.INVALID_ORBIT, d.id(), root);
                    }
                }
                radii.put(d.id(), d.acceptsRadius(soi) ? soi : 0);
            }
            rootReach.forEach((id, reach) -> {
                double radius = 2 * reach;
                if (!positive(radius)) warn(warnings, Code.INVALID_SOI, id, null);
                radii.put(id, positive(radius) ? radius : 0);
            });
            Map<String, Body> bodies = new LinkedHashMap<>();
            for (Definition d : ordered) {
                double soi = radii.get(d.id());
                int depth = depths.get(d.id());
                if (depth > 0 && soi > 0 && radii.containsKey(d.parent()) && soi >= radii.get(d.parent())) {
                    warn(warnings, Code.SOI_EXCEEDS_PARENT, d.id(), d.parent());
                    soi = Math.max(0, Math.nextDown(radii.get(d.parent())));
                    radii.put(d.id(), soi);
                }
                if (positive(d.mu()) && soi < d.minimumRadius()) warn(warnings, Code.SOI_BELOW_MINIMUM_RADIUS, d.id(), null);
                String owner = rootIds.get(d.id());
                boolean usableRoot = owner == null || d.root() || bodies.get(owner).isPrimary();
                Double parentRadius = radii.get(d.parent());
                if (parentRadius != null && soi > 0 && (soi > parentRadius || d.hasOrbit() && d.orbit().apoapsis() + soi > parentRadius)) {
                    Warning warning = new Warning(Code.SOI_EXCEEDS_PARENT, d.id(), Optional.of(d.parent()));
                    if (!warnings.contains(warning)) warnings.add(warning);
                }
                boolean primary = usableRoot && depth >= 0 && positive(d.mu()) && d.acceptsRadius(soi) && nonNegative(d.minimumRadius());
                Double arrival = arrivalRadii.get(d.id());
                OptionalDouble arrivalRadius = arrival != null && positive(arrival) ? OptionalDouble.of(arrival) : OptionalDouble.empty();
                bodies.put(d.id(), new Body(d.id(), Optional.ofNullable(d.parent()), d.mu(), soi, d.minimumRadius(), depth,
                        primary, d.soi(), arrivalRadius));
            }
            arrivalRadii.forEach((id, radius) -> {
                if (!definitions.containsKey(id) || !positive(radius)) warn(warnings, Code.INVALID_ARRIVAL_RADIUS, id, null);
            });
            validateSiblings(bodies, warnings);
            return new OrbitalSystem(bodies, rootIds, warnings);
        }

        private Map<String, Integer> resolveDepths(List<Warning> warnings) {
            Map<String, Integer> depths = new HashMap<>();
            for (String id : definitions.keySet()) {
                List<String> path = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                String current = id;
                int depth;
                while (!depths.containsKey(current)) {
                    Definition d = definitions.get(current);
                    if (d == null) {
                        warn(warnings, Code.MISSING_PARENT, path.get(path.size() - 1), current);
                        break;
                    }
                    if (!seen.add(current)) {
                        for (int i = path.indexOf(current); i < path.size(); i++) {
                            warn(warnings, Code.CYCLE, path.get(i), definitions.get(path.get(i)).parent());
                        }
                        break;
                    }
                    if (d.parent() == null) {
                        depths.put(current, d.root() ? 0 : 1);
                        break;
                    }
                    path.add(current);
                    current = d.parent();
                }
                depth = depths.getOrDefault(current, -1);
                for (int i = path.size() - 1; i >= 0; i--) depths.put(path.get(i), depth < 0 ? -1 : ++depth);
            }
            return depths;
        }

        private void validateSiblings(Map<String, Body> bodies, List<Warning> warnings) {
            Map<String, List<Body>> siblings = new HashMap<>();
            for (Body body : bodies.values()) {
                Definition d = definitions.get(body.id());
                if (!body.isPrimary() || d.parent() == null) continue;
                List<Body> earlier = siblings.computeIfAbsent(d.parent(), ignored -> new ArrayList<>());
                for (Body other : earlier) {
                    Definition s = definitions.get(other.id());
                    double gap = d.hasOrbit() && s.hasOrbit() ? Math.max(d.orbit().periapsis() - s.orbit().apoapsis(),
                            s.orbit().periapsis() - d.orbit().apoapsis()) : 0;
                    if (gap <= body.soi() + other.soi()) warn(warnings, Code.POSSIBLE_SIBLING_OVERLAP, body.id(), other.id());
                }
                earlier.add(body);
            }
        }
    }

    private static void warn(List<Warning> warnings, Code code, String id, String related) {
        warnings.add(new Warning(code, id, Optional.ofNullable(related)));
    }

    private record Definition(String id, String parent, double mu, double minimumRadius, OptionalDouble soi, Orbit orbit, boolean root) {
        boolean acceptsRadius(double radius) {
            return positive(radius) || root && radius == Double.POSITIVE_INFINITY;
        }

        boolean hasOrbit() {
            return orbit != null && positive(orbit.axis()) && orbit.eccentricity() >= 0 && orbit.eccentricity() < 1 && positive(orbit.apoapsis());
        }

        void validate(List<Warning> warnings) {
            if (!nonNegative(mu)) warn(warnings, Code.INVALID_MU, id, null);
            if (!nonNegative(minimumRadius)) warn(warnings, Code.INVALID_MINIMUM_RADIUS, id, null);
            if (soi.isPresent() && !acceptsRadius(soi.getAsDouble())) warn(warnings, Code.INVALID_SOI, id, null);
            if (orbit != null && !hasOrbit()) warn(warnings, Code.INVALID_ORBIT, id, null);
        }
    }

    private record Orbit(double axis, double eccentricity) {
        double periapsis() {
            return axis * (1 - eccentricity);
        }

        double apoapsis() {
            return axis * (1 + eccentricity);
        }
    }
}
