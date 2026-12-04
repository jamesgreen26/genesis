package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.events.PhysTickEvent;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.internal.world.VsiPhysLevel;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.orbit.ActiveOrbit;
import shipwrights.genesis.space.orbit.StateVector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class ShipOrbitGravity {
    private final ShipGravityStep integrator;
    private final String dimension;
    private final double cap;
    private final Map<Long, ActiveOrbit> ships = new HashMap<>();
    private final Set<Long> warned = new HashSet<>();
    private CelestialOrbitalSnapshot generation;

    ShipOrbitGravity(String dimension, double cap, ShipGravityStep integrator) {
        this.dimension = dimension;
        this.cap = cap;
        this.integrator = integrator;
    }

    void tick(PhysTickEvent event) {
        if (!(event.getWorld() instanceof VsiPhysLevel world) || !dimension.equals(world.getDimension())) return;
        var snapshot = OrbitalMode.snapshot().orElse(null);
        if (snapshot != generation) {
            ships.clear();
            warned.clear();
            generation = snapshot;
        }
        if (snapshot == null) return;
        Set<Long> active = new HashSet<>();
        for (PhysShip body : world.getAllPhysShips()) {
            if (body.isStatic()) continue;
            long id = body.getId();
            try {
                var k = body.getKinematics();
                var p = k.getPosition();
                if (!p.isFinite() || !k.getVelocity().isFinite()) throw new IllegalArgumentException("Invalid kinematics");
                var primary = snapshot.stationaryRootAt(p).orElse(null);
                if (primary == null) continue;
                var orbit = ships.get(id);
                if (orbit == null || !orbit.primary().equals(primary.id())) {
                    orbit = new ActiveOrbit(primary.id());
                    ships.put(id, orbit);
                }
                var actual = new StateVector(p.sub(snapshot.fixedCentre(primary), new Vector3d()), k.getVelocity());
                integrator.apply(orbit, body, actual, primary.mu(), primary.minimumRadius(), cap, event.getDelta());
                active.add(id);
            } catch (IllegalArgumentException failure) {
                ships.remove(id);
                active.add(id);
                if (warned.add(id)) LogUtils.getLogger().warn("Skipping orbital gravity for ship {}: {}", id, failure.getMessage());
            }
        }
        ships.keySet().retainAll(active);
        warned.retainAll(active);
    }
}
