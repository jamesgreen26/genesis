package shipwrights.genesis.compat.vs;

import net.minecraft.server.level.ServerLevel;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.core.impl.api.LoadedServerShipInternal;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.OrbitingTransformProvider;
import shipwrights.genesis.space.StaticTransformProvider;
import shipwrights.genesis.space.math.OBB;
import shipwrights.genesis.space.math.TravelSweep;
import shipwrights.genesis.space.orbit.OrbitalClock.Step;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.DoubleFunction;
import java.util.stream.Collectors;

record ShipEncounter(double time, double certifiedThrough, long member, CelestialTravel.Destination destination, TravelSweep.Status status,
                     Step step, Map<Long, TravelHistory.Pose> poses, OBB contact) {
    private static final Comparator<ShipEncounter> ORDER = Comparator.comparingDouble(ShipEncounter::certifiedThrough)
            .thenComparing(e -> e.status != TravelSweep.Status.UNRESOLVED)
            .thenComparing(e -> e.destination == null ? "" : e.destination.id().toString()).thenComparingLong(ShipEncounter::member);

    static ShipEncounter first(ServerLevel level, TravelHistory.Batch batch, List<LoadedServerShip> group,
                               List<CelestialTravel.Destination> destinations, boolean space, double exitHeight) {
        var frames = batch.frames();
        if (frames.size() == 1) frames = List.of(frames.get(0), frames.get(0));
        var registry = level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var snapshot = OrbitalMode.snapshot().orElseThrow();
        var ids = group.stream().map(LoadedServerShip::getId).collect(Collectors.toSet());
        for (int i = 1; i < frames.size(); i++) {
            var a = frames.get(i-1);
            var b = frames.get(i);
            boolean overflow = batch.overflow() && i == frames.size()-1;
            if (!overflow && group.stream().noneMatch(s -> a.poses().containsKey(s.getId()) || b.poses().containsKey(s.getId()))) continue;
            if (!overflow && group.stream().anyMatch(s -> discontinuity(s,a,b))) continue;
            boolean incomplete = group.stream().anyMatch(s -> !continuous(s,a,b,ids));
            ShipEncounter first = null;
            for (var ship : group) {
                var start = sample(a, ship);
                var end = sample(b, ship);
                var shape = TravelHistory.Shape.of(ship);

                double radiusBound = shape.offset().length() + shape.bounds().boundingSphereRadius();
                var oldHull = a.hulls().get(ship.getId());
                var newHull = b.hulls().get(ship.getId());
                var offset0 = oldHull == null || start.pivot() == null ? shape.offset() : oldHull.offset(start.pivot());
                var offset1 = newHull == null || end.pivot() == null ? shape.offset() : newHull.offset(end.pivot());
                DoubleFunction<OBB> hull = t -> new TravelHistory.Shape(shape.bounds(),offset0.lerp(offset1,t,new Vector3d())).at(start.between(end,t));
                double reach = Math.max(new TravelHistory.Shape(shape.bounds(),offset0).reach(start,end),
                        new TravelHistory.Shape(shape.bounds(),offset1).reach(start,end)) + offset0.distance(offset1);
                if (oldHull != null) radiusBound = Math.max(radiusBound,oldHull.radius());
                if (newHull != null) radiusBound = Math.max(radiusBound,newHull.radius());
                double duration = a == b ? 0 : a.dt();
                var chord = end.position().sub(start.position(),new Vector3d());
                double coordinateError = 64*Math.ulp(Math.max(1,Math.max(start.position().length(),end.position().length())));
                double impulse = start.velocity().distance(end.velocity())*duration;
                double discrepancy = chord.distance(start.velocity().mul(duration,new Vector3d()));
                boolean inconsistentMotion = discrepancy > impulse + coordinateError + 16*Math.ulp((float)start.velocity().length())*duration;
                var envelope = overflow ? batch.discarded().get(ship.getId()) : null;
                boolean uncertain = incomplete || overflow || start.revision() == Integer.MIN_VALUE || inconsistentMotion
                        || Math.max(start.omega().length(), end.omega().length()) * duration >= Math.PI;
                if (!space) {
                    if ((envelope == null || envelope.maxY <= exitHeight) && Math.max(start.position().y(),end.position().y()) + radiusBound <= exitHeight) continue;
                    if (uncertain) {
                        if (!incomplete && !overflow && start.revision() != Integer.MIN_VALUE) {
                            double top = Double.NEGATIVE_INFINITY;
                            for (var corner : hull.apply(0).getCorners()) top = Math.max(top,corner.y());
                            double angularReach = radiusBound * Math.max(start.omega().length(),end.omega().length())*duration;
                            double linearReach = duration * Math.max(Math.abs(start.velocity().y()),Math.abs(end.velocity().y()));
                            if (top + angularReach + linearReach + discrepancy + coordinateError < exitHeight) continue;
                        }
                        first = earlier(first,make(new TravelSweep.Result(TravelSweep.Status.UNRESOLVED,0),ship,null,hull,a,b,group));
                        continue;
                    }
                    var r = TravelSweep.departure(hull, reach, exitHeight, 512);
                    if (r.status() != TravelSweep.Status.CLEAR) first = earlier(first, make(r, ship, null, hull, a, b, group));
                    continue;
                }
                var t0 = a.clock().start();
                var t1 = b.clock().start();
                double span = t1.since(t0);
                for (var dest : destinations) {
                    var body = dest.celestial();
                    var provider = body.transformProvider();
                    double speed = span == 0 ? 0 : snapshot.relativeSpeedBound(dest.id().toString(), Optional.empty(), t0, t1);
                    double radius = Math.sqrt(3)*body.size()/2;
                    var center = provider.getPosition(registry, CelestialOrbitalSnapshot.time(t0));
                    boolean envelopeNear = false;
                    if (envelope != null) {
                        double x = Math.max(envelope.minX-center.x(), Math.max(0, center.x()-envelope.maxX));
                        double y = Math.max(envelope.minY-center.y(), Math.max(0, center.y()-envelope.maxY));
                        double z = Math.max(envelope.minZ-center.z(), Math.max(0, center.z()-envelope.maxZ));
                        envelopeNear = Math.hypot(Math.hypot(x,y),z) <= radius + CelestialTravel.ARRIVAL_DISTANCE + Math.abs(span)*speed;
                    }
                    if (!envelopeNear && start.position().distance(center) > radius + CelestialTravel.ARRIVAL_DISTANCE + radiusBound + reach + Math.abs(span)*speed) continue;
                    double spin = span == 0 ? 0 : provider instanceof StaticTransformProvider || provider instanceof OrbitingTransformProvider
                            ? provider.getAngularVelocity(registry, CelestialOrbitalSnapshot.time(t0)).length() : Double.POSITIVE_INFINITY;
                    DoubleFunction<OBB> planet = t -> CelestialTravel.Placement.of(body, registry, CelestialOrbitalSnapshot.time(t0.plus(t*span))).obb();
                    double planetReach = Math.abs(span)*(speed + spin*radius);
                    if (uncertain) {
                        double gap = planet.apply(0).closestPointTo(start.position()).distance(start.position()) - radiusBound - CelestialTravel.ARRIVAL_DISTANCE;
                        if (!envelopeNear && gap > start.position().distance(end.position()) + planetReach) continue;
                        first = earlier(first,make(new TravelSweep.Result(TravelSweep.Status.UNRESOLVED,0),ship,dest,hull,a,b,group));
                        continue;
                    }
                    var r = TravelSweep.arrival(hull, planet, reach + planetReach, CelestialTravel.ARRIVAL_DISTANCE, 512);
                    if (r.status() == TravelSweep.Status.CLEAR) continue;
                    var at = CelestialTravel.Placement.of(body, registry, CelestialOrbitalSnapshot.time(t0.plus(r.time()*span)));
                    first = earlier(first, make(r, ship, new CelestialTravel.Destination(dest.id(), dest.level(), body, at), hull, a, b, group));
                }
            }
            if (first != null) return first;
        }
        return null;
    }

    private static TravelHistory.Pose sample(TravelHistory.Frame frame, LoadedServerShip ship) {
        var result = frame.poses().get(ship.getId());
        if (result != null) return result;
        var transform = ship.getTransform();
        return new TravelHistory.Pose(transform.getPositionInWorld(),transform.getShipToWorldRotation(),ship.getVelocity(),ship.getOmega(),Integer.MIN_VALUE);
    }

    private static boolean discontinuity(LoadedServerShip ship, TravelHistory.Frame a, TravelHistory.Frame b) {
        var x = a.poses().get(ship.getId());
        var y = b.poses().get(ship.getId());
        if (x != null && y != null && x.revision() != y.revision()) return true;
        if (ship instanceof LoadedServerShipInternal internal && y != null && y.revision() != 0 && y.revision() != Integer.MIN_VALUE
                && y.revision() != internal.getShipTeleportId()) return true;
        var first = a.hulls().get(ship.getId());
        var last = b.hulls().get(ship.getId());
        if (ship instanceof LoadedServerShipInternal internal && last != null && last.revision() != internal.getShipTeleportId()) return true;
        return first != null && last != null && first.revision() != last.revision();
    }

    private static boolean continuous(LoadedServerShip ship, TravelHistory.Frame a, TravelHistory.Frame b, Set<Long> ids) {
        var x = a.poses().get(ship.getId());
        var y = b.poses().get(ship.getId());
        var hull = a.hulls().get(ship.getId());
        return hull != null && hull.sameGeometry(b.hulls().get(ship.getId())) && hull.sameGeometry(TravelHistory.Hull.of(ship, ids)) && x != null && y != null && hull.certifies(x.pivot()) && b.hulls().get(ship.getId()).certifies(y.pivot()) && x.revision() == y.revision() && ship.getShipAABB() != null
                && ship instanceof LoadedServerShipInternal internal && (y.revision() == 0 || y.revision() == internal.getShipTeleportId());
    }

    private static ShipEncounter earlier(ShipEncounter a, ShipEncounter b) { return a == null || ORDER.compare(b,a)<0 ? b : a; }

    private static ShipEncounter make(TravelSweep.Result r, LoadedServerShip member, CelestialTravel.Destination dest, DoubleFunction<OBB> hull,
                                      TravelHistory.Frame a, TravelHistory.Frame b, List<LoadedServerShip> group) {
        var poses = new HashMap<Long, TravelHistory.Pose>();
        for (var s : group) poses.put(s.getId(), sample(a,s).between(sample(b,s),r.time()));
        var t = a.clock().start().plus(r.time()*b.clock().start().since(a.clock().start()));
        return new ShipEncounter(r.time(),r.certifiedThrough(), member.getId(), dest, r.status(), new Step(t,t,r.time() == 1 ? b.clock().rate() : a.clock().rate()), poses, hull.apply(r.time()));
    }
}
