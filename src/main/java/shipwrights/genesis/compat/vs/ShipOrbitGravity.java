package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.core.impl.api.LoadedServerShipInternal;
import shipwrights.genesis.space.orbit.ClockedMotion;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.valkyrienskies.core.api.events.PhysTickEvent;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.internal.world.VsiPhysLevel;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.orbit.ActiveOrbit;
import shipwrights.genesis.space.orbit.CelestialMotion;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.NavigationSeed;
import shipwrights.genesis.space.orbit.OrbitJump;
import shipwrights.genesis.space.orbit.OrbitalClock;
import shipwrights.genesis.space.orbit.OrbitalClock.Jumps.Request;
import shipwrights.genesis.space.orbit.OrbitalFrame;
import shipwrights.genesis.space.orbit.OrbitalSystem;
import shipwrights.genesis.space.orbit.StateVector;
import shipwrights.genesis.space.orbit.SurfaceVelocity.Plane;
import org.joml.Quaterniond;
import java.util.List;
import shipwrights.genesis.config.GenesisCommonConfig;
import shipwrights.genesis.space.orbit.TravelFrame;
import shipwrights.genesis.space.math.OBB;
import shipwrights.genesis.space.math.TravelSweep;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class ShipOrbitGravity {
    private final ShipGravityStep integrator;
    private final ServerLevel level;
    private final String dimension;
    private final double cap;
    final CoastTracking coast;
    final NavigationTracking navigation = new NavigationTracking(this);
    private final Map<Long, ActiveOrbit> ships = new HashMap<>();
    private record Pending(Epoch epoch, OrbitJump.Landing landing, StateVector before, Integer revision, long issued, long gameIssued, long sourceSequence, double delta) {}
    private record Plan(LoadedServerShip ship, Pending pending, OrbitPlacement.Corridor corridor) {}
    private boolean jumping;
    private final OrbitalClock.Jumps requests = new OrbitalClock.Jumps();
    private final TeleportRevision revisions = TeleportRevision.resolve();
    record Rejection(String reason, long sequence, StateVector actual) {}
    private final Map<Long, Rejection> rejections = new HashMap<>();
    synchronized Rejection rejection(long id) { return rejections.get(id); }
    private record Launch(int revision, String body, StateVector target, PhysShip previous, long issued, Set<Long> group) {}
    private final Map<Long, PhysShip> physicsBodies = new HashMap<>();
    private final Map<Long, Launch> launches = new HashMap<>();
    enum Trigger { ENDPOINT, SWEEP }
    record Crossing(Trigger trigger, boolean startClear, boolean endClear) {}
    private final Map<Long, Crossing> crossings = new HashMap<>();
    private final Map<Long, Boolean> endpoints = new HashMap<>();
    synchronized boolean observeEndpoint(long id, boolean clear) { return Boolean.TRUE.equals(endpoints.put(id,clear)); }
    synchronized void recordCrossing(Set<Long> ids, Crossing event) { ids.forEach(id -> crossings.put(id,event)); }
    synchronized Crossing crossing(long id) { return crossings.get(id); }
    private final Set<Long> incidents = new HashSet<>();
    private record Barrier(String dimension, Set<Long> group, String body, OBB cube, Epoch epoch, Vector3dc spin, TravelHistory.Shape shape) {}
    private final Map<Long, Barrier> barriers = new HashMap<>();
    private final Set<Long> cleared = new HashSet<>();
    synchronized void constrain(String dimension, LoadedServerShip ship, Set<Long> group, String body, OBB cube, Epoch epoch, Vector3dc spin) {
        if (!incident(group)) {
            cleared.remove(ship.getId());
            barriers.put(ship.getId(),new Barrier(dimension,Set.copyOf(group),body,cube,epoch,new Vector3d(spin),TravelHistory.Shape.of(ship)));
        }
    }

    synchronized void clearEncounter(Set<Long> group) { for (long id : group) if (barriers.containsKey(id)) cleared.add(id); }

    private List<Plane> planes(PhysShip ship, double dt, OrbitalClock.Step step) {
        long id = ship.getId();
        var barrier = barriers.get(id);
        if (barrier == null || incident(barrier.group)) return List.of();
        var k = ship.getKinematics();
        var hull = barrier.shape.at(new TravelHistory.Pose(k.getPosition(),k.getRotation(),k.getVelocity(),k.getAngularVelocity(),0));
        var n = new Vector3d(0,-1,0);
        double boundary = -GenesisCommonConfig.atmosphereExitHeight();
        var frame = new TravelFrame(new Vector3d(),new Vector3d(),new Vector3d());
        if (barrier.body != null) {
            Epoch now = step.start();
            var center = motion.position(barrier.body,now);
            var orientation = new Quaterniond(barrier.cube.orientation());
            double spin = barrier.spin.length();
            if (spin > 0) new Quaterniond().fromAxisAngleRad(barrier.spin.div(spin,new Vector3d()), spin*now.since(barrier.epoch)).mul(orientation,orientation);
            var cube = new OBB(barrier.cube.localAabb(),orientation,center);
            frame = new TravelFrame(center,motion.velocity(barrier.body,now).mul(step.rate(),new Vector3d()),barrier.spin.mul(step.rate(),new Vector3d()));
            TravelSweep.separation(hull,cube,n);
            boundary = Double.NEGATIVE_INFINITY;
            for (var corner : cube.getCorners()) boundary = Math.max(boundary,n.dot(corner));
            boundary += CelestialTravel.ARRIVAL_DISTANCE;
        }
        double gap = Double.POSITIVE_INFINITY;
        for (var corner : hull.getCorners()) gap = Math.min(gap,n.dot(corner)-boundary);
        if (releasable(gap,cleared.contains(id),cooling(barrier.group),uncertain(barrier.group))) {
            barriers.remove(id); cleared.remove(id); return List.of();
        }
        double minimum = Double.NEGATIVE_INFINITY;
        double maximum = Double.POSITIVE_INFINITY;
        for (var corner : hull.getCorners()) {
            double distance = n.dot(corner)-boundary;
            double drift = frame.velocityAt(corner).sub(k.getAngularVelocity().cross(corner.sub(k.getPosition(),new Vector3d()),new Vector3d())).dot(n);
            double rel = k.getVelocity().dot(n)-drift;
            minimum = Math.max(minimum,drift + holdLimit(distance,rel,dt,integrator.substeps()));
            maximum = Math.min(maximum, drift + Math.max(2,rel));
        }
        var outward = Math.max(n.dot(k.getVelocity()),maximum);
        double h = dt/integrator.substeps();
        double slack = 0;
        for (int axis=0;axis<3;axis++) {
            double speed = Math.max(k.getVelocity().length(),Math.abs(outward));
            double quantum = Math.ulp(Math.abs(k.getPosition().get(axis))+dt*speed)/h;
            if (integrator.floatVelocity()) quantum += Math.ulp((float)speed);
            slack += Math.abs(n.get(axis))*quantum*integrator.substeps();
        }
        return List.of(new Plane(n,Math.min(minimum,outward-2*slack),true),new Plane(n.negate(new Vector3d()),-outward));
    }

    static boolean releasable(double gap, boolean certified, boolean denied, boolean uncertain) {
        return gap >= 0 && certified && !denied && !uncertain;
    }

    static double holdLimit(double distance,double relative,double dt,int steps) {
        double limit = Double.NEGATIVE_INFINITY;
        for (int i=1;i<=steps;i++) {
            double time = dt*i/steps;
            double weight = (i+1.0)/(2*steps);
            limit = Math.max(limit,(-Math.max(0,distance)/time-(1-weight)*relative)/weight);
        }
        if (distance < 0) limit = Math.max(limit,-distance/dt);
        if (limit > Math.max(2,relative)) return distance < 0 ? Math.min(2,-distance/dt) : 0;
        return limit;
    }

    synchronized void constrain(PhysTickEvent event) {
        if (!(event.getWorld() instanceof VsiPhysLevel world) || dimension.equals(world.getDimension()) || barriers.isEmpty()) return;
        for (var id : List.copyOf(barriers.keySet())) {
            var barrier = barriers.get(id);
            if (barrier == null || incident(barrier.group) || !world.getDimension().equals(barrier.dimension)) continue;
            var ship = world.getShipById(id);
            if (ship == null || ship.isStatic()) continue;
            try {
                var planes = planes(ship,event.getDelta(),travelStep);
                if (!planes.isEmpty()) integrator.surface(ship,event.getDelta(),cap,planes);
            } catch (RuntimeException failure) {
                block(barrier.group);
                LogUtils.getLogger().error("Travel constraint failed for group {} in {}",barrier.group,barrier.dimension,failure);
            }
        }
    }

    private final Map<Long, Long> uncertified = new HashMap<>();
    synchronized boolean uncertain(Set<Long> ids) { return ids.stream().anyMatch(uncertified::containsKey); }
    synchronized void awaitGeometry(Set<Long> ids) { ids.forEach(id -> uncertified.putIfAbsent(id,publications + 20)); }
    private final Map<Long, Long> retries = new HashMap<>();
    synchronized boolean incident(Set<Long> ids) { return ids.stream().anyMatch(incidents::contains); }
    synchronized void block(Set<Long> ids) { incidents.addAll(ids); }
    synchronized void retry(Set<Long> ids) { ids.forEach(id -> retries.putIfAbsent(id, publications + 20)); }
    synchronized boolean cooling(Set<Long> ids) { return ids.stream().anyMatch(retries::containsKey); }
    private final SurfaceShips departed = new SurfaceShips();

    synchronized void resetCoastEncounter(long id) {
        if (!coast.owns(id)) return;
        barriers.remove(id);
        cleared.remove(id);
        retries.remove(id);
        uncertified.remove(id);
    }

    synchronized boolean canTravel(Set<Long> ids) {
        return !jumping && !awaitingLandingClock && ids.stream().noneMatch(id -> barriers.containsKey(id) || teleports.containsKey(id) || launches.containsKey(id));
    }

    synchronized void crossed(LoadedServerShip ship, String body, boolean launch, Set<Long> ids) {
        long id = ship.getId();
        barriers.remove(id);
        ships.remove(id);
        samples.remove(id);
        if (launch) {
            departed.launched(id);
            launches.put(id, new Launch(((LoadedServerShipInternal) ship).getShipTeleportId(), body,
                    new StateVector(ship.getTransform().getPositionInWorld(), ship.getVelocity()), physicsBodies.get(id), publications, Set.copyOf(ids)));
        } else {
            coast.landed(ids);
            departed.landed(id);
            launches.remove(id);
        }
    }

    private synchronized boolean canStartJump(long id) { return !coast.owns(id) && coast.yardMisses(id)==0 && !incidents.contains(id) && !barriers.containsKey(id) && !launches.containsKey(id) && !departed.contains(id); }

    private long publications, minimumCapture;
    private Set<Long> jumpEligible = Set.of();
    private Request captureRequest;
    private boolean awaitingLandingClock;
    private final Map<Long, Pending> teleports = new HashMap<>();
    private final Set<Long> warned = new HashSet<>();
    private final Set<Long> warnedCap = new HashSet<>();
    final StandingMotion standing = new StandingMotion();
    private final Map<String, OrbitalClock> travelClocks = new HashMap<>();
    synchronized void capture(PhysTickEvent event) {
        if (!(event.getWorld() instanceof VsiPhysLevel world)) return;
        var step = physicalStep;
        if (step != null && !dimension.equals(world.getDimension()))
            step = travelClocks.computeIfAbsent(world.getDimension(), ignored -> new OrbitalClock()).sample(publication,event.getDelta());
        history.capture(event,step,sequence);
    }
    final TravelHistory history = new TravelHistory();
    private OrbitalClock.Step physicalStep;
    private OrbitalClock.Step travelStep;
    synchronized OrbitalClock.Step travelStep() {
        return generation == OrbitalMode.snapshot().orElse(null) && !jumping && !awaitingLandingClock ? travelStep : null;
    }
    private final OrbitalClock clock = new OrbitalClock();
    private CelestialOrbitalSnapshot generation;
    private OrbitalSystem activeSystem;
    private CelestialMotion motion;
    private OrbitalClock.Publication publication;

    private final NavigableMap<Long,StateVector> fixedShips=new TreeMap<>();
    private final NavigableMap<Long, Sample> samples = new TreeMap<>();
    private long sequence;
    double elapsed;

    record Sample(Epoch start, long day, boolean cycling, String primary, StateVector actual, StateVector reference, long sequence, double dt, long landingSource, StateVector landingSeed, double jumpDelta, double rate, boolean rebased, Vector3dc residual) {}

    synchronized Long neighbour(long id, boolean next) {
        Long result=null;
        for(Long candidate:new Long[]{next?samples.higherKey(id):samples.lowerKey(id),next?fixedShips.higherKey(id):fixedShips.lowerKey(id),coast.navigationNeighbour(id,next)}) {
            if(candidate!=null && (result==null || (next?candidate<result:candidate>result))) result=candidate;
        }
        return result;
    }
    synchronized StateVector navigationState(long id,long sequence) {
        if (this.sequence!=sequence || coast.owns(id)) return null;
        var s=samples.get(id);
        return s==null ? fixedShips.get(id) : s.sequence()==sequence?s.reference():null;
    }
    synchronized Sample sample(long id) { return samples.get(id); }

    synchronized NavigationSeed navigation(long id) {
        var sample = samples.get(id);
        var orbit = ships.get(id);
        if (sample == null || orbit == null || orbit.reference() == null || orbit.safetyOverride()
                || sample.sequence() != sequence || travelStep() == null || !canStartJump(id)
                || teleports.containsKey(id) || uncertified.containsKey(id) || sample.cycling() != publication.cycling()
                || sample.rate() != (sample.cycling() ? 1 : 0)) return null;
        return orbit.navigationSeed(id, sequence, physicalStep, sample.cycling());
    }

    ShipOrbitGravity(ServerLevel level, double cap, ShipGravityStep integrator) {
        this.level = level;
        this.dimension = VSGameUtilsKt.getDimensionId(level);
        this.cap = cap;
        this.coast = new CoastTracking(level,CoastLedger.get(level.getServer(),true));
        this.integrator = integrator;
    }

    @SubscribeEvent
    public void gameTick(TickEvent.LevelTickEvent event) {
        if (event.level == level && event.phase == TickEvent.Phase.END) {
            navigation.update(level);
            publish();
        }
    }

    void publish() {
        var snapshot = OrbitalMode.snapshot().orElse(null);
        if (snapshot == null) {
            synchronized (this) { travelStep = null; }
            return;
        }
        var next = new OrbitalClock.Publication(level.dayTime(), level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT));
        OrbitalClock.Publication previous;
        Map<Long, Sample> observed;
        Request job;
        boolean changeBase = false;
        synchronized (this) {
            publications++;
            coast.update(snapshot,false,false,this);
            uncertified.entrySet().removeIf(e -> {
                return publications >= e.getValue();
            });
            retries.entrySet().removeIf(e -> {
                return publications >= e.getValue();
            });
            var world = VSGameUtilsKt.getShipObjectWorld(level);
            barriers.keySet().removeIf(id -> world.getAllShips().getById(id) == null);
            cleared.retainAll(barriers.keySet());
            crossings.keySet().removeIf(id -> world.getAllShips().getById(id) == null);
            endpoints.keySet().removeIf(id -> world.getAllShips().getById(id) == null);
            launches.entrySet().removeIf(e -> publications - e.getValue().issued > 120 || world.getAllShips().getById(e.getKey()) == null);
            departed.reconcile(id -> world.getAllShips().getById(id) != null);
            teleports.entrySet().removeIf(e -> publications - e.getValue().gameIssued > 120);
            previous = generation == snapshot ? publication : null;
            if (generation != snapshot) requests.reset();
            job = revisions == null ? null : requests.observe(next, sequence, publications);
            if (job != null || !teleports.isEmpty() || generation != snapshot) {
                if (generation != snapshot) history.reset();
                travelClocks.clear();
                travelStep = null;
            }
            if (!teleports.isEmpty()) { jumping = false; return; }
            if (awaitingLandingClock && teleports.isEmpty()) awaitingLandingClock = false;
            if (job != null && captureRequest != job) {
                var eligible = new HashSet<Long>();
                var ground = world.getDimensionToGroundBodyIdImmutable().values();
                for (var ship : world.getLoadedShips()) if (dimension.equals(ship.getChunkClaimDimension()) && !ship.isStatic()
                        && canStartJump(ship.getId()) && ShipConnections.group(dimension,ship.getId(),ground).size() == 1) eligible.add(ship.getId());
                jumpEligible = Set.copyOf(eligible);
                captureRequest = job;
                minimumCapture = sequence;
                if (previous == null || !previous.equals(job.previous())) {
                    changeBase = true;
                }
            }
            jumping = job != null;
            if (!changeBase && job != null && sequence <= Math.max(job.issued(), minimumCapture) && publications - job.gameIssued() <= 120) return;
            if (job == null && next.equals(previous) && activeSystem != null && activeSystem.bodies().size() == snapshot.system().bodies().size()) return;
            observed = job == null ? Map.of() : Map.copyOf(samples);
        }
        if (changeBase) {
            var source = snapshot.physicsMotion(Epoch.ofTicks(job.previous().day()), job.previous().cycling());
            synchronized (this) {
                travelStep = null;
                publication = job.previous();
                motion = source;
                activeSystem = source.system().activeTravel(CelestialTravel.ARRIVAL_DISTANCE);
                if (previous == null) clock.reset(); else clock.moveBase(previous, job.previous());
                minimumCapture = sequence;
            }
            return;
        }
        try {
            var publishAt = job == null ? next : job.next();
            Epoch captureEpoch = Epoch.ofTicks(publishAt.day());
            if (job != null && !observed.isEmpty()) {
                Sample latest = observed.values().stream().max(Comparator.comparingLong(Sample::sequence)).orElseThrow();
                captureEpoch = latest.start.plus(Epoch.ofTicks(job.next().day()).since(Epoch.ofTicks(job.previous().day())));
            }
            var captured = snapshot.physicsMotion(captureEpoch, publishAt.cycling());
            var system = captured.system().activeTravel(CelestialTravel.ARRIVAL_DISTANCE);
            if (job != null) jump(snapshot, captured, captureEpoch, job, observed);
            synchronized (this) {
                if (generation != snapshot) {
                    ships.clear();
                    samples.clear();
                    warned.clear();
                    warnedCap.clear();
                    teleports.clear();
                    clock.reset();
                }
                ships.entrySet().removeIf(e -> e.getValue().primary() != null && system.body(e.getValue().primary()) == null);
                samples.keySet().retainAll(ships.keySet());
                if (job != null) {
                    clock.restart(captureEpoch, publishAt);
                    minimumCapture = sequence;
                    awaitingLandingClock = !teleports.isEmpty();
                }
                if (motion != captured || generation != snapshot || job != null) travelStep = null;
                generation = snapshot;
                activeSystem = system;
                motion = captured;
                publication = publishAt;
            }
        } finally {
            synchronized (this) { jumping = false; if (job != null) requests.complete(job); }
        }
    }

    private void jump(CelestialOrbitalSnapshot snapshot, CelestialOrbitalSnapshot captured, Epoch certifiedEpoch, Request job, Map<Long, Sample> observed) {
        var world = VSGameUtilsKt.getShipObjectWorld(level);
        var plans = new ArrayList<Plan>();
        var previous = job.previous();
        var next = job.next();
        double delta = Epoch.ofTicks(next.day()).since(Epoch.ofTicks(previous.day()));
        var processed=new HashSet<Long>();
        for (var ship : world.getLoadedShips()) {
            if (!dimension.equals(ship.getChunkClaimDimension()) || ship.isStatic() || coast.owns(ship.getId()) || !processed.add(ship.getId())) continue;
            long id = ship.getId();
            var joined=ShipConnections.group(dimension,id,world.getDimensionToGroundBodyIdImmutable().values());
            if(joined.size()!=1){
                processed.addAll(joined);
                synchronized(this){for(var member:joined){var at=samples.get(member);if(at!=null)rejections.put(member,new Rejection("Connected group held at source",at.sequence(),at.actual()));}}
                LogUtils.getLogger().warn("Holding connected group {} at source for clock jump",joined);continue;
            }
            try {
                Pending pending;
                synchronized (this) { pending = teleports.get(id); }
                if (pending != null || !canStartJump(id)) throw new IllegalArgumentException("Previous teleport unacknowledged");
                Sample at = observed.get(id);
                if (at == null || at.sequence <= job.issued()) throw new IllegalArgumentException("No post-request physics observation");
                Epoch from = at.start;
                Epoch to = from.plus(delta);
                if (!to.equals(certifiedEpoch)) throw new IllegalArgumentException("Stale jump source epoch");
                StateVector actual = at.actual;
                var system = snapshot.reachableDuringJump(captured, actual, Optional.ofNullable(at.primary), from, to, certifiedEpoch);
                Optional<String> owner = system.primaryAfterRebase(actual.position(), from, snapshot,
                        Optional.ofNullable(at.primary));
                CelestialMotion beforeMotion = at.rate == 1 ? snapshot : new ClockedMotion(snapshot, from, at.rate);
                var rel = OrbitalFrame.relative(actual, owner, beforeMotion, from);
                var authored = OrbitalFrame.global(rel, owner, snapshot, from);
                var landing = OrbitJump.landing(system, snapshot.system(), snapshot, owner, authored, from, to);
                if (!next.cycling()) landing = landing.frozen(snapshot, to);
                var corridor=landing.parked()?null:OrbitPlacement.certify(delta,system.accelerationBound(snapshot,from,to),OrbitPlacement.hullRadius(ship),
                        span -> OrbitJump.landing(system,snapshot.system(),snapshot,owner,authored,from,from.plus(span)).global().position(),
                        box -> coast.jumpClear(id,dimension,box,level.getGameTime(),level.getGameTime()+1));
                if(corridor==null || plans.stream().anyMatch(plan->plan.corridor.conflicts(corridor)))
                    throw new IllegalArgumentException("Destination hull obstructed or unloaded");
                plans.add(new Plan(ship, new Pending(to, landing, actual, null, at.sequence, publications, at.sequence, delta), corridor));
            } catch (RuntimeException failure) {
                synchronized (this) {
                    var sample = samples.remove(id);
                    ships.remove(id);
                    if (sample != null) rejections.put(id, new Rejection(failure.getMessage(), sample.sequence, sample.actual));
                }
                LogUtils.getLogger().warn("Skipping orbital jump for ship {}: {}", id, failure.getMessage());
            }
        }
        for (var plan : plans) {
            var ship = plan.ship;
            var target = plan.pending.landing.global();
            try {
                if (!(ship instanceof LoadedServerShipInternal internal)) throw new IllegalStateException("Missing game teleport revision");
                if (ShipConnections.group(dimension, ship.getId(), world.getDimensionToGroundBodyIdImmutable().values()).size() != 1
                        || plan.corridor.cells().stream().anyMatch(box->!coast.jumpClear(ship.getId(),dimension,box,level.getGameTime(),level.getGameTime()+1)))
                    throw new IllegalArgumentException("Destination or connections changed");
                int before = internal.getShipTeleportId();
                synchronized (this) {
                    var latest = samples.get(ship.getId());
                    var source = plan.pending.before;
                    double span = latest == null ? 0 : (latest.sequence - plan.pending.sourceSequence) * latest.dt;
                    if (latest == null || latest.actual.velocity().distance(source.velocity()) > 1e-7
                            || latest.actual.position().distance(source.position().fma(span, source.velocity(), new Vector3d())) > 1e-4)
                        throw new IllegalStateException("New external impulse during jump calculation");
                }
                ShipTeleport.teleport(world,ship,target.position(),ship.getTransform().getShipToWorldRotation(),target.velocity(),ship.getAngularVelocity(),dimension,false);
                int expected = internal.getShipTeleportId();
                if (expected == before) throw new IllegalStateException("Teleport sequence did not advance");
                var request = plan.pending;
                synchronized (this) { teleports.put(ship.getId(), new Pending(request.epoch, request.landing, request.before,
                        expected, request.issued, request.gameIssued, request.sourceSequence, request.delta)); }
            } catch (RuntimeException failure) {
                LogUtils.getLogger().warn("Cannot teleport orbital ship {}: {}", ship.getId(), failure.getMessage());
            } finally {
                synchronized (this) { ships.remove(ship.getId()); samples.remove(ship.getId()); }
            }
        }
    }

    private boolean acknowledged(PhysShip body, Launch launch) {
        int revision = revisions == null ? 0 : revisions.read(body);
        if (revision == Integer.MIN_VALUE) return false;
        return revision == launch.revision || revision != 0 && revision - launch.revision > 0
                || revision == 0 && body != launch.previous;
    }

    synchronized void flushCoasts() { OrbitalMode.snapshot().ifPresent(s->coast.update(s,true,false,this)); }

    synchronized boolean coastOwns(long id) { return coast.owns(id); }

    synchronized boolean canCoast(Set<Long> ids) { return !jumping && !awaitingLandingClock && ids.stream().noneMatch(id->incidents.contains(id) || launches.containsKey(id) || teleports.containsKey(id) || barriers.containsKey(id)); }

    synchronized boolean departed(long id) { return departed.contains(id); }

    synchronized void tick(PhysTickEvent event) {
        if (!(event.getWorld() instanceof VsiPhysLevel world) || !dimension.equals(world.getDimension()) || motion == null) return;
        if (awaitingLandingClock && !teleports.isEmpty()) {
            var pending = teleports.values().iterator().next();
            clock.restart(pending.epoch, publication);
        }
        var interval = clock.sample(publication, event.getDelta());
        elapsed += event.getDelta();
        physicalStep = interval;
        travelStep = jumping || awaitingLandingClock ? null : interval;
        Epoch epoch = interval.start();
        sequence++;
        var stepMotion = interval.motion(motion);
        coast.acknowledge(world,revisions,ships);
        Set<Long> waiting = new HashSet<>();
        for (var entry : launches.entrySet()) {
            var body = world.getShipById(entry.getKey());
            var launch = entry.getValue();
            if (body == null || body.isStatic() || !acknowledged(body, launch)) waiting.addAll(launch.group);
        }
        Set<Long> active = new HashSet<>();
        fixedShips.clear();
        for (PhysShip body : world.getAllPhysShips()) {
            long id = ShipConnections.ANCHOR;
            try {
                id = body.getId();
                if (body.isStatic()) { fixedShips.put(id,new StateVector(body.getKinematics().getPosition(),new Vector3d())); continue; }
                active.add(id);
                physicsBodies.put(id, body);
                if (coast.owns(id)) {coast.observeProjection(body,revisions==null?0:revisions.read(body));ships.remove(id);samples.remove(id);continue;}
                if (incidents.contains(id) || departed.contains(id) || waiting.contains(id)) continue;
                var launch = launches.get(id);
                if (launch != null) {
                    int revision = revisions == null ? 0 : revisions.read(body);
                    boolean newer = revision != 0 && revision - launch.revision > 0;
                    launches.remove(id);
                    var target = newer ? new StateVector(body.getKinematics().getPosition(), body.getKinematics().getVelocity()) : launch.target;
                    var owner = activeSystem.primaryAfterRebase(target.position(), epoch, stepMotion, Optional.of(launch.body));
                    var orbit = new ActiveOrbit(owner.orElse(null));
                    var relative = OrbitalFrame.relative(target, owner, stepMotion, epoch);
                    orbit.resume(new OrbitJump.Landing(owner, relative, target, false), epoch);
                    ships.put(id, orbit);
                }
                var k = body.getKinematics();
                var p = k.getPosition();
                if (!p.isFinite() || !k.getVelocity().isFinite()) throw new IllegalArgumentException("Invalid kinematics");
                if (jumping && jumpEligible.contains(id) && canStartJump(id)) {
                    var actual = new StateVector(p, k.getVelocity());
                    var orbit = ships.get(id);
                    String owner = orbit == null ? null : orbit.primary();
                    samples.put(id, new Sample(epoch, publication.day(), publication.cycling(), owner, actual, null,
                            sequence, event.getDelta(), -1, null, 0, interval.rate(), false, new Vector3d()));
                    continue;
                }
                var pending = teleports.get(id);
                long landingSource = -1;
                double jumpDelta = 0;
                if (pending != null) {
                    boolean acknowledged = pending.revision.equals(revisions.read(body));
                    if (!acknowledged && sequence - pending.issued <= 120) continue;
                    teleports.remove(id);
                    if (acknowledged) {
                        minimumCapture = sequence;
                        awaitingLandingClock = false;
                        landingSource = pending.sourceSequence;
                        jumpDelta = pending.delta;
                        var resumed = new ActiveOrbit(pending.landing.primary().orElse(null));
                        resumed.resume(pending.landing, pending.epoch);
                        ships.put(id, resumed);
                    }
                }
                var orbit = ships.computeIfAbsent(id, ignored -> new ActiveOrbit(null));
                var actual = new StateVector(p, k.getVelocity());
                coast.observe(body,epoch,sequence,orbit.primary(),revisions==null?0:revisions.read(body),publication.cycling(),interval.rate());
                integrator.applyPatched(orbit, body, actual, activeSystem, stepMotion, epoch, cap, event.getDelta(),planes(body,event.getDelta(),interval));
                if (orbit.safetyOverride() && warnedCap.add(id))
                    LogUtils.getLogger().warn("Surface safety takes precedence over the gravity speed cap for ship {}", id);
                samples.put(id, new Sample(epoch, publication.day(), publication.cycling(), orbit.primary(), actual, orbit.globalReference(), sequence, event.getDelta(), landingSource, landingSource < 0 ? null : pending.before, jumpDelta, interval.rate(), orbit.rebased(), orbit.discrepancy()));
            } catch (RuntimeException failure) {
                var barrier = barriers.get(id);
                if (barrier != null) block(barrier.group);
                active.add(id);
                launches.remove(id);
                ships.remove(id);
                samples.remove(id);
                if (warned.add(id)) LogUtils.getLogger().warn("Skipping orbital gravity for ship {}: {}", id, failure.getMessage());
            }
        }
        coast.finishFrame(sequence);
        physicsBodies.keySet().retainAll(active);
        ships.keySet().retainAll(active);
        samples.keySet().retainAll(active);
        warned.retainAll(active);
        warnedCap.retainAll(active);
        rejections.keySet().retainAll(active);
        teleports.values().removeIf(p -> sequence - p.issued > 120);
    }
}
