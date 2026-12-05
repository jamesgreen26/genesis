package shipwrights.genesis.space.orbit;

import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.primitives.AABBd;
import shipwrights.genesis.space.math.OBB;
import shipwrights.genesis.space.math.TravelSweep;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleFunction;

public final class NavigationForecast {
    public static final int MAX_POINTS = 256, MAX_EVENTS = 8;
    public static final double HORIZON = 1200, ARRIVAL_MARGIN = 32;

    public record Point(double time, double x, double y, double z) {}
    public record Marker(int point, EventFinder.Kind kind, String body) {}
    public record Path(List<Point> points, List<Marker> markers, boolean truncated) {
        public Path { points = List.copyOf(points); markers = List.copyOf(markers); }
    }

    public static final class Shape {
        private final AABBd bounds;
        private final Quaterniond attitude;
        private final Vector3d offset, spin;

        public Shape(OBB box, Vector3dc localOffset, Quaterniondc attitude, Vector3dc spin) {
            bounds = new AABBd(box.localAabb());
            this.attitude = new Quaterniond(attitude);
            this.offset = new Vector3d(localOffset);
            this.spin = new Vector3d(spin);
        }

        OBB at(double dt, Vector3dc centre) {
            double w = spin.length();
            var q = w == 0 ? new Quaterniond(attitude) : new Quaterniond().rotationAxis(w * dt, spin.x/w, spin.y/w, spin.z/w).mul(attitude);
            return new OBB(bounds, q, q.transform(offset, new Vector3d()).add(centre));
        }

        double radius() { return offset.length() + at(0, new Vector3d()).boundingSphereRadius(); }
        double angularSpeed() { return spin.length() * radius(); }
    }

    public record Destination(String body, Shape cube) {}

    record Contact(String id, double lo, double hi) {}

    static final class Arrivals {
        private final List<Contact> hits = new ArrayList<>();
        private double uncertain = Double.POSITIVE_INFINITY;
        private double limit;

        Arrivals(double duration) { limit = duration; }
        double limit() { return Math.min(limit, uncertain); }

        void add(String id, TravelSweep.Result result, double window) {
            double lo = window * result.certifiedThrough(), hi = window * result.time();
            if (result.status() == TravelSweep.Status.CLEAR) return;
            if (result.status() == TravelSweep.Status.UNRESOLVED || hi - lo > .05) {
                uncertain = Math.min(uncertain, lo);
                return;
            }
            hits.add(new Contact(id, lo, hi));
            limit = Math.min(limit, hi);
        }

        Contact first() {
            Contact first = null;
            for (var hit : hits) {
                if (hit.lo > limit) continue;
                if (first == null || hit.lo < first.lo || hit.lo == first.lo && hit.id.compareTo(first.id) < 0) first = hit;
            }
            if (first == null || uncertain <= first.hi) return null;
            for (var hit : hits) {
                if (hit != first && hit.lo < first.hi && (hit.lo != first.lo || hit.hi != first.hi)) return null;
            }
            return first;
        }

        double certifiedThrough() {
            double prefix = limit();
            for (var hit : hits) prefix = Math.min(prefix, hit.lo);
            return prefix;
        }
        boolean withheld() { return !hits.isEmpty() || Double.isFinite(uncertain); }
    }

    private NavigationForecast() {}

    public static Path predict(OrbitalSystem system, CelestialMotion source, NavigationSeed seed, Shape hull,
                               List<Destination> destinations, double range, BooleanSupplier cancelled) {
        if (!(range > 0 && Double.isFinite(range)) || destinations.size() > 64 || system.bodies().size() > 64)
            return new Path(List.of(), List.of(), true);
        var start = seed.sky();
        var motion = new ClockedMotion(source, start, seed.cycling() ? 1 : 0);
        var points = new ArrayList<Point>();
        var markers = new ArrayList<Marker>();
        int[] remaining = {2048};
        var active = system.activeTravel(ARRIVAL_MARGIN);
        var initial = seed.relative().position();
        points.add(new Point(0, initial.x(), initial.y(), initial.z()));
        boolean[] terminal = {false};
        PatchedConicPropagator.Result result;
        try {
            result = PatchedConicPropagator.advance(active, motion, seed.primary(), seed.relative(), start, start.plus(HORIZON), 2048, cancelled,
                    (owner, from, state, to, event) -> {
                if (cancelled.getAsBoolean() || markers.size() == MAX_EVENTS) return false;
                var body = owner.map(active::body).orElse(null);
                var arc = new EventFinder.Trajectory(body == null ? 0 : body.mu(), state);
                DoubleFunction<StateVector> global = t -> {
                    if (--remaining[0] < 0 || cancelled.getAsBoolean()) throw new CancellationException();
                    return OrbitalFrame.global(arc.at(t), owner, motion, from.plus(t));
                };
                double span = to.since(from), end = span;
                double a = body == null ? 0 : body.mu() / (body.minimumRadius() * body.minimumRadius());
                double frameA = owner.map(id -> motion.relativeAccelerationBound(id, Optional.empty(), from, to)).orElse(0d);
                var origin = global.apply(0);
                var arrivals = new Arrivals(span);
                for (var destination : destinations) {
                    var id = destination.body();
                    double window = arrivals.limit();
                    double v = origin.velocity().length() + (a + frameA) * window + motion.relativeSpeedBound(id, Optional.empty(), from, from.plus(window));
                    double distance = origin.position().distance(motion.position(id, from));
                    if (distance > hull.radius() + destination.cube().radius() + ARRIVAL_MARGIN + v * window) continue;
                    double reach = (v + hull.angularSpeed() + destination.cube().angularSpeed()) * window;
                    var contact = TravelSweep.arrival(t -> hull.at(from.since(start) + t * window, global.apply(t * window).position()),
                            t -> destination.cube().at(from.since(start) + t * window, motion.position(id, from.plus(t * window))), reach, ARRIVAL_MARGIN, 512);
                    arrivals.add(id, contact, window);
                }
                var hit = arrivals.first();
                end = hit == null ? arrivals.certifiedThrough() : hit.hi();
                double cameraA = seed.primary().map(id -> motion.relativeAccelerationBound(id, Optional.empty(), from, to)).orElse(0d);
                double curvature = a + (owner.equals(seed.primary()) ? 0 : frameA + cameraA);
                double maxDt = curvature == 0 ? Double.POSITIVE_INFINITY : Math.sqrt(8 * range / (1.5 * 256 * curvature));
                if (!(maxDt > 0)) return false;
                for (double t = 0; t < end;) {
                    if (points.size() == MAX_POINTS) return false;
                    double next = Math.min(end, t + maxDt);
                    if (next <= t) return false;
                    t = next;
                    var p = OrbitalFrame.relative(global.apply(t), seed.primary(), motion, from.plus(t)).position();
                    points.add(new Point(from.since(start) + t, p.x(), p.y(), p.z()));
                }
                if (hit != null) {
                    markers.add(new Marker(points.size()-1, EventFinder.Kind.ARRIVAL, hit.id()));
                    terminal[0] = true;
                    return false;
                }
                if (arrivals.withheld()) return false;
                if (event != null) markers.add(new Marker(points.size()-1, event.kind(), event.body()));
                return true;
            });
        } catch (CancellationException | ArithmeticException ex) {
            return new Path(points, markers, true);
        }
        return new Path(points, markers, !terminal[0] && (result.status() == PatchedConicPropagator.Status.DEFERRED || result.status() == PatchedConicPropagator.Status.FAILURE));
    }
}
