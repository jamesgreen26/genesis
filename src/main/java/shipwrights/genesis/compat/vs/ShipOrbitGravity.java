package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.phys.AABB;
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
import shipwrights.genesis.space.orbit.OrbitJump;
import shipwrights.genesis.space.orbit.OrbitalClock;
import shipwrights.genesis.space.orbit.OrbitalClock.Jumps.Request;
import shipwrights.genesis.space.orbit.OrbitalFrame;
import shipwrights.genesis.space.orbit.OrbitalSystem;
import shipwrights.genesis.space.orbit.StateVector;
import shipwrights.genesis.space.travel.CelestialTravel;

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
    private final Map<Long, ActiveOrbit> ships = new HashMap<>();
    private record Pending(Epoch epoch, OrbitJump.Landing landing, StateVector before, Integer revision, long issued, long gameIssued, long sourceSequence, double delta) {}
    private record Plan(LoadedServerShip ship, Pending pending, AABB box) {}
    private boolean jumping;
    private final OrbitalClock.Jumps requests = new OrbitalClock.Jumps();
    private final TeleportRevision revisions = TeleportRevision.resolve();
    record Rejection(String reason, long sequence, StateVector actual) {}
    private final Map<Long, Rejection> rejections = new HashMap<>();
    synchronized Rejection rejection(long id) { return rejections.get(id); }
    private record Launch(int revision, String body, StateVector target, PhysShip previous, long issued, Set<Long> group) {}
    private final Map<Long, PhysShip> physicsBodies = new HashMap<>();
    private final Map<Long, Launch> launches = new HashMap<>();
    private final SurfaceShips departed = new SurfaceShips();

    synchronized boolean canTravel(Set<Long> ids) {
        return !jumping && !awaitingLandingClock && ids.stream().noneMatch(id -> teleports.containsKey(id) || launches.containsKey(id));
    }

    synchronized void crossed(LoadedServerShip ship, String body, boolean launch, Set<Long> ids) {
        long id = ship.getId();
        ships.remove(id);
        samples.remove(id);
        if (launch) {
            departed.launched(id);
            launches.put(id, new Launch(((LoadedServerShipInternal) ship).getShipTeleportId(), body,
                    new StateVector(ship.getTransform().getPositionInWorld(), ship.getVelocity()), physicsBodies.get(id), publications, Set.copyOf(ids)));
        } else {
            departed.landed(id);
            launches.remove(id);
        }
    }

    private synchronized boolean canStartJump(long id) { return !launches.containsKey(id) && !departed.contains(id); }

    private long publications, minimumCapture;
    private Request captureRequest;
    private boolean awaitingLandingClock;
    private final Map<Long, Pending> teleports = new HashMap<>();
    private final Set<Long> warned = new HashSet<>();
    private final Set<Long> warnedCap = new HashSet<>();
    private OrbitalClock.Step travelStep;
    synchronized OrbitalClock.Step travelStep() {
        return generation == OrbitalMode.snapshot().orElse(null) && !jumping && !awaitingLandingClock ? travelStep : null;
    }
    private final OrbitalClock clock = new OrbitalClock();
    private CelestialOrbitalSnapshot generation;
    private OrbitalSystem activeSystem;
    private CelestialMotion motion;
    private OrbitalClock.Publication publication;

    private final Map<Long, Sample> samples = new HashMap<>();
    private long sequence;

    record Sample(Epoch start, long day, boolean cycling, String primary, StateVector actual, StateVector reference, long sequence, double dt, long landingSource, StateVector landingSeed, double jumpDelta, double rate, boolean rebased, Vector3dc residual) {}

    synchronized Sample sample(long id) { return samples.get(id); }

    ShipOrbitGravity(ServerLevel level, double cap, ShipGravityStep integrator) {
        this.level = level;
        this.dimension = VSGameUtilsKt.getDimensionId(level);
        this.cap = cap;
        this.integrator = integrator;
    }

    @SubscribeEvent
    public void gameTick(TickEvent.LevelTickEvent event) {
        if (event.level == level && event.phase == TickEvent.Phase.END) publish();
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
            var world = VSGameUtilsKt.getShipObjectWorld(level);
            launches.entrySet().removeIf(e -> publications - e.getValue().issued > 120 || world.getAllShips().getById(e.getKey()) == null);
            departed.reconcile(id -> world.getAllShips().getById(id) != null);
            teleports.entrySet().removeIf(e -> publications - e.getValue().gameIssued > 120);
            previous = generation == snapshot ? publication : null;
            if (generation != snapshot) requests.reset();
            job = revisions == null ? null : requests.observe(next, sequence, publications);
            if (job != null || !teleports.isEmpty() || generation != snapshot) travelStep = null;
            if (!teleports.isEmpty()) { jumping = false; return; }
            if (awaitingLandingClock && teleports.isEmpty()) awaitingLandingClock = false;
            if (job != null && captureRequest != job) {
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
        for (var ship : world.getLoadedShips()) {
            if (!dimension.equals(ship.getChunkClaimDimension()) || ship.isStatic()) continue;
            long id = ship.getId();
            try {
                if (ShipConnections.group(dimension, id, world.getDimensionToGroundBodyIdImmutable().values()).size() != 1)
                    throw new IllegalArgumentException("Connected group destination not certified");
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
                AABB box = JumpPlacement.destination(ship, landing.global().position());
                if (!JumpPlacement.clear(level, ship, box) || plans.stream().anyMatch(plan -> plan.box.intersects(box)))
                    throw new IllegalArgumentException("Destination hull obstructed or unloaded");
                plans.add(new Plan(ship, new Pending(to, landing, actual, null, at.sequence, publications, at.sequence, delta), box));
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
                        || !JumpPlacement.clear(level, ship, JumpPlacement.destination(ship, target.position())))
                    throw new IllegalArgumentException("Destination or connections changed");
                var data = VSGameUtilsKt.getVsCore().newShipTeleportData(target.position(), ship.getTransform().getShipToWorldRotation(),
                        target.velocity(), ship.getAngularVelocity(), dimension, null, null);
                int before = internal.getShipTeleportId();
                synchronized (this) {
                    var latest = samples.get(ship.getId());
                    var source = plan.pending.before;
                    double span = latest == null ? 0 : (latest.sequence - plan.pending.sourceSequence) * latest.dt;
                    if (latest == null || latest.actual.velocity().distance(source.velocity()) > 1e-7
                            || latest.actual.position().distance(source.position().fma(span, source.velocity(), new Vector3d())) > 1e-4)
                        throw new IllegalStateException("New external impulse during jump calculation");
                }
                world.teleportShip(ship, data);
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
        return revision == launch.revision || revision != 0 && revision - launch.revision > 0
                || revision == 0 && body != launch.previous;
    }

    synchronized boolean departed(long id) { return departed.contains(id); }

    synchronized void tick(PhysTickEvent event) {
        if (!(event.getWorld() instanceof VsiPhysLevel world) || !dimension.equals(world.getDimension()) || motion == null) return;
        if (awaitingLandingClock && !teleports.isEmpty()) {
            var pending = teleports.values().iterator().next();
            clock.restart(pending.epoch, publication);
        }
        var interval = clock.sample(publication, event.getDelta());
        travelStep = jumping || awaitingLandingClock ? null : interval;
        Epoch epoch = interval.start();
        sequence++;
        var stepMotion = interval.motion(motion);
        Set<Long> waiting = new HashSet<>();
        for (var entry : launches.entrySet()) {
            var body = world.getShipById(entry.getKey());
            var launch = entry.getValue();
            if (body == null || body.isStatic() || !acknowledged(body, launch)) waiting.addAll(launch.group);
        }
        Set<Long> active = new HashSet<>();
        for (PhysShip body : world.getAllPhysShips()) {
            long id = ShipConnections.ANCHOR;
            try {
                id = body.getId();
                if (body.isStatic()) continue;
                active.add(id);
                physicsBodies.put(id, body);
                if (departed.contains(id) || waiting.contains(id)) continue;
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
                if (jumping) {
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
                integrator.applyPatched(orbit, body, actual, activeSystem, stepMotion, epoch, cap, event.getDelta());
                if (orbit.safetyOverride() && warnedCap.add(id))
                    LogUtils.getLogger().warn("Surface safety takes precedence over the gravity speed cap for ship {}", id);
                samples.put(id, new Sample(epoch, publication.day(), publication.cycling(), orbit.primary(), actual, orbit.globalReference(), sequence, event.getDelta(), landingSource, landingSource < 0 ? null : pending.before, jumpDelta, interval.rate(), orbit.rebased(), orbit.discrepancy()));
            } catch (RuntimeException failure) {
                active.add(id);
                launches.remove(id);
                ships.remove(id);
                samples.remove(id);
                if (warned.add(id)) LogUtils.getLogger().warn("Skipping orbital gravity for ship {}: {}", id, failure.getMessage());
            }
        }
        physicsBodies.keySet().retainAll(active);
        ships.keySet().retainAll(active);
        samples.keySet().retainAll(active);
        warned.retainAll(active);
        warnedCap.retainAll(active);
        rejections.keySet().retainAll(active);
        teleports.values().removeIf(p -> sequence - p.issued > 120);
    }
}
