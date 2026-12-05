package shipwrights.genesis.compat.vs;

import net.minecraft.server.level.ServerLevel;
import org.joml.Vector3d;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.OrbitingTransformProvider;
import shipwrights.genesis.space.StaticTransformProvider;
import shipwrights.genesis.space.math.OBB;
import shipwrights.genesis.space.math.TravelSweep;
import shipwrights.genesis.space.orbit.*;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.util.Optional;
import java.util.function.DoubleFunction;

final class CoastEncounter {
    record Leg(CoastArc arc, double elapsed, StateVector global) {}
    static Leg advance(ServerLevel level, CelestialOrbitalSnapshot model, CoastLedger.Group group, CoastArc source,
            ClockedMotion motion, double dt) {
        var start = source.epoch();
        var target = start.plus(dt);
        var outer = source.advance(model.system().expandedArrivals(group.radius()), motion, target, group.radius());
        if (outer.contact() == null || source.contact() != null
                || model.system().body(outer.contact()).arrivalRadius().isEmpty())
            return new Leg(
                    outer, outer.contact() == null ? dt : outer.epoch().since(start), outer.global(motion, target));
        var inner = model.system().activeTravel(CelestialTravel.ARRIVAL_DISTANCE);
        DoubleFunction<CoastArc> arcAt = t -> source.advance(inner, motion, start.plus(t * dt), 0);
        var registry = level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        double first = Double.POSITIVE_INFINITY;
        String hit = null;
        var initial = source.global(motion, start);
        double span = Math.abs(dt);
        double acceleration = inner.accelerationBound(motion, start, target);
        for (var dest : CelestialTravel.destinations(level, CelestialOrbitalSnapshot.time(start))) {
            var id = dest.id().toString();
            double cubeRadius = dest.celestial().size() * Math.sqrt(3) / 2;
            double speed = motion.relativeSpeedBound(id, Optional.empty(), start, target);
            double reach = (initial.velocity().length() + acceleration * span + speed) * span;
            if (initial.position().distance(dest.placement().position())
                    > reach + cubeRadius + group.radius() + CelestialTravel.ARRIVAL_DISTANCE)
                continue;
            var provider = dest.celestial().transformProvider();
            if (!(provider instanceof StaticTransformProvider || provider instanceof OrbitingTransformProvider))
                throw new IllegalStateException("Uncertified coasting arrival spin");
            double spin = provider.getAngularVelocity(registry, CelestialOrbitalSnapshot.time(start)).length()
                    * motion.rate();
            DoubleFunction<OBB> planet = t
                    -> CelestialTravel.Placement
                               .of(dest.celestial(), registry,
                                       CelestialOrbitalSnapshot.time(start.plus(t * dt * motion.rate())))
                               .obb();
            for (var member : group.members()) {
                var ship = VSGameUtilsKt.getShipObjectWorld(level).getAllShips().getById(member.id());
                if (ship == null || ship.getShipAABB() == null)
                    throw new IllegalStateException("Missing coast arrival geometry");
                var shape = TravelHistory.Shape.of(ship);
                DoubleFunction<OBB> hull = t -> {
                    var a = arcAt.apply(t);
                    var p = a.global(motion, start.plus(t * dt))
                                    .position()
                                    .add(CoastTracking.rotation(group.members().get(0).spin(), t * dt)
                                                    .transform(member.offset(), new Vector3d()),
                                            new Vector3d());
                    return shape.at(new TravelHistory.Pose(p,
                            CoastTracking.rotation(member.spin(), t * dt).mul(member.rotation()), new Vector3d(),
                            member.spin(), 0));
                };
                double angular = group.radius() * (member.spin().length() + group.members().get(0).spin().length());
                var result = TravelSweep.arrival(hull, planet, reach + span * (spin * cubeRadius + angular),
                        CelestialTravel.ARRIVAL_DISTANCE, 512);
                if (result.status() == TravelSweep.Status.UNRESOLVED)
                    throw new IllegalStateException("Unresolved coast arrival at " + id);
                if (result.status() == TravelSweep.Status.ENTRY && result.time() < first) {
                    first = result.time();
                    hit = id;
                }
            }
        }
        if (hit == null) {
            var a = arcAt.apply(1);
            if (a.contact() != null && model.system().body(a.contact()).arrivalRadius().isPresent())
                throw new IllegalStateException("Dimensional minimum radius without hull witness");
            return new Leg(a, a.contact() == null ? dt : a.epoch().since(start), a.global(motion, target));
        }
        var a = arcAt.apply(first);
        var t = start.plus(first * dt);
        var global = a.global(motion, t);
        return new Leg(
                new CoastArc(t, Optional.of(hit), OrbitalFrame.relative(global, Optional.of(hit), motion, t), hit),
                dt * first, global);
    }
    private CoastEncounter() {}
}
