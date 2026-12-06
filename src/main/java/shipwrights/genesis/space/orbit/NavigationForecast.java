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
    public enum End {
        HORIZON,
        PERIOD,
        CONTACT,
        POINTS,
        EVENTS,
        EVALUATIONS,
        SEARCH,
        COMPUTE,
        PACKET,
        PRECISION,
        UNCERTAIN
    }
    public record Preview(int point, boolean start, short x, short y, short z) {}
    public record Path(List<Point> points, List<Marker> markers, End end, List<Preview> previews) {
        public Path(List<Point> points, List<Marker> markers, End end) {
            this(points, markers, end, List.of());
        }
        public Path(List<Point> points, List<Marker> markers, boolean truncated) {
            this(points, markers, truncated ? End.UNCERTAIN : End.HORIZON);
        }
        public boolean truncated() {
            return end != End.HORIZON && end != End.PERIOD && end != End.CONTACT;
        }
        public Path {
            points = List.copyOf(points);
            markers = List.copyOf(markers);
            previews = List.copyOf(previews);
        }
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
            var q = w == 0 ? new Quaterniond(attitude)
                           : new Quaterniond().rotationAxis(w * dt, spin.x / w, spin.y / w, spin.z / w).mul(attitude);
            return new OBB(bounds, q, q.transform(offset, new Vector3d()).add(centre));
        }

        double radius() {
            return offset.length() + at(0, new Vector3d()).boundingSphereRadius();
        }
        double angularSpeed() {
            return spin.length() * radius();
        }
    }

    public record Destination(String body, Shape cube) {}

    record Contact(String id, double lo, double hi) {}

    static final class Arrivals {
        private final List<Contact> hits = new ArrayList<>();
        private double uncertain = Double.POSITIVE_INFINITY;
        private double limit;

        Arrivals(double duration) {
            limit = duration;
        }
        double limit() {
            return Math.min(limit, uncertain);
        }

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
                if (first == null || hit.lo < first.lo || hit.lo == first.lo && hit.id.compareTo(first.id) < 0)
                    first = hit;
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
        boolean withheld() {
            return !hits.isEmpty() || Double.isFinite(uncertain);
        }
    }

    private static double boundPeriapsis(StateVector state, double mu) {
        var r = state.position();
        var v = state.velocity();
        double rr = 0, vv = 0, h2 = 0;
        for (int i = 0; i < 3; i++) {
            rr = Math.nextUp(rr + Math.nextUp(r.get(i) * r.get(i)));
            vv = Math.nextUp(vv + Math.nextUp(v.get(i) * v.get(i)));
            int j = (i + 1) % 3, k = (i + 2) % 3;
            double x = r.get(j) * v.get(k), y = r.get(k) * v.get(j);
            double lo = Math.nextDown(Math.nextDown(x) - Math.nextUp(y));
            double hi = Math.nextUp(Math.nextUp(x) - Math.nextDown(y));
            double h = Math.max(0, Math.max(lo, -hi));
            h2 = Math.max(0, Math.nextDown(h2 + Math.nextDown(h * h)));
        }
        double alpha = Math.nextDown(Math.nextDown(2 / Math.nextUp(Math.sqrt(rr))) - Math.nextUp(vv / mu));
        if (!(alpha > 0)) return 0;
        double p = Math.nextDown(h2 / mu);
        double e = Math.nextUp(Math.sqrt(Math.max(0, Math.nextUp(1 - Math.nextDown(alpha * p)))));
        double lower = Math.nextDown(p / Math.nextUp(1 + e));
        return Double.isFinite(lower) ? Math.max(0, lower) : 0;
    }

    private static Preview preview(int point, boolean start, Vector3d p) {
        return new Preview(point, start, (short) Math.round(p.x * 32767), (short) Math.round(p.y * 32767),
                (short) Math.round(p.z * 32767));
    }

    private NavigationForecast() {}

    public static Path predict(OrbitalSystem system, CelestialMotion source, NavigationSeed seed, Shape hull,
            List<Destination> destinations, double range, BooleanSupplier cancelled) {
        var view = new NavigationView(NavigationView.Zoom.PRIMARY, seed.primary(),
                new StateVector(new Vector3d(), new Vector3d()), range, 1.5);
        return predict(system, source, seed, hull, destinations, view, cancelled);
    }

    public static Path predict(OrbitalSystem system, CelestialMotion source, NavigationSeed seed, Shape hull,
            List<Destination> destinations, NavigationView view, BooleanSupplier cancelled) {
        double range = view.range();
        if (!(range > 0 && Double.isFinite(range)) || destinations.size() > 64 || system.bodies().size() > 64)
            return new Path(List.of(), List.of(), true);
        var start = seed.sky();
        var motion = new ClockedMotion(source, start, seed.cycling() ? 1 : 0);
        var points = new ArrayList<Point>();
        var markers = new ArrayList<Marker>();
        var previews = new ArrayList<Preview>();
        int[] remaining = {2048};
        var active = system.activeTravel(ARRIVAL_MARGIN);
        var initial = view.position(
                OrbitalFrame.global(seed.relative(), seed.primary(), motion, start).position(), motion, start);
        points.add(new Point(0, initial.x(), initial.y(), initial.z()));
        double duration = HORIZON;
        if (seed.primary().isPresent()) try {
                duration = Math.min(duration,
                        OrbitalElements.of(active.body(seed.primary().get()).mu(), seed.relative())
                                .period()
                                .orElse(duration));
            } catch (IllegalArgumentException ignored) {
            }
        End[] reason = {duration < HORIZON ? End.PERIOD : End.HORIZON};
        PatchedConicPropagator.Result result;
        try {
            result = PatchedConicPropagator.advance(active, motion, seed.primary(), seed.relative(), start,
                    start.plus(duration), 2048, cancelled, (owner, from, state, to, event) -> {
                        if (cancelled.getAsBoolean()) {
                            reason[0] = End.COMPUTE;
                            return false;
                        }
                        if (markers.size() == MAX_EVENTS) {
                            reason[0] = End.EVENTS;
                            return false;
                        }
                        var body = owner.map(active::body).orElse(null);
                        var arc = new EventFinder.Trajectory(body == null ? 0 : body.mu(), state);
                        DoubleFunction<StateVector> global = t -> {
                            if (--remaining[0] < 0 || cancelled.getAsBoolean()) {
                                reason[0] = remaining[0] < 0 ? End.EVALUATIONS : End.COMPUTE;
                                throw new CancellationException();
                            }
                            return OrbitalFrame.global(arc.at(t), owner, motion, from.plus(t));
                        };
                        double span = to.since(from), end = span;
                        double peri = body == null ? 0 : boundPeriapsis(state, body.mu());
                        double floor = body == null ? 1 : Math.max(body.minimumRadius(), peri);
                        double a = body == null ? 0 : Math.nextUp(body.mu() / Math.nextDown(floor * floor));
                        double frameA =
                                owner.map(id -> motion.relativeAccelerationBound(id, Optional.empty(), from, to))
                                        .orElse(0d);
                        var origin = global.apply(0);
                        var arrivals = new Arrivals(span);
                        for (var destination : destinations) {
                            var id = destination.body();
                            double window = arrivals.limit();
                            double v = origin.velocity().length() + (a + frameA) * window
                                    + motion.relativeSpeedBound(id, Optional.empty(), from, from.plus(window));
                            double distance = origin.position().distance(motion.position(id, from));
                            if (distance > hull.radius() + destination.cube().radius() + ARRIVAL_MARGIN + v * window)
                                continue;
                            double reach = (v + hull.angularSpeed() + destination.cube().angularSpeed()) * window;
                            var contact = TravelSweep.arrival(t
                                    -> hull.at(from.since(start) + t * window, global.apply(t * window).position()),
                                    t
                                    -> destination.cube().at(
                                            from.since(start) + t * window, motion.position(id, from.plus(t * window))),
                                    reach, ARRIVAL_MARGIN, 512);
                            arrivals.add(id, contact, window);
                        }
                        var hit = arrivals.first();
                        end = hit == null ? arrivals.certifiedThrough() : hit.hi();
                        double cameraA =
                                view.centre()
                                        .map(id -> motion.relativeAccelerationBound(id, Optional.empty(), from, to))
                                        .orElse(0d);
                        double curvature = a + (owner.equals(view.centre()) ? 0 : frameA + cameraA);
                        double speed = origin.velocity().length()
                                + view.centre()
                                          .map(id -> motion.relativeSpeedBound(id, Optional.empty(), from, to))
                                          .orElse(0d)
                                + curvature * span;
                        if (peri > 0 && owner.equals(view.centre()))
                            speed = Math.nextUp(Math.sqrt(Math.nextUp(2 * body.mu() / peri)));
                        double minRange =
                                owner.equals(view.centre()) ? Math.max(0, peri - view.anchor().position().length()) : 0;
                        double maxDt = view.step(curvature, speed, minRange);
                        if (!(maxDt > 0)) {
                            reason[0] = End.PRECISION;
                            return false;
                        }
                        boolean future = !markers.isEmpty() && owner.isPresent() && !owner.equals(view.centre());
                        boolean restart = true;
                        Vector3dc previewOrigin = future ? motion.position(owner.orElseThrow(), start) : null;
                        if (future) {
                            double previewSpeed = state.velocity().length() + a * span;
                            maxDt = Math.min(maxDt, view.step(a, previewSpeed));
                            var local = view.position(new Vector3d(previewOrigin).add(state.position()), motion, start)
                                                .div(range);
                            if (points.size() + previews.size() < MAX_POINTS && local.lengthSquared() <= 1) {
                                previews.add(preview(points.size() - 1, true, local));
                                restart = false;
                            }
                        }
                        for (double t = 0; t < end;) {
                            if (points.size() + previews.size() >= MAX_POINTS) {
                                reason[0] = End.POINTS;
                                return false;
                            }
                            double next = Math.min(end, t + maxDt);
                            if (next <= t) {
                                reason[0] = End.PRECISION;
                                return false;
                            }
                            t = next;
                            var globalPosition = global.apply(t).position();
                            var p = view.position(globalPosition, motion, from.plus(t));
                            points.add(new Point(from.since(start) + t, p.x(), p.y(), p.z()));
                            if (future) {
                                var local = new Vector3d(globalPosition)
                                                    .sub(motion.position(owner.orElseThrow(), from.plus(t)))
                                                    .add(previewOrigin);
                                var q = view.position(local, motion, start).div(range);
                                if (q.lengthSquared() <= 1 && points.size() + previews.size() < MAX_POINTS) {
                                    previews.add(preview(points.size() - 1, restart, q));
                                    restart = false;
                                } else
                                    restart = true;
                            }
                        }
                        if (hit != null) {
                            markers.add(new Marker(points.size() - 1, EventFinder.Kind.ARRIVAL, hit.id()));
                            reason[0] = End.CONTACT;
                            return false;
                        }
                        if (arrivals.withheld()) {
                            reason[0] = End.UNCERTAIN;
                            return false;
                        }
                        if (event != null) markers.add(new Marker(points.size() - 1, event.kind(), event.body()));
                        return true;
                    });
        } catch (CancellationException ex) {
            return new Path(points, markers, reason[0], previews);
        } catch (ArithmeticException ex) {
            return new Path(points, markers, End.PRECISION, previews);
        }
        if (reason[0] == End.HORIZON || reason[0] == End.PERIOD)
            reason[0] = switch (result.status()) {
                case DEFERRED -> cancelled.getAsBoolean() ? End.COMPUTE : End.SEARCH;
                case FAILURE -> End.UNCERTAIN;
                case ARRIVAL, MINIMUM_RADIUS -> End.CONTACT;
                default -> reason[0] == End.PERIOD && !markers.isEmpty() ? End.HORIZON : reason[0];
            };
        return new Path(points, markers, reason[0], previews);
    }
}
