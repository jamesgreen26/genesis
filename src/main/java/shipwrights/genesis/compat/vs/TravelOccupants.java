package shipwrights.genesis.compat.vs;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import java.util.Objects;

final class TravelOccupants {
    private record Rider(UUID id, UUID vehicle, Vec3 point, Vec3 velocity, float yaw, float pitch) {}
    private final Map<UUID, Entity> known = new HashMap<>();
    private final List<Rider> riders = new ArrayList<>();

    void capture(Entity root) {
        root.getSelfAndPassengers().forEach(e -> known.put(e.getUUID(),e));
        root.getSelfAndPassengers().forEach(e -> riders.add(new Rider(e.getUUID(), e.getVehicle() == null ? null : e.getVehicle().getUUID(),
                e.position(), e.getDeltaMovement(), e.getYRot(), e.getXRot())));
    }

    void moved(Entity root) {
        if (root != null) root.getSelfAndPassengers().forEach(e -> known.put(e.getUUID(),e));
    }

    private Entity find(ServerLevel level, UUID id) {
        var entity = level.getEntity(id);
        if (entity != null) return entity;
        var tracked = known.get(id);
        return tracked != null && !tracked.isRemoved() && tracked.level() == level ? tracked : null;
    }

    void verify(ServerLevel source, ServerLevel target) {
        for (var rider : riders) {
            var entity = find(target,rider.id);
            if (entity == null || find(source,rider.id) != null || !Objects.equals(rider.vehicle,
                    entity.getVehicle() == null ? null : entity.getVehicle().getUUID()))
                throw new IllegalStateException("Incomplete occupant transfer: " + rider.id);
        }
    }

    void restore(ServerLevel from, ServerLevel to) {
        var failures = new IllegalStateException("Incomplete occupant compensation");
        for (var rider : riders) try {
            var entity = find(to,rider.id);
            if (entity != null) {
                entity.stopRiding();
                entity.ejectPassengers();
                var moved = CelestialTravel.carry(entity, from, rider.point, rider.velocity, new Quaterniond());
                if (moved != null) known.put(rider.id,moved);
            }
            entity = find(from,rider.id);
            if (entity == null) throw new IllegalStateException("Cannot restore occupant " + rider.id);
            entity.moveTo(rider.point.x, rider.point.y, rider.point.z, rider.yaw, rider.pitch);
            entity.setDeltaMovement(rider.velocity);
            entity.hurtMarked = true;
        } catch (RuntimeException failure) { failures.addSuppressed(failure); }
        for (var rider : riders) if (rider.vehicle != null) try {
            var entity = find(from,rider.id);
            var vehicle = find(from,rider.vehicle);
            if (entity == null || vehicle == null) throw new IllegalStateException("Missing rider or vehicle: " + rider.id + "/" + rider.vehicle);
            if (entity.getVehicle() != vehicle && !entity.startRiding(vehicle, true)) throw new IllegalStateException("Cannot restore rider " + rider.id);
        } catch (RuntimeException failure) { failures.addSuppressed(failure); }
        try { verify(to, from); } catch (RuntimeException failure) { failures.addSuppressed(failure); }
        if (failures.getSuppressed().length != 0) throw failures;
    }
}
