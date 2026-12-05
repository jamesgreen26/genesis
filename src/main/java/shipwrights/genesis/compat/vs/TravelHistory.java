package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.primitives.AABBd;
import org.valkyrienskies.core.api.events.PhysTickEvent;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.core.impl.api.LoadedServerShipInternal;
import org.valkyrienskies.core.internal.world.VsiPhysLevel;
import shipwrights.genesis.space.math.OBB;
import shipwrights.genesis.space.orbit.OrbitalClock.Step;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class TravelHistory {
    record Pose(Vector3dc position, Quaterniondc rotation, Vector3dc velocity, Vector3dc omega, int revision, Vector3dc pivot) {
        Pose(Vector3dc position, Quaterniondc rotation, Vector3dc velocity, Vector3dc omega, int revision) {
            this(position,rotation,velocity,omega,revision,null);
        }
        Pose between(Pose end, double t) {
            return new Pose(position.lerp(end.position, t, new Vector3d()), new Quaterniond(rotation).slerp(end.rotation, t),
                    velocity.lerp(end.velocity, t, new Vector3d()), omega.lerp(end.omega, t, new Vector3d()), revision, pivot == null || end.pivot == null ? null : pivot.lerp(end.pivot,t,new Vector3d()));
        }
    }

    record Shape(OBB bounds, Vector3dc offset) {
        static Shape of(ServerShip ship) {
            var transform = ship.getTransform();
            var box = ship.getShipAABB() == null ? OBB.fromAABB(ship.getWorldAABB()) : OBB.fromShip(ship.getShipAABB(), ship.getShipToWorld());
            var offset = transform.getShipToWorldRotation().transformInverse(box.center().sub(transform.getPositionInWorld(), new Vector3d()));
            return new Shape(box, offset);
        }

        OBB at(Pose pose) {
            return new OBB(bounds.localAabb(), pose.rotation, pose.rotation.transform(offset, new Vector3d()).add(pose.position));
        }

        double reach(Pose from, Pose to) {
            double angle = new Quaterniond(from.rotation).difference(to.rotation).angle();
            return from.position.distance(to.position) + Math.min(angle, 2*Math.PI-angle) * (offset.length() + bounds.boundingSphereRadius());
        }
    }

    record Hull(int revision, Set<Long> group, Vector3dc min, Vector3dc max, Vector3dc scale, Vector3dc pivot) {
        boolean sameGeometry(Hull other) {
            return other != null && revision == other.revision && group.equals(other.group) && min.equals(other.min)
                    && max.equals(other.max) && scale.equals(other.scale) && certifies(other.pivot);
        }

        boolean certifies(Vector3dc nativePivot) {
            if (nativePivot == null || !nativePivot.isFinite()) return false;
            double coordinate = Math.max(1, Math.max(max.length(),min.length()));
            return pivot.distance(nativePivot) <= 4*Math.ulp(coordinate);
        }

        Vector3d offset(Vector3dc nativePivot) { return min.lerp(max,0.5,new Vector3d()).sub(nativePivot).mul(scale); }

        double radius() {
            var extent = min.sub(pivot,new Vector3d()).absolute().max(max.sub(pivot,new Vector3d()).absolute());
            return extent.mul(scale).length();
        }

        static Hull of(LoadedServerShip member, Set<Long> ids) {
            var b = member.getShipAABB();
            var t = member.getTransform();
            return b == null || !(member instanceof LoadedServerShipInternal internal) ? null : new Hull(internal.getShipTeleportId(),
                    Set.copyOf(ids),new Vector3d(b.minX(),b.minY(),b.minZ()),new Vector3d(b.maxX(),b.maxY(),b.maxZ()),
                    new Vector3d(t.getShipToWorldScaling()),new Vector3d(t.getPositionInShip()));
        }
    }
    record Frame(Step clock, double dt, Map<Long, Pose> poses, Map<Long, Hull> hulls, long sequence) {
        Frame(Step clock, double dt, Map<Long, Pose> poses, Map<Long, Hull> hulls) { this(clock,dt,poses,hulls,-1); }
    }
    record Batch(List<Frame> frames, boolean overflow, Map<Long,AABBd> discarded) {
        Batch(List<Frame> frames, boolean overflow) { this(frames,overflow,Map.of()); }
    }
    private static final class Buffer {
        final List<Frame> frames = new ArrayList<>();
        final Map<Long,AABBd> discarded = new HashMap<>();
        boolean overflow;
        Map<Long, Hull> hulls = Map.of();
    }
    private final Map<String, Buffer> buffers = new HashMap<>();
    private final TeleportRevision revisions = TeleportRevision.resolve();

    TravelHistory() {
        if (revisions == null) LogUtils.getLogger().warn("VS teleport revisions unavailable; orbital travel will constrain uncertain boundary encounters");
    }

    synchronized void capture(PhysTickEvent event, Step clock, long sequence) {
        if (!(event.getWorld() instanceof VsiPhysLevel world)) return;
        var buffer = buffers.computeIfAbsent(world.getDimension(), ignored -> new Buffer());
        if (clock == null) return;

        var poses = new HashMap<Long, Pose>();
        for (var ship : world.getAllPhysShips()) {
            if (ship.isStatic()) continue;
            var k = ship.getKinematics();
            poses.put(ship.getId(), new Pose(new Vector3d(k.getPosition()), new Quaterniond(k.getRotation()),
                    new Vector3d(k.getVelocity()), new Vector3d(k.getAngularVelocity()), revisions == null ? Integer.MIN_VALUE : revisions.read(ship), new Vector3d(k.getPositionInModel())));
        }
        append(world.getDimension(), new Frame(clock, event.getDelta(), poses, buffer.hulls, sequence));
    }

    synchronized void append(String dimension, Frame frame) {
        var buffer = buffers.computeIfAbsent(dimension, ignored -> new Buffer());
        if (buffer.frames.size() < 128) buffer.frames.add(frame);
        else {
            var previous = buffer.frames.get(buffer.frames.size()-1);
            for (var sample : List.of(previous,frame)) sample.poses.forEach((id,p) -> {
                var hull = sample.hulls.get(id);
                double radius = hull == null ? Double.POSITIVE_INFINITY : hull.radius();
                var box = buffer.discarded.computeIfAbsent(id, ignored -> new AABBd());
                var v = p.position;
                box.union(v.x()-radius,v.y()-radius,v.z()-radius);
                box.union(v.x()+radius,v.y()+radius,v.z()+radius);
            });
            buffer.overflow = true;
            buffer.frames.set(buffer.frames.size()-1,frame);
        }
    }

    synchronized Frame latest(String dimension) {
        var b = buffers.get(dimension);
        return b == null || b.overflow || b.frames.isEmpty() ? null : b.frames.get(b.frames.size()-1);
    }

    synchronized Batch drain(String dimension) {
        var b = buffers.get(dimension);
        if (b == null || b.frames.isEmpty()) return new Batch(List.of(), false);
        var batch = new Batch(List.copyOf(b.frames), b.overflow, Map.copyOf(b.discarded));
        b.discarded.clear();
        var last = b.frames.get(b.frames.size()-1);
        b.frames.clear();
        if (!b.overflow) b.frames.add(last);
        b.overflow = false;
        return batch;
    }

    synchronized void publish(String dimension, Map<Long, Hull> hulls) {
        buffers.computeIfAbsent(dimension, ignored -> new Buffer()).hulls = Map.copyOf(hulls);
    }

    synchronized void reset() { buffers.clear(); }
}
