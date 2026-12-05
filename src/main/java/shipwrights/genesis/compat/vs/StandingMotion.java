package shipwrights.genesis.compat.vs;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider;
import shipwrights.genesis.space.orbit.TravelFrame;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.util.Collection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.WeakHashMap;

final class StandingMotion {
    private record Foot(ServerLevel level, long tick, long ship, Vector3dc local) {}
    private final WeakHashMap<Entity, Foot> last = new WeakHashMap<>();

    private final WeakHashMap<Entity, Long> reset = new WeakHashMap<>();

    synchronized Iterable<? extends Entity> candidates(Iterable<? extends Entity> entities) {
        reset.entrySet().removeIf(e -> e.getKey().isRemoved() || e.getKey().level().getGameTime() != e.getValue());
        if (reset.isEmpty()) return entities;
        boolean filtered = false;
        var result = new ArrayList<Entity>();
        for (var entity : entities) {
            var tick = reset.remove(entity);
            if (tick == null) result.add(entity); else filtered = true;
        }
        return filtered ? result : entities;
    }

    synchronized void reset(Entity entity, LoadedServerShip ship) {
        if (entity instanceof IEntityDraggingInformationProvider dragged) {
            dragged.vs$dragImmediately(ship);
            dragged.getDraggingInformation().setShouldImpulseMovement(false);
            dragged.getDraggingInformation().setAddedMovementLastTick(new Vector3d());
            reset.put(entity, entity.level().getGameTime());
            last.remove(entity);
        }
    }

    void observe(ServerLevel level, Collection<LoadedServerShip> members) { observe(level,members,level.getGameTime()); }

    void observe(ServerLevel level, Collection<LoadedServerShip> members, long tick) {
        var ships = new HashMap<Long, LoadedServerShip>();
        members.forEach(s -> ships.put(s.getId(), s));
        for (var e : level.getAllEntities()) {
            if (e.isPassenger() || !(e instanceof Player || e.getControllingPassenger() instanceof Player)) continue;
            var support = ships.get(VsCompat.shipStoodOn(e));
            if (support == null) last.remove(e);
            else last.put(e, new Foot(level, tick, support.getId(), support.getWorldToShip().transformPosition(new Vector3d(e.getX(),e.getY(),e.getZ()))));
        }
    }

    Vector3d relative(Entity e, LoadedServerShip ship) {
        var foot = last.get(e);
        if (foot != null && foot.level == e.level() && foot.tick + 1 == e.level().getGameTime() && foot.ship == ship.getId()) {
            var local = ship.getWorldToShip().transformPosition(new Vector3d(e.getX(),e.getY(),e.getZ()));
            return ship.getShipToWorld().transformDirection(local.sub(foot.local)).mul(20);
        }
        var v = e.getDeltaMovement();
        return new Vector3d(v.x,v.y,v.z).mul(20);
    }

    static Vector3d pointVelocity(TravelHistory.Pose pose, Vector3dc point) {
        return pose.omega().cross(point.sub(pose.position(), new Vector3d()), new Vector3d()).add(pose.velocity());
    }

    void carry(Entity e, LoadedServerShip ship, ServerLevel to, TravelHistory.Pose src, Vector3dc srcPoint,
                      Vector3dc target, Vector3dc relative, Quaterniondc rotation, TravelFrame frame, boolean launch) {
        var absolute = pointVelocity(src, srcPoint).add(relative);
        var converted = launch ? frame.launchVelocity(rotation, target, absolute) : frame.landVelocity(rotation, srcPoint, absolute);
        var t = ship.getTransform();
        var supported = ship.getOmega().cross(target.sub(t.getPositionInWorld(), new Vector3d()), new Vector3d()).add(ship.getVelocity());
        converted.sub(supported).div(20);
        CelestialTravel.carry(e, to, new Vec3(target.x(),target.y(),target.z()), new Vec3(converted.x,converted.y,converted.z), rotation);
        var moved = to.getEntity(e.getUUID());
        if (moved != null) reset(moved,ship);
    }
}
