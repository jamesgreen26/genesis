package shipwrights.genesis.compat.vs;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.HashMap;
import java.util.function.BooleanSupplier;
import org.joml.Vector3d;
import shipwrights.genesis.network.NavigationScene;
import shipwrights.genesis.network.NavigationScene.Kind;
import shipwrights.genesis.network.NavigationScene.Pip;
import shipwrights.genesis.network.NavigationScene.Trace;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.orbit.*;

record NavigationSurvey(NavigationSeed seed, NavigationView view, String target, double elapsed, List<Vessel> ships,
        Map<String, Kind> bodies, Map<String, Track> periods) {
    record Track(double seconds, boolean circular, double maxRadius) {}
    record Vessel(long id, StateVector active, CoastLedger.Group group, CoastLedger.Member member, long game,
            Optional<String> owner) {
        Vessel(long id, StateVector active, CoastLedger.Group group, CoastLedger.Member member, long game) {
            this(id, active, group, member, game, group == null ? Optional.empty() : group.arc().primary());
        }
        StateVector at(NavigationSeed seed, CelestialOrbitalSnapshot model, BooleanSupplier stop) {
            if (active != null || group == null || member == null) return active;
            var g = group;
            if (g.problem() != null || g.cycling() != seed.cycling()) return null;
            var epoch = g.arc().epoch();
            double span = seed.cycling() ? seed.sky().since(epoch) : (game - g.game()) / 20d;
            if (span < 0 || span > 10 || Math.abs(span - (game - g.game()) / 20d) > .2) return null;
            var motion = new ClockedMotion(model, epoch, seed.cycling() ? 1 : 0);
            StateVector global;
            if (g.arc().contact() != null)
                global = OrbitalFrame.global(g.arc().relative(), g.arc().primary(), motion, epoch.plus(span));
            else {
                var rel = OrbitalFrame.relative(g.global(), g.arc().primary(), motion, epoch);
                var result = PatchedConicPropagator.advance(model.system().expandedArrivals(g.radius()), motion,
                        g.arc().primary(), rel, epoch, epoch.plus(span), 64, stop, null);
                if (result.status() != PatchedConicPropagator.Status.COMPLETE) return null;
                global = OrbitalFrame.global(result.state(), result.primary(), motion, result.epoch());
            }
            var turn = CoastTracking.rotation(g.members().get(0).spin(), g.arc().contact() == null ? span : 0);
            return new StateVector(turn.transform(member.offset(), new Vector3d()).add(global.position()),
                    turn.transform(member.residual(), new Vector3d()).add(global.velocity()));
        }
    }
    NavigationScene build(CelestialOrbitalSnapshot model, BooleanSupplier stop) {
        var motion = new ClockedMotion(model, seed.sky(), seed.cycling() ? 1 : 0);
        var own = OrbitalFrame.global(seed.relative(), seed.primary(), motion, seed.sky());
        String type = "Inertial";
        double pe = Double.NaN, ap = Double.NaN;
        if (seed.primary().isPresent()) try {
                var elements = OrbitalElements.of(model.system().body(seed.primary().get()).mu(), seed.relative());
                type = elements.type().name();
                pe = elements.periapsis();
                ap = elements.type() == OrbitalElements.Type.CIRCULAR ? Double.NaN
                                                                      : elements.apoapsis().orElse(Double.NaN);
                if (Double.isFinite(ap) && (ap - pe) / (ap + pe) <= .025) {
                    type = "CIRCULAR";
                    pe = (ap + pe) * .5;
                    ap = Double.NaN;
                }
            } catch (IllegalArgumentException ignored) {
                type = "Undefined";
            }
        var pips = new ArrayList<Pip>();
        StateVector relative = null;
        for (var entry : bodies.entrySet()) {
            if (stop.getAsBoolean()) break;
            var id = entry.getKey();
            var state = new StateVector(motion.position(id, seed.sky()), motion.velocity(id, seed.sky()));
            if (id.equals(target)) relative = difference(state, own);
            if (pips.size() < 16 || id.equals(target)) add(pips, id, entry.getValue(), state, motion);
        }
        var states = new HashMap<Long, StateVector>();
        for (var vessel : ships) {
            if (stop.getAsBoolean()) break;
            var state = vessel.at(seed, model, stop);
            if (state == null) continue;
            states.put(vessel.id(), state);
            String id = "#" + vessel.id();
            if (id.equals(target)) relative = difference(state, own);
            add(pips, id, vessel.group() == null ? Kind.SHIP : Kind.COAST, state, motion);
        }
        pips.sort(Comparator.comparing((Pip p) -> !p.id().equals(target)));
        return new NavigationScene(view.zoom(), (int) (view.radius() * 2), target, type, pe, ap, relative,
                List.copyOf(pips), elapsed, tracks(model, motion, stop, pips, states),
                seed.primary().map(id -> model.system().body(id).soi()).orElse(0d));
    }
    private List<Trace> tracks(CelestialOrbitalSnapshot model, CelestialMotion motion, BooleanSupplier stop,
            List<Pip> pips, Map<Long, StateVector> states) {
        var traces = new ArrayList<Trace>();
        for (var vessel : ships) {
            var state = states.get(vessel.id());
            int pip = index(pips, "#" + vessel.id());
            if (state == null || pip < 0 || stop.getAsBoolean() || traces.size() >= 32) continue;
            var owner = vessel.owner();
            var t = seed.sky();
            var initial = OrbitalFrame.relative(state, owner, motion, t);
            double a = model.system().accelerationBound(motion, t, t.plus(120));
            double speed = state.velocity().length() + a * 120
                    + view.centre()
                              .map(id
                                      -> motion.relativeSpeedBound(
                                              id, Optional.empty(), seed.sky(), seed.sky().plus(120)))
                              .orElse(0d);
            double cameraA = view.centre()
                                     .map(id
                                             -> motion.relativeAccelerationBound(
                                                     id, Optional.empty(), seed.sky(), seed.sky().plus(120)))
                                     .orElse(0d);
            double dt = Math.min(10, view.step(a + cameraA, speed));
            if (!(dt > 0 && Double.isFinite(dt))) continue;
            var sys = model.system();
            for (int n = 0; n < 12 && traces.size() < 32 && !stop.getAsBoolean(); n++) {
                var q = view.position(OrbitalFrame.global(initial, owner, motion, t).position(), motion, t)
                                .div(view.range());
                if (q.lengthSquared() > 1 || !q.isFinite()) break;
                traces.add(trace(pip, n == 0, q));
                var end = t.plus(dt);
                var next = PatchedConicPropagator.advance(sys, motion, owner, initial, t, end, 16, stop, null);
                if (next.status() != PatchedConicPropagator.Status.COMPLETE || !next.events().isEmpty()) break;
                t = end;
                initial = next.state();
            }
        }
        for (var entry : periods.entrySet()) {
            if (stop.getAsBoolean()) break;
            var body = model.system().body(entry.getKey());
            var parent = body.parent();
            if (parent.isEmpty() || view.zoom() != NavigationView.Zoom.SYSTEM && !parent.equals(view.centre()))
                continue;
            var epoch = seed.sky();
            double period = entry.getValue().seconds();
            var end = epoch.plus(period);
            var centre = new Vector3d(model.position(parent.get(), epoch)).sub(view.anchor().position());
            view.centre().ifPresent(id -> centre.sub(model.position(id, epoch)));
            double minimumRange = Math.max(0, centre.length() - entry.getValue().maxRadius());
            double dt = view.step(model.relativeAccelerationBound(body.id(), parent, epoch, end),
                    model.relativeSpeedBound(body.id(), parent, epoch, end), minimumRange);
            int segments = Math.max(12, (int) Math.ceil(period / dt));
            if (entry.getValue().circular() && parent.equals(view.centre())
                    && view.zoom() != NavigationView.Zoom.LOCAL) {
                double radius = view.position(model.position(body.id(), epoch), motion, epoch).length() / view.range()
                        * view.radius();
                if (radius > 0)
                    segments = Math.max(12, (int) Math.ceil(Math.PI / Math.acos(1 - Math.min(1, 1 / (256 * radius)))));
            }
            if (segments >= 96 || traces.size() + segments + 1 > 96) continue;
            boolean start = true;
            for (int i = 0; i <= segments; i++) {
                if (stop.getAsBoolean()) return traces;
                var t = epoch.plus(period * i / segments);
                var position = new Vector3d(model.position(body.id(), t))
                                       .sub(model.position(parent.get(), t))
                                       .add(model.position(parent.get(), epoch));
                var p = view.position(position, motion, epoch).div(view.range());
                if (p.lengthSquared() > 1 || !p.isFinite()) {
                    start = true;
                    continue;
                }
                traces.add(trace(index(pips, entry.getKey()), start, p));
                start = false;
            }
        }
        return traces;
    }
    private static int index(List<Pip> pips, String id) {
        for (int i = 0; i < pips.size(); i++)
            if (pips.get(i).id().equals(id)) return i;
        return -1;
    }
    private static Trace trace(int pip, boolean start, Vector3d p) {
        return new Trace(pip, start, (short) Math.round(p.x * 32767), (short) Math.round(p.y * 32767),
                (short) Math.round(p.z * 32767));
    }
    private void add(List<Pip> pips, String id, Kind kind, StateVector s, CelestialMotion motion) {
        var p = view.position(s.position(), motion, seed.sky()).div(view.range());
        if (p.lengthSquared() > 1.000001 || !p.isFinite() || pips.size() >= 24) return;
        pips.add(new Pip(id, kind, (float) p.x, (float) p.y, (float) p.z));
    }
    private static StateVector difference(StateVector a, StateVector b) {
        return new StateVector(
                a.position().sub(b.position(), new Vector3d()), a.velocity().sub(b.velocity(), new Vector3d()));
    }
}
