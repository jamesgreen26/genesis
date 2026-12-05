package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import g_mungus.zps.gas.api.GridTransfer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.primitives.AABBd;
import org.joml.primitives.AABBdc;
import org.joml.primitives.AABBic;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.core.api.ships.Ship;
import org.valkyrienskies.core.impl.api.LoadedServerShipInternal;
import org.valkyrienskies.core.internal.world.VsiServerShipWorld;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.config.GenesisCommonConfig;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.Time;
import shipwrights.genesis.space.math.OBB;
import shipwrights.genesis.space.math.TravelSweep;
import shipwrights.genesis.space.orbit.OrbitalClock.Step;
import shipwrights.genesis.space.orbit.TravelFrame;
import shipwrights.genesis.space.travel.CelestialTravel;
import shipwrights.genesis.space.travel.CelestialTravelEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import shipwrights.genesis.space.orbit.Epoch;

/// Moves Valkyrien Skies ships between space and the dimensions of celestials, as {@link CelestialTravel} moves
/// entities: arriving at a celestial when any part comes within {@value CelestialTravel#ARRIVAL_DISTANCE} blocks of it,
/// and leaving a celestial's dimension when any part rises above the exit height. Ships joined to it go with it (see
/// {@link ShipConnections}), and so do the entities aboard them and ZPS's reactors and rooms in them, all in the same
/// tick.
///
/// They keep their places relative to each other, turned as a whole by the frame of the surface where they cross, which
/// turns their velocity and spin too. They arrive in a celestial's dimension with their top at the entry height, and in
/// space with their nearest part {@value CelestialTravel#DEPARTURE_DISTANCE} blocks out. Static ships, and ships held
/// to the world by a joint, stay where they are.
final class ShipTravel {

    @FunctionalInterface
    interface Mover {
        void move(VsiServerShipWorld world, LoadedServerShip member, Vector3dc position, Quaterniondc rotation,
                  Vector3dc velocity, Vector3dc omega, String dimension, boolean together);
    }

    private static final ShipTravel INSTANCE = new ShipTravel(ShipTeleport::teleport);
    private final Mover mover;

    ShipTravel(Mover mover) { this.mover = mover; }

    static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel level)) return;

        boolean orbital = OrbitalMode.enabled(level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY));
        Step step = orbital && VsCompat.gravityService != null ? VsCompat.gravityService.travelStep() : null;
        tick(level, step);
    }

    static void tick(ServerLevel level, Step step) { INSTANCE.visit(level, step); }

    void visit(ServerLevel level, Step step) {
        boolean inSpace = GenesisMod.isSpaceDimension(level);
        Optional<Celestial> celestial = GenesisMod.celestial(level);
        if (!inSpace && celestial.isEmpty()) return;

        VsiServerShipWorld shipWorld = VSGameUtilsKt.getShipObjectWorld(level);
        String dimension = VSGameUtilsKt.getDimensionId(level);
        List<LoadedServerShip> ships = new ArrayList<>();
        for (LoadedServerShip ship : shipWorld.getLoadedShips()) {
            if (dimension.equals(ship.getChunkClaimDimension())) ships.add(ship);
        }
        if (ships.isEmpty()) {
            var service = VsCompat.gravityService;
            if (service != null) {
                service.history.drain(dimension);
                service.history.publish(dimension, Map.of());
            }
            return;
        }

        Collection<Long> groundBodies = shipWorld.getDimensionToGroundBodyIdImmutable().values();
        List<CelestialTravel.Destination> destinations = inSpace ? (step == null ? CelestialTravel.destinations(level)
                : CelestialTravel.destinations(level, CelestialOrbitalSnapshot.time(step.start()))) : List.of();
        var gravity = VsCompat.gravityService;
        var batch = step != null && gravity != null ? gravity.history.drain(dimension) : null;
        if (batch != null) {
            ships.sort(Comparator.comparingLong(Ship::getId));
            destinations = destinations.stream().sorted(Comparator.comparing(d -> d.id().toString())).toList();
        }
        Map<Long, TravelHistory.Hull> hulls = gravity == null ? null : new HashMap<>();
        Set<Long> seen = new HashSet<>();
        for (LoadedServerShip ship : ships) {
            if (seen.contains(ship.getId())) continue;
            Set<Long> ids = ShipConnections.group(dimension, ship.getId(), groundBodies);
            seen.addAll(ids);
            if (ids.stream().anyMatch(VsCompat::releasing) || gravity!=null && ids.stream().anyMatch(gravity::coastOwns)) continue;
            List<LoadedServerShip> group = loadedGroup(shipWorld, dimension, ids);
            if (group.isEmpty() || gravity != null && gravity.incident(ids)) continue;

            if (hulls != null) for (var member : group) {
                var hull = TravelHistory.Hull.of(member, ids);
                if (hull != null) hulls.put(member.getId(), hull);
            }
            if (batch != null) {
                var clear = true;
                for (var member : group) {
                    if (!inSpace) clear &= member.getWorldAABB().maxY() <= GenesisCommonConfig.atmosphereExitHeight();
                    else if (member.getShipAABB() == null) clear = false;
                    else {
                        var hull = OBB.fromShip(member.getShipAABB(),member.getShipToWorld());
                        for (var dest : destinations) clear &= !TravelSweep.inside(hull,dest.placement().obb(),CelestialTravel.ARRIVAL_DISTANCE);
                    }
                }
                boolean lastClear = true;
                for (long id : ids) lastClear &= gravity.observeEndpoint(id,clear);
                group.sort(Comparator.comparingLong(Ship::getId));
                var hit = ShipEncounter.first(level, batch, group, destinations, inSpace, GenesisCommonConfig.atmosphereExitHeight());
                if (hit != null) {
                    if (hit.status() == TravelSweep.Status.UNRESOLVED) {
                        if (!gravity.uncertain(ids)) LogUtils.getLogger().warn("Holding travel group {} in {}: crossing interval unresolved", ids, dimension);
                        gravity.awaitGeometry(ids);
                        var dest = hit.destination();
                        hold(level,group,dest == null ? null : dest.id(),dest == null ? null : dest.placement().obb(),hit.step());
                    } else if (inSpace) arrive(level, hit.destination(), ship, group, hit.step(), hit.contact(), hit.poses());
                    else CelestialTravel.space(level).ifPresent(space -> leave(level, space, celestial.orElseThrow(), ship, group, hit.step(), hit.poses()));
                    if (!ship.getChunkClaimDimension().equals(dimension)) gravity.recordCrossing(ids,
                            new ShipOrbitGravity.Crossing(ShipOrbitGravity.Trigger.SWEEP,lastClear,clear));
                    continue;
                }
            }
            if (gravity != null) gravity.clearEncounter(ids);
            if (inSpace) {
                tickInSpace(level, destinations, ship, group, step);
            } else {
                tickOnCelestial(level, celestial.get(), ship, group, step);
            }
            if (gravity != null && !ship.getChunkClaimDimension().equals(dimension)) gravity.recordCrossing(ids,
                    new ShipOrbitGravity.Crossing(ShipOrbitGravity.Trigger.ENDPOINT,false,false));
        }
        if (gravity != null) {
            gravity.history.publish(dimension, hulls);
            gravity.standing.observe(level, ships);
        }
    }

    /// The ships of {@code ids}, if they can travel: all loaded in this dimension, none static, and not held to the
    /// world
    private static List<LoadedServerShip> loadedGroup(VsiServerShipWorld shipWorld, String dimension, Set<Long> ids) {
        if (ids.contains(ShipConnections.ANCHOR)) return List.of();
        List<LoadedServerShip> group = new ArrayList<>();
        for (long id : ids) {
            LoadedServerShip ship = shipWorld.getLoadedShips().getById(id);
            if (ship == null || ship.isStatic() || !dimension.equals(ship.getChunkClaimDimension())) return List.of();
            group.add(ship);
        }
        return group;
    }

    private void tickInSpace(ServerLevel space, List<CelestialTravel.Destination> destinations,
                                    LoadedServerShip ship, List<LoadedServerShip> group, Step step) {
        for (LoadedServerShip member : group) {
            AABBic shipAABB = member.getShipAABB();
            if (shipAABB == null) continue;
            OBB obb = OBB.fromShip(shipAABB, member.getShipToWorld());
            for (CelestialTravel.Destination destination : destinations) {
                if (VsCompat.gravityService == null ? destination.placement().obb().distanceTo(obb) < CelestialTravel.ARRIVAL_DISTANCE
                        : TravelSweep.inside(obb, destination.placement().obb(), CelestialTravel.ARRIVAL_DISTANCE)) {
                    arrive(space, destination, ship, group, step, obb, Map.of());
                    return;
                }
            }
        }
    }

    record ArrivalPlacement(Vector3dc reference,Vector3dc target,Quaterniondc rotation) {}
    static ArrivalPlacement landingPlacement(CelestialTravel.Destination destination,List<LoadedServerShip> group,Map<Long,TravelHistory.Pose> poses){
        AABBd bounds = bounds(group, poses);
        Vector3d reference = bounds.center(new Vector3d());
        CelestialTravel.Crossing crossing = CelestialTravel.intoDimension(destination.placement(), reference, 0);

        // The group's top, as it'll be turned in the dimension, at the entry height
        double top = Double.NEGATIVE_INFINITY;
        for (LoadedServerShip member : group) {
            for (Vector3d corner : corners(box(member, poses))) {
                top = Math.max(top, crossing.rotation().transform(corner.sub(reference)).y);
            }
        }
        Vector3d target = new Vector3d(crossing.position().x, CelestialTravel.arrivalHeight() - top,
                crossing.position().z);

        return new ArrivalPlacement(reference,target,crossing.rotation());
    }
    enum Outcome { COMMITTED, HELD, INCIDENT }

    static Outcome catchUp(ServerLevel space,CelestialTravel.Destination destination,List<LoadedServerShip> group,Step step,Map<Long,TravelHistory.Pose> poses){
        var lead=group.get(0);var shape=TravelHistory.Shape.of(lead).at(poses.get(lead.getId()));
        return INSTANCE.arrive(space,destination,lead,group,step,shape,poses);
    }
    private Outcome arrive(ServerLevel space, CelestialTravel.Destination destination, LoadedServerShip ship,
                               List<LoadedServerShip> group, Step step, OBB contact, Map<Long, TravelHistory.Pose> poses) {
        var landing=landingPlacement(destination,group,poses);
        var service=VsCompat.gravityService;
        if(service!=null && !service.coast.landingReady(group,destination.level(),landing,poses)){
            hold(space,group,destination.id(),destination.placement().obb(),step);return Outcome.HELD;}
        return move(space, destination.level(), destination.id(), CelestialTravelEvent.Direction.TO_CELESTIAL, ship, group,
                landing.reference, landing.target, landing.rotation, step, contact, poses);
    }

    private void tickOnCelestial(ServerLevel level, Celestial celestial, LoadedServerShip ship,
                                        List<LoadedServerShip> group, Step step) {
        int exitHeight = GenesisCommonConfig.atmosphereExitHeight();
        boolean above = group.stream().anyMatch(member -> member.getWorldAABB().maxY() > exitHeight);
        if (!above) return;
        CelestialTravel.space(level).ifPresent(space -> leave(level, space, celestial, ship, group, step, Map.of()));
    }

    private void leave(ServerLevel level, ServerLevel space, Celestial celestial, LoadedServerShip ship,
                              List<LoadedServerShip> group, Step step, Map<Long, TravelHistory.Pose> poses) {
        AABBd bounds = bounds(group, poses);
        Vector3d reference = bounds.center(new Vector3d());
        // Up in the dimension is out from the celestial's surface, so the group's bottom is what's nearest it
        double below = reference.y - bounds.minY;
        CelestialTravel.Crossing crossing = CelestialTravel.intoSpace(step == null ? CelestialTravel.placement(space, celestial)
                : CelestialTravel.Placement.of(celestial, space.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY),
                        CelestialOrbitalSnapshot.time(step.start())),
                celestial, reference.x, reference.z, CelestialTravel.DEPARTURE_DISTANCE + below);
        Vec3 position = crossing.position();

        move(level, space, level.dimension().location(), CelestialTravelEvent.Direction.TO_SPACE, ship, group,
                reference, new Vector3d(position.x, position.y, position.z), crossing.rotation(), step, null, poses);
    }

    /// Moves {@code group}, and the entities aboard its ships, from {@code from} to {@code to}, turning them by
    /// {@code rotation} about {@code reference} and putting {@code reference} at {@code target}
    private Outcome move(ServerLevel from, ServerLevel to, ResourceLocation celestial,
                             CelestialTravelEvent.Direction direction, LoadedServerShip ship,
                             List<LoadedServerShip> group, Vector3dc reference, Vector3dc target,
                             Quaterniondc rotation, Step step, OBB contact, Map<Long, TravelHistory.Pose> poses) {
        Set<Long> ids = new HashSet<>();
        for (LoadedServerShip member : group) ids.add(member.getId());

        boolean launch = direction == CelestialTravelEvent.Direction.TO_SPACE;
        ServerLevel space = launch ? to : from;
        var registry = space.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        TravelFrame frame = null;
        if (step != null) {
            var provider = registry.getOrThrow(ResourceKey.create(Celestial.REGISTRY_KEY, celestial)).transformProvider();
            Time time = CelestialOrbitalSnapshot.time(step.start());
            frame = new TravelFrame(provider.getPosition(registry, time), provider.getVelocity(registry, time).mul(step.rate(), new Vector3d()),
                    provider.getAngularVelocity(registry, time).mul(step.rate(), new Vector3d()));
        }

        ShipOrbitGravity gravity = OrbitalMode.enabled(registry) ? VsCompat.gravityService : null;
        if (gravity != null && gravity.incident(ids)) return Outcome.INCIDENT;
        boolean cooling = gravity != null && gravity.cooling(ids);
        boolean denied = cooling || MinecraftForge.EVENT_BUS.post(new CelestialShipTravelEvent(ship, Set.copyOf(ids), celestial,
                direction, from, to));
        if (denied && gravity == null) return Outcome.HELD;
        // Found before anything moves, while they're still where they were
        List<Entity> inShipyards = new ArrayList<>();
        List<Entity> standingOn = new ArrayList<>();
        for (Entity entity : from.getAllEntities()) {
            if (entity.isPassenger() || gravity == null && !CelestialTravel.canTravel(entity)) continue;
            Ship managing = VSGameUtilsKt.getShipManagingPos(from, entity.position());
            if (managing != null) {
                if (ids.contains(managing.getId())) inShipyards.add(entity);
            } else if (ids.contains(VsCompat.shipStoodOn(entity))) {
                standingOn.add(entity);
            }
        }

        if (gravity != null && (inShipyards.stream().anyMatch(e -> !CelestialTravel.canTravel(e))
                || standingOn.stream().anyMatch(e -> !CelestialTravel.canTravel(e)))) denied = true;
        if (denied || gravity != null && (!gravity.canTravel(ids)
                || group.stream().anyMatch(member -> !(member instanceof LoadedServerShipInternal)))) {
            if (gravity != null) {
                var body = registry.getOrThrow(ResourceKey.create(Celestial.REGISTRY_KEY, celestial));
                var time = step == null ? Time.get(space) : CelestialOrbitalSnapshot.time(step.start());
                var placement = CelestialTravel.Placement.of(body, registry, time);
                if (frame == null) frame = new TravelFrame(placement.position(), new Vector3d(), new Vector3d());
                if (!cooling) gravity.retry(ids);
                hold(from,group,launch ? null : celestial,placement.obb(),step);
            }
            return Outcome.HELD;
        }

        // ZPS keeps its reactors and rooms per dimension, by position, so they're taken out before the blocks go, while
        // their chambers and ports can still be read, and nothing aboard can fail as the old shipyard is cleared
        var source = new HashMap<Long, TravelHistory.Pose>();
        var occupants = new TravelOccupants();
        var carriers = new HashMap<Entity, LoadedServerShip>();
        var walk = new HashMap<Entity, Vector3d>();
        if (gravity != null) {
            group.forEach(member -> source.put(member.getId(), current(member)));
            inShipyards.forEach(occupants::capture);
            for (var entity : standingOn) {
                occupants.capture(entity);
                var carrier = group.stream().filter(s -> Long.valueOf(s.getId()).equals(VsCompat.shipStoodOn(entity))).findFirst().orElseThrow();
                carriers.put(entity, carrier);
                walk.put(entity, gravity.standing.relative(entity, carrier));
            }
        }
        GridTransfer.Cargo cargo = null;
        boolean attaching = false;
        synchronized (gravity == null ? group : gravity) {
            if (gravity != null && gravity.incident(ids)) return Outcome.INCIDENT;
            try {
                cargo = GridTransfer.detach(from, GridTransfer.Region.chunks(
                        chunk -> group.stream().anyMatch(member -> member.getChunkClaim().contains(chunk.x, chunk.z))));
                // Valkyrien Skies moves each ship, and its shipyard, to the new dimension within the call
                VsiServerShipWorld shipWorld = VSGameUtilsKt.getShipObjectWorld(from);
                String dimension = VSGameUtilsKt.getDimensionId(to);
                for (LoadedServerShip member : group) {
                    if (dimension.equals(member.getChunkClaimDimension())) continue;
                    var state = poses.getOrDefault(member.getId(), current(member));
                    Vector3d position = rotation.transform(new Vector3d(state.position()).sub(reference))
                            .add(target);
                    Quaterniond turned = new Quaterniond(rotation).mul(state.rotation());
                    Vector3d velocity = rotation.transform(new Vector3d(state.velocity()));
                    Vector3d omega = rotation.transform(new Vector3d(state.omega()));
                    if (frame != null) {
                        velocity = launch ? frame.launchVelocity(rotation, position, state.velocity())
                                : frame.landVelocity(rotation, state.position(), state.velocity());
                        omega = launch ? frame.launchSpin(rotation, state.omega()) : frame.landSpin(rotation, state.omega());
                    }
                    mover.move(shipWorld, member, position, turned, velocity, omega, dimension, gravity != null && ShipTeleport.movesJoinedShips());
                    if (gravity != null && ShipTeleport.movesJoinedShips()) break;
                }
                if (gravity != null && group.stream().anyMatch(member -> !dimension.equals(member.getChunkClaimDimension())))
                    throw new IllegalStateException("Incomplete ship transfer");
                // The shipyard keeps its coordinates, so they arrive where they were
                if (gravity == null) cargo.attach(to, BlockPos.ZERO);

                // In their ships' own coordinates, which go with them unchanged
                for (Entity entity : inShipyards) {
                    var moved = CelestialTravel.carry(entity, from, to, entity.position(), new Quaterniond());
                    if (gravity != null) occupants.moved(moved);
                }
                for (Entity entity : standingOn) {
                    var origin = new Vector3d(entity.getX(), entity.getY(), entity.getZ());
                    var carrier = carriers.get(entity);
                    if (carrier != null && poses.containsKey(carrier.getId())) {
                        var before = source.get(carrier.getId());
                        var at = poses.get(carrier.getId());
                        before.rotation().transformInverse(origin.sub(before.position()));
                        at.rotation().transform(origin).add(at.position());
                    }
                    var position = rotation.transform(origin.sub(reference, new Vector3d())).add(target);
                    if (carrier != null && ShipTeleport.movesJoinedShips()) {
                        var before = source.get(carrier.getId());
                        var anchor = entity.position();
                        var rel = before.rotation().transformInverse(new Vector3d(anchor.x,anchor.y,anchor.z).sub(before.position()));
                        position = carrier.getTransform().getShipToWorldRotation().transform(rel).add(carrier.getTransform().getPositionInWorld());
                    }
                    if (frame == null) CelestialTravel.carry(entity, from, to, new Vec3(position.x, position.y, position.z), rotation);
                    else gravity.standing.carry(entity, carrier, to, poses.getOrDefault(carrier.getId(), source.get(carrier.getId())),
                            origin, position, walk.get(entity), rotation, frame, launch);
                }
                if (gravity != null) {
                    occupants.verify(from, to);
                    attaching = true;
                    cargo.attach(to, BlockPos.ZERO);
                    for (var member : group) gravity.crossed(member, celestial.toString(), launch, ids);
                }
                return Outcome.COMMITTED;
            } catch (RuntimeException failure) {
                if (gravity == null) throw failure;
                var recovery = new IllegalStateException("Incomplete travel compensation");
                boolean restored = true;
                try {
                    var origin = VSGameUtilsKt.getDimensionId(from);
                    var world = VSGameUtilsKt.getShipObjectWorld(from);
                    for (var member : group) {
                        var state = source.get(member.getId());
                        var actual = current(member);
                        if (origin.equals(member.getChunkClaimDimension()) && actual.revision() == state.revision() && samePose(actual,state)) continue;
                        ShipTeleport.teleport(world, member, state.position(), state.rotation(), state.velocity(), state.omega(), origin, ShipTeleport.movesJoinedShips());
                        if (ShipTeleport.movesJoinedShips()) break;
                    }
                    for (var member : group) {
                        var before = source.get(member.getId());
                        var now = current(member);
                        if (!origin.equals(member.getChunkClaimDimension()) || !samePose(now,before))
                            throw new IllegalStateException("Ship rollback did not restore " + member.getId());
                    }
                } catch (RuntimeException problem) { restored = false; recovery.addSuppressed(problem); }
                try {
                    if (!restored || attaching || cargo == null) throw new IllegalStateException("ZPS transfer state is unknown");
                    cargo.attach(from, BlockPos.ZERO);
                } catch (RuntimeException problem) { recovery.addSuppressed(problem); }
                try { occupants.restore(from,to); } catch (RuntimeException problem) { recovery.addSuppressed(problem); }
                try {
                    if (recovery.getSuppressed().length > 0) throw recovery;
                    for (var entry : carriers.entrySet()) {
                        var rider = from.getEntity(entry.getKey().getUUID());
                        if (rider != null) gravity.standing.reset(rider,entry.getValue());
                    }
                    var body = registry.getOrThrow(ResourceKey.create(Celestial.REGISTRY_KEY, celestial));
                    var time = step == null ? Time.get(space) : CelestialOrbitalSnapshot.time(step.start());
                    var placement = CelestialTravel.Placement.of(body, registry, time);
                    hold(from,group,launch ? null : celestial,placement.obb(),step);
                    gravity.retry(ids);
                    LogUtils.getLogger().warn("Restored travel group {} after failed transfer", ids, failure);
                    return Outcome.HELD;
                } catch (RuntimeException problem) {
                    failure.addSuppressed(problem);
                    gravity.block(ids);
                    LogUtils.getLogger().error("Travel group {} requires recovery; source {}, destination {}", ids, from.dimension(), to.dimension(), failure);
                    return Outcome.INCIDENT;
                }
            }
        }
    }

    private static void hold(ServerLevel level, List<LoadedServerShip> group, ResourceLocation body, OBB cube, Step step) {
        var service = VsCompat.gravityService;
        if (service == null) return;
        var registry = level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var time = step == null ? Time.get(level) : CelestialOrbitalSnapshot.time(step.start());
        var epoch = step == null ? Epoch.ofTicks(time.ticks()).plus(time.partialTick()/20.0) : step.start();
        var spin = body == null ? new Vector3d() : registry.get(body).transformProvider().getAngularVelocity(registry,time);
        var ids = group.stream().map(Ship::getId).collect(Collectors.toSet());
        for (var member : group) service.constrain(VSGameUtilsKt.getDimensionId(level),member,ids,body == null ? null : body.toString(),cube,epoch,spin);
    }

    private static boolean samePose(TravelHistory.Pose a, TravelHistory.Pose b) {
        return matches(a.position(),b.position()) && matches(a.velocity(),b.velocity()) && matches(a.omega(),b.omega())
                && 1 - Math.abs(a.rotation().dot(b.rotation())) <= 32*Math.ulp(1.0);
    }

    private static boolean matches(Vector3dc actual, Vector3dc expected) {
        return actual.distance(expected) <= 32*Math.ulp(Math.max(1, expected.length()));
    }

    private static TravelHistory.Pose current(LoadedServerShip ship) {
        var t = ship.getTransform();
        return new TravelHistory.Pose(new Vector3d(t.getPositionInWorld()), new Quaterniond(t.getShipToWorldRotation()),
                new Vector3d(ship.getVelocity()), new Vector3d(ship.getOmega()), ship instanceof LoadedServerShipInternal internal ? internal.getShipTeleportId() : 0);
    }

    private static AABBdc box(LoadedServerShip member, Map<Long, TravelHistory.Pose> poses) {
        var p = poses.get(member.getId());
        if (p == null) return member.getWorldAABB();
        var out = new AABBd();
        for (var vertex : TravelHistory.Shape.of(member).at(p).getCorners()) out.union(vertex);
        return out;
    }

    private static AABBd bounds(List<LoadedServerShip> group, Map<Long, TravelHistory.Pose> poses) {
        AABBd bounds = new AABBd(box(group.get(0), poses));
        for (LoadedServerShip member : group) bounds.union(box(member, poses));
        return bounds;
    }

    private static List<Vector3d> corners(AABBdc box) {
        List<Vector3d> corners = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            corners.add(new Vector3d(
                    (i & 1) == 0 ? box.minX() : box.maxX(),
                    (i & 2) == 0 ? box.minY() : box.maxY(),
                    (i & 4) == 0 ? box.minZ() : box.maxZ()));
        }
        return corners;
    }
}
