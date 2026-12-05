package shipwrights.genesis.compat.vs;

import com.google.common.hash.Hashing;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import shipwrights.genesis.space.orbit.PatchedConicPropagator;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.primitives.AABBd;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import shipwrights.genesis.space.travel.CelestialTravel;
import org.valkyrienskies.core.impl.api.LoadedServerShipInternal;
import org.valkyrienskies.core.internal.world.VsiPhysLevel;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import shipwrights.genesis.config.GenesisServerConfig;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.orbit.ActiveOrbit;
import shipwrights.genesis.space.orbit.ClockedMotion;
import shipwrights.genesis.space.orbit.CoastArc;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.OrbitJump;
import shipwrights.genesis.space.orbit.OrbitalFrame;
import shipwrights.genesis.space.orbit.OrbitalClock;
import shipwrights.genesis.space.orbit.StateVector;
import shipwrights.genesis.compat.vs.CoastLedger.Group;
import shipwrights.genesis.compat.vs.CoastLedger.Member;

import java.nio.charset.StandardCharsets;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.ArrayList;
import java.util.Arrays;
import shipwrights.genesis.space.math.OBB;
import java.util.ArrayDeque;
import shipwrights.genesis.compat.vs.CoastLedger.Reservation;
import java.util.Iterator;
import java.util.ConcurrentModificationException;
import java.util.LinkedHashSet;
import java.util.function.Predicate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

final class CoastTracking {
    record Frame(Epoch epoch, long serial, long game, long day, long sequence, boolean cycling, double rate,
            StateVector state, Quaterniondc rotation, Vector3dc spin, String primary, int revision) {}
    record Restore(long generation, long issued, Map<Long, Integer> revisions, Map<Long, OrbitJump.Landing> targets,
            Epoch epoch) {}
    private final ServerLevel level;
    private final String dimension;
    private final CoastLedger ledger;
    private final Set<Long> owned = new HashSet<>();
    private final Map<Long, Frame> good = new HashMap<>();
    private final Map<Long, Integer> still = new HashMap<>();
    private final Map<Long, Long> due = new HashMap<>();
    private final Map<Long, Restore> restoring = new HashMap<>();
    private final Set<Long> released = new HashSet<>();
    private final Set<Long> near = new HashSet<>();
    private final Map<Long, Long> firstSeen = new HashMap<>();
    private final Map<Long, Long> lastProjection = new HashMap<>();
    private final Map<Long, Frame> frame = new HashMap<>();
    private final Map<Long, Long> movedAt = new HashMap<>();
    private final Map<Long, Boolean> residency = new HashMap<>();
    private CelestialOrbitalSnapshot model;
    private String fingerprint;
    private long tick, game, day, physicsSequence;
    private record GroupFrame(List<Long> ids, List<Frame> frames) {}
    private final Map<Long, GroupFrame> coherent = new HashMap<>();
    private Set<Long> ground = Set.of();
    private final CoastIndex index = new CoastIndex();
    private final CoastLeases leases;
    private final Set<Long> follow = new HashSet<>();
    private final Map<Long, Long> wake = new HashMap<>();
    private final Map<Long, Long> predictAt = new HashMap<>();
    private final Set<Long> interactions = new HashSet<>();
    private final ArrayDeque<Reservation> reservations;
    private final LinkedHashSet<Long> mutationQueue = new LinkedHashSet<>();
    private Iterator<ServerShip> scan;
    private final ArrayDeque<Long> ring = new ArrayDeque<>();
    private final Map<Long, Long> serviced = new HashMap<>();
    private final LinkedHashSet<Long> urgent = new LinkedHashSet<>();
    private final NavigableMap<Long, Long> roots = new TreeMap<>();
    private final long[] batchTimes = new long[128];
    private int batchSamples;
    long[] batchMicros() {
        var data = Arrays.copyOf(batchTimes, Math.min(batchSamples, batchTimes.length));
        Arrays.sort(data);
        return data;
    }
    private long oldest;
    interface ProjectionProbe {
        void after(long group, int member, boolean rollback);
    }
    private ProjectionProbe probe;
    void projectionProbe(ProjectionProbe probe) {
        this.probe = probe;
    }
    private void apply(long id, List<ProjectionBatch.Member> members) {
        if (probe == null) {
            ProjectionBatch.apply(members, mutations);
            return;
        }
        var observed = new ArrayList<ProjectionBatch.Member>();
        for (int i = 0; i < members.size(); i++) {
            int index = i;
            var member = members.get(i);
            observed.add(new ProjectionBatch.Member() {
                public void write(boolean rollback) {
                    if (rollback) probe.after(id, index, true);
                    member.write(rollback);
                    if (!rollback) probe.after(id, index, false);
                }
                public boolean matches(boolean rollback) {
                    return member.matches(rollback);
                }
            });
        }
        ProjectionBatch.apply(observed, mutations);
    }
    private final MutationBudget mutations = new MutationBudget(32);
    private final Set<Long> oversized = new HashSet<>();
    private final Map<Long, Group> projectedArc;
    private final Map<Long, String> blocked = new HashMap<>();

    int yardMisses(long id) {
        return missingYard.getOrDefault(id, 0);
    }
    Frame lossFrame(long id) {
        return lossFrames.get(id);
    }
    boolean leased(long id) {
        return leases.active(id);
    }
    boolean obstructed(long id) {
        return blocked.containsKey(id);
    }
    void close() {
        leases.clear();
    }
    boolean retry(long root) {
        if (!ledger.groups.containsKey(root)) return false;
        var gravity = VsCompat.gravityService;
        if (gravity != null) ledger.groups.get(root).members().forEach(m -> gravity.resetCoastEncounter(m.id()));
        blocked.remove(root);
        leases.retry(root);
        urgent.add(root);
        ledger.setDirty();
        return true;
    }
    String status() {
        return "mutationDebt=" + mutations.debt() + ", queue=" + ring.size() + ", oldestTicks=" + oldest
                + ", coasting=" + ledger.groups.size() + ", leases=" + leases.active() + ", blocked=" + blocked
                + ", retries=" + leases.retries;
    }
    private boolean requestLease(Group g, List<ServerShip> ships, boolean yard) {
        return leases.request(g.id(), activationColumns(ships, yard), game);
    }
    private Set<CoastLeases.Column> activationColumns(List<ServerShip> ships, boolean yard) {
        var columns = new HashSet<CoastLeases.Column>();
        for (var ship : ships) {
            if (yard) {
                if (ship.getActiveChunksSet().getSize() > CoastLeases.MAX_COLUMNS) return Set.of();
                ship.getActiveChunksSet().forEach(
                        (x, z) -> columns.add(new CoastLeases.Column(level, new ChunkPos(x, z))));
            }
            var p = ship.getTransform().getPositionInWorld();
            var c = new ChunkPos(BlockPos.containing(p.x(), p.y(), p.z()));
            for (int x = -1; x <= 1; x++)
                for (int z = -1; z <= 1; z++)
                    columns.add(new CoastLeases.Column(level, new ChunkPos(c.x + x, c.z + z)));
        }
        return columns;
    }

    private long forecastTicks() {
        return 5L + (ring.size() + 15L) / 16L;
    }

    private void forecast(Group g) {
        long horizon = forecastTicks();
        double dt = horizon / 20.0;
        var end = g.arc().epoch().plus(dt);
        var motion = clockMotion(g);
        var system = model.reachableDuringJump(model, g.global(), g.arc().primary(), g.arc().epoch(),
                                  g.arc().epoch().plus(Math.max(2, dt)), g.arc().epoch())
                             .expandedArrivals(g.radius());
        var span = CoastIndex.envelope(game, game + horizon, g.global().position(), g.global().velocity(),
                system.accelerationBound(motion, g.arc().epoch(), end), g.radius() + 16);
        index.put(g.id(), span);
        var near = index.query(g.id(), span);
        if (!near.complete() || !near.groups().isEmpty()) {
            interactions.add(g.id());
            interactions.addAll(near.groups());
        }
        var result = PatchedConicPropagator.advance(
                system, motion, g.arc().primary(), g.arc().relative(), g.arc().epoch(), g.arc().epoch().plus(2), 1024);
        if (result.status() == PatchedConicPropagator.Status.ARRIVAL) {
            long arrival = game + (long) Math.floor(20 * result.epoch().since(g.arc().epoch()));
            wake.put(g.id(), Math.max(game, arrival - 40));
        }
        predictAt.put(g.id(),
                result.events().isEmpty() ? game + 5
                                          : game
                                + Math.max(1,
                                        (long) Math.floor(20 * result.events().get(0).epoch().since(g.arc().epoch()))));
    }

    private final Map<Long, Integer> missingYard = new HashMap<>();
    private final Map<Long, Frame> lossFrames = new HashMap<>();
    private final Set<Long> interruptedLoss = new HashSet<>();
    private final Map<Long, GroupFrame> lossGroups = new HashMap<>();
    private record Moment(long game, long day, boolean cycling, Epoch sky) {}
    private Moment previous, current;
    private double intervalRate = Double.NaN;
    private boolean barrier, jump;

    private void publishClock(ShipOrbitGravity gravity) {
        if (current != null && current.game() == game && current.day() == day && current.cycling() == cycling()) return;
        previous = current;
        var base = Epoch.ofTicks(day);
        var sample = gravity == null ? null : gravity.travelStep();
        var sky = base;
        if (previous != null && !cycling() && previous.day() == day)
            sky = previous.sky();
        else if (sample != null) {
            double lead = sample.end().since(base);
            if (lead >= -OrbitalClock.MAX_LAG && lead <= OrbitalClock.MAX_LEAD) sky = sample.end();
        }
        current = new Moment(game, day, cycling(), sky);
        jump = previous != null
                && new OrbitalClock.Publication(day, cycling())
                           .jumpFrom(new OrbitalClock.Publication(previous.day(), previous.cycling()));
        if (previous == null) {
            barrier = true;
            return;
        }
        if (!jump && current.sky().compareTo(previous.sky()) < 0)
            current = new Moment(game, day, cycling(), previous.sky());
        double dt = Epoch.ofTicks(game).since(Epoch.ofTicks(previous.game()));
        double rate = dt == 0 ? 0 : current.sky().since(previous.sky()) / dt;
        barrier = jump || previous.cycling() != cycling() || Math.abs(rate - intervalRate) > 1e-9
                || !Double.isFinite(intervalRate);
        intervalRate = rate;
    }

    CoastTracking(ServerLevel level, CoastLedger ledger) {
        this(level, ledger, false);
    }

    CoastTracking(ServerLevel level, CoastLedger ledger, boolean handback) {
        this.level = level;
        this.ledger = ledger;
        reservations = ledger.reservations;
        leases = new CoastLeases(handback ? ledger.handbackRetries : ledger.retries, handback, ledger::setDirty);
        projectedArc = ledger.projections;
        if (!ledger.clock.isEmpty()) {
            var c = ledger.clock.lastEntry().getValue();
            current = new Moment(c.game(), c.day(), c.cycling(), c.sky());
        }
        dimension = VSGameUtilsKt.getDimensionId(level);
        ledger.groups.values().forEach(g -> {
            ring.add(g.id());
            index.track(g.id());
            g.members().forEach(m -> {
                owned.add(m.id());
                roots.put(m.id(), g.id());
            });
        });
    }

    Long navigationNeighbour(long id, boolean forward) { return forward ? roots.higherKey(id) : roots.lowerKey(id); }

    CoastLedger.Group navigationGroup(long id) {
        var root=roots.get(id);
        if (root==null || !owns(id) || ledger.cursors.getOrDefault(root,ledger.serial)!=ledger.serial) return null;
        var g=ledger.groups.get(root);
        var checkpoint=projectedArc.get(root);
        if(g==null || blocked.containsKey(root) || ledger.arrivals.containsKey(root)) return null;
        return g.problem()==null && checkpoint!=null && checkpoint.generation()==g.generation() && checkpoint.game()>g.game()
                && ledger.projectedThrough.getOrDefault(root,-1L)==ledger.serial ? checkpoint : g;
    }

    boolean owns(long id) {
        return owned.contains(id) && !released.contains(roots.get(id));
    }

    void observe(
            PhysShip body, Epoch epoch, long sequence, String primary, int revision, boolean cycling, double rate) {
        if (owns(body.getId())) return;
        var k = body.getKinematics();
        var frame = new Frame(epoch, ledger.serial, game, day, sequence, cycling, rate,
                new StateVector(k.getPosition(), k.getVelocity()), new Quaterniond(k.getRotation()),
                new Vector3d(k.getAngularVelocity()), primary, revision);
        this.frame.put(body.getId(), frame);
        var old = good.get(body.getId());
        if (old != null && old.revision == revision && frame.state.position().equals(old.state.position())
                && frame.state.velocity().lengthSquared() > 1e-8) {
            still.merge(body.getId(), 1, (a, b) -> Math.min(20, a + b));
        } else {
            good.put(body.getId(), frame);
            still.remove(body.getId());
            if (old != null && old.revision() == revision && !old.state().position().equals(frame.state().position()))
                movedAt.put(body.getId(), sequence);
        }
    }

    void finishFrame(long sequence) {
        physicsSequence = sequence;
        var processed = new HashSet<Long>();
        for (var entry : frame.entrySet()) {
            long id = entry.getKey();
            if (entry.getValue().sequence() != sequence || !ShipConnections.joined(dimension, id) || !processed.add(id))
                continue;
            var group = ShipConnections.group(dimension, id, ground);
            if (group.size() == 1 || group.contains(ShipConnections.ANCHOR)) continue;
            processed.addAll(group);
            if (group.stream().allMatch(m -> frame.get(m) != null && frame.get(m).sequence() == sequence)
                    && group.stream().anyMatch(m -> movedAt.getOrDefault(m, -1L) == sequence)) {
                var ids = new TreeSet<>(group);
                coherent.put(ids.first(), new GroupFrame(List.copyOf(ids), ids.stream().map(frame::get).toList()));
            }
        }
        frame.clear();
    }

    private boolean resident(ServerShip s) {
        boolean[] ready = {s.getActiveChunksSet().getSize() > 0};
        s.getActiveChunksSet().forEach((x, z) -> {
            if (ready[0] && level.getChunkSource().getChunkNow(x, z) == null) ready[0] = false;
        });
        return ready[0];
    }

    private void model(CelestialOrbitalSnapshot snapshot) {
        if (model == snapshot) return;
        var registry = level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var text = new StringBuilder("genesis-coast-v1:").append(GenesisServerConfig.customCelestialSpeedBound());
        registry.entrySet()
                .stream()
                .sorted(Comparator.comparing(e -> e.getKey().location()))
                .forEach(e
                        -> text.append('|')
                                .append(e.getKey().location())
                                .append('=')
                                .append(Celestial.CODEC.encodeStart(JsonOps.INSTANCE, e.getValue())
                                                .getOrThrow(false, s -> { throw new IllegalStateException(s); })));
        snapshot.system().bodies().forEach(b -> text.append('|').append(b));
        fingerprint = Hashing.sha256().hashString(text, StandardCharsets.UTF_8).toString();
        model = snapshot;
    }

    void update(CelestialOrbitalSnapshot snapshot, boolean flush, boolean handback, ShipOrbitGravity gravity) {
        model(snapshot);
        reachCache.clear();
        game = level.getGameTime();
        mutations.begin(game);
        day = level.dayTime();
        var beforePublication = current;
        publishClock(gravity);
        if (current != beforePublication) {
            if (jump) {
                index.invalidate();
                interruptedLoss.addAll(lossFrames.keySet());
            }
            ledger.clock.put(++ledger.serial,
                    new CoastLedger.Clock(current.game(), current.day(), current.cycling(), current.sky(), jump));
            ledger.setDirty();
        }
        var world = VSGameUtilsKt.getShipObjectWorld(level);
        if (game % 64 == 0) {
            good.keySet().removeIf(id -> owns(id) || world.getAllShips().getById(id) == null);
            lossFrames.keySet().retainAll(good.keySet());
            interruptedLoss.retainAll(lossFrames.keySet());
            Predicate<GroupFrame> stale = group
                    -> group.ids().stream().anyMatch(id -> !good.containsKey(id))
                    || !ShipConnections.group(dimension, group.ids().get(0), ground).equals(Set.copyOf(group.ids()));
            coherent.values().removeIf(stale);
            lossGroups.values().removeIf(stale);
            long oldestFrame = ledger.serial;
            for (var group : lossGroups.values())
                for (var f : group.frames()) oldestFrame = Math.min(oldestFrame, f.serial());
            for (var f : lossFrames.values()) oldestFrame = Math.min(oldestFrame, f.serial());
            for (var f : good.values()) oldestFrame = Math.min(oldestFrame, f.serial());
            for (var group : coherent.values())
                for (var f : group.frames()) oldestFrame = Math.min(oldestFrame, f.serial());
            ledger.trimClock(oldestFrame);
            if (!ledger.clock.isEmpty()) {
                long watermark = ledger.clock.firstEntry().getValue().game();
                if (reservations.removeIf(r -> r.until() < watermark)) ledger.setDirty();
            }
        }
        for (long root : released) {
            var g = ledger.groups.remove(root);
            if (g != null) {
                forget(g);
                ledger.setDirty();
            }
        }
        released.clear();
        leases.tick(game);
        follow.removeIf(id -> !leases.active(id));
        if (!flush && !handback) {
            tick++;
            var seen = new HashSet<Long>();
            ground = Set.copyOf(world.getDimensionToGroundBodyIdImmutable().values());
            for (int inspected = 0; inspected < 32; inspected++) {
                if (scan == null) scan = world.getAllShips().iterator();
                ServerShip s;
                try {
                    if (!scan.hasNext()) {
                        scan = null;
                        break;
                    }
                    s = scan.next();
                } catch (ConcurrentModificationException changed) {
                    scan = null;
                    break;
                }
                if (dimension.equals(s.getChunkClaimDimension()) && !owns(s.getId())
                        && world.getLoadedShips().getById(s.getId()) != null) {
                    var at = s.getTransform().getPositionInWorld();
                    prioritize(at.x(), at.y(), at.z());
                }
                if (!dimension.equals(s.getChunkClaimDimension()) || s.isStatic() || owns(s.getId())
                        || !seen.add(s.getId()))
                    continue;
                long since = firstSeen.computeIfAbsent(s.getId(), id -> tick);
                if (tick - since < 5) continue;
                var ids = ShipConnections.group(dimension, s.getId(), ground);
                seen.addAll(ids);
                if (ids.size() > GenesisServerConfig.maxCoastGroupMembers()) {
                    long root = ids.stream().mapToLong(Long::longValue).min().orElseThrow();
                    if (oversized.add(root))
                        LogUtils.getLogger().warn("VS retains group {} ({} members, coast limit {})", root, ids.size(),
                                GenesisServerConfig.maxCoastGroupMembers());
                    continue;
                }
                if (ids.contains(ShipConnections.ANCHOR) || ids.stream().anyMatch(this::owns) || !gravity.canCoast(ids))
                    continue;
                var members = new ArrayList<ServerShip>();
                boolean loss = false, stopped = true;
                for (long id : new TreeSet<>(ids)) {
                    var m = world.getAllShips().getById(id);
                    if (m == null || m.isStatic() || !dimension.equals(m.getChunkClaimDimension())) break;
                    members.add(m);
                    boolean[] any = {false};
                    m.getActiveChunksSet().forEach((x, z) -> {
                        if (!any[0]) any[0] = level.getChunkSource().getChunkNow(x, z) != null;
                    });
                    int absent = any[0] ? 0 : Math.min(3, missingYard.getOrDefault(id, 0) + 1);
                    missingYard.put(id, absent);
                    if (absent == 1 && good.containsKey(id)) lossFrames.put(id, good.get(id));
                    if (absent == 0) {
                        lossFrames.remove(id);
                        interruptedLoss.remove(id);
                    }
                    loss |= absent >= 3;
                    boolean movingRecently = physicsSequence - movedAt.getOrDefault(id, Long.MIN_VALUE / 2) < 3;
                    stopped &= !movingRecently && (absent >= 3 || still.getOrDefault(id, 0) >= 6);
                }
                if (members.size() == ids.size() && ids.size() > 1) {
                    long root = members.get(0).getId();
                    var snapshotFrame = coherent.get(root);
                    if (ids.stream().allMatch(id -> missingYard.getOrDefault(id, 0) == 0))
                        lossGroups.remove(root);
                    else if (snapshotFrame != null && ids.equals(Set.copyOf(snapshotFrame.ids())))
                        lossGroups.putIfAbsent(root, snapshotFrame);
                }
                if (loss && stopped && members.size() == ids.size()) capture(members, loss);
            }
        }

        if (!flush || handback) {
            for (var player : level.players()) prioritize(player.getX(), player.getY(), player.getZ());
        }
        var scheduled = new LinkedHashSet<Group>();
        int remaining = Math.min(16, ring.size());
        for (var it = mutationQueue.iterator(); it.hasNext() && scheduled.size() < 1;) {
            var pending = ledger.groups.get(it.next());
            it.remove();
            if (pending != null) scheduled.add(pending);
        }
        for (var it = urgent.iterator(); it.hasNext() && scheduled.size() < 8;) {
            long id = it.next();
            it.remove();
            var g = ledger.groups.get(id);
            if (g != null) scheduled.add(g);
        }
        for (int i = 0; i < remaining; i++) {
            long id = ring.removeFirst();
            var g = ledger.groups.get(id);
            if (g != null) {
                ring.addLast(id);
                scheduled.add(g);
            }
        }
        oldest = ring.isEmpty() ? 0 : Math.max(0, game - serviced.getOrDefault(ring.peekFirst(), game));
        if (game % 200 == 0 && ring.size() > 16)
            LogUtils.getLogger().info("Orbital work queue {} groups, oldest service {} ticks", ring.size(), oldest);

        for (var g : scheduled) {
            serviced.put(g.id(), game);
            if (TRAVEL_INCIDENT.equals(g.problem())) {
                blocked.put(g.id(), TRAVEL_INCIDENT);
                continue;
            }
            boolean repairing = partial(g);
            try {
                if (!dimension.equals(g.dimension())) throw new IllegalStateException("Coast dimension mismatch");
                var ids = new HashSet<Long>();
                g.members().forEach(m -> ids.add(m.id()));
                var ships = new ArrayList<ServerShip>();
                boolean allReady = true, topologyChanged = false, gone = false;
                for (var member : g.members()) {
                    var data = world.getAllShips().getById(member.id());
                    if (data == null || !dimension.equals(data.getChunkClaimDimension())) {
                        gone = true;
                        continue;
                    }
                    var loaded = world.getLoadedShips().getById(member.id());
                    var s = loaded == null ? data : loaded;
                    ships.add(s);
                    topologyChanged |= s.isStatic();
                    allReady &= loaded != null && resident(s);
                }
                topologyChanged |=
                        !ShipConnections.group(dimension, g.id(), world.getDimensionToGroundBodyIdImmutable().values())
                                 .equals(ids);
                if (gone || topologyChanged) {
                    if (repairing) continue;
                    handBack(g, ships, !topologyChanged, "membership, static state or anchor changed");
                    continue;
                }
                if (!fingerprint.equals(g.fingerprint())) {
                    if (repairing) continue;
                    if (handback) {
                        handBack(g, ships, true, "orbital data changed; using last certified global state");
                        continue;
                    }
                    throw new IllegalStateException("Celestial fingerprint changed");
                }
                long cursor = ledger.cursors.getOrDefault(g.id(), ledger.serial);
                if (g.problem() == null && cursor < ledger.serial) {
                    int count = 0;

                    for (var clock : ledger.clock.tailMap(cursor, false).entrySet()) {
                        var c = clock.getValue();
                        if (c.game() >= g.game()) {
                            g = advance(g, new Moment(c.game(), c.day(), c.cycling(), c.sky()), c.jump());
                        }
                        cursor = clock.getKey();
                        if (++count == Math.max(16, forecastTicks() + 1)) break;
                    }
                    ledger.cursors.put(g.id(), cursor);
                    ledger.groups.put(g.id(), g);
                    ledger.setDirty();
                    if (cursor < ledger.serial) continue;
                }

                if (repairing) {
                    if (!mutations.ordinary()) {
                        mutationQueue.add(g.id());
                        continue;
                    }
                    var checkpoint = projectedArc.get(g.id());
                    if (checkpoint != null && restore(checkpoint, ships)) {
                        ledger.groups.put(g.id(), g.quarantine(null));
                        ledger.setDirty();
                    }
                    continue;
                }
                if (g.problem() != null) {
                    if (handback && !repairing) {
                        handBack(g, ships, true, "quarantine: " + g.problem());
                        continue;
                    }
                    if (!flush && !barrier && tick % 20 != 0) continue;
                    LogUtils.getLogger().debug("Retrying orbital group {} after revalidation", ids);
                    g = g.quarantine(null);
                    if (!repairing) {
                        ledger.groups.put(g.id(), g);
                        ledger.setDirty();
                    }
                }
                if (g.arc().contact() != null || handback || flush) {
                    long horizon = forecastTicks();
                    index.put(g.id(),
                            CoastIndex.envelope(game, game + horizon, g.global().position(), g.global().velocity(),
                                    model.system().accelerationBound(
                                            clockMotion(g), g.arc().epoch(), g.arc().epoch().plus(horizon / 20.0)),
                                    g.radius()));
                } else if (jump || game >= predictAt.getOrDefault(g.id(), Long.MIN_VALUE))
                    forecast(evaluate(g));
                var witness = ledger.arrivals.get(g.id());
                if (witness != null && !handback) {
                    if (flush) continue;
                    if (land(g, witness, ships, ids, allReady)) {
                        forget(g);
                        ledger.groups.remove(g.id());
                        ledger.setDirty();
                    }
                    continue;
                }
                var attempt = restoring.get(g.id());
                if (attempt != null && !flush && !handback && tick - attempt.issued() < 20 && allReady) {
                    if (barrier) {
                        ledger.groups.put(g.id(), evaluate(g));
                        ledger.setDirty();
                    }
                    continue;
                }
                boolean motionResumed = resumed(g);
                if (attempt != null) {
                    restoring.remove(g.id());
                    if (!allReady) {
                        residency.put(g.id(), false);
                    } else if (tick - attempt.issued() >= 20) {
                        boolean matches = ships.stream().allMatch(
                                s -> matches(s, attempt.targets().get(s.getId()), projected.get(s.getId())));
                        if (motionResumed || matches) {
                            handBack(g, ships, false,
                                    matches ? "certified restore after late revision"
                                            : "native integration resumed before revision acknowledgement");
                            continue;
                        }
                        LogUtils.getLogger().warn(
                                "Resident orbital group {} did not acknowledge its restore; recomputing from its orbit",
                                ids);
                    }
                }
                boolean before = residency.getOrDefault(g.id(), false);
                residency.put(g.id(), allReady);
                boolean interaction = interactions.remove(g.id());
                boolean imminent = game >= wake.getOrDefault(g.id(), Long.MAX_VALUE);
                boolean close = near(g, ships);
                if ((imminent || interaction || close) && !allReady && !flush && !handback && g.arc().contact() == null)
                    requestLease(g, ships, true);
                boolean approach = close && near.add(g.id());
                if (!close) near.remove(g.id());
                boolean activate = g.arc().contact() == null && allReady
                        && (attempt != null || !before || approach || imminent || interaction || motionResumed);
                boolean skip = !repairing && !flush && !handback && !approach && !activate
                        && (tick < due.getOrDefault(g.id(), 0L));
                if (skip && !barrier) continue;
                var pose = evaluate(g);
                if (!handback && ledger.arrivals.containsKey(g.id())) continue;
                boolean projecting = !skip;
                Placement proof = null;
                if (projecting && !mutations.ordinary()) {
                    mutationQueue.add(g.id());
                    continue;
                }
                if (projecting) {
                    if (correctNative(g, ships, ids)) continue;
                    var missing = new HashSet<CoastLeases.Column>();
                    proof = certify(g, pose, ships, ids, missing);
                    if (!handback && ledger.arrivals.containsKey(g.id())) continue;
                    if (proof == null) {
                        if (blocked.putIfAbsent(g.id(), "Uncertified orbital placement") == null)
                            LogUtils.getLogger().warn("Holding orbital projection {} at {} (missing columns: {})",
                                    g.id(), ships.get(0).getTransform().getPositionInWorld(), missing.size());
                        if (!missing.isEmpty() && !flush)
                            leases.request(g.id(), missing, game);
                        else if (handback && missing.isEmpty())
                            handBack(g, ships, true, "obstructed orbital path; verified checkpoint");

                        continue;
                    }
                }
                if (!repairing
                        && (barrier || flush || pose.arc().contact() != null || g.cycling() != cycling()
                                || Math.abs(pose.arc().epoch().since(g.arc().epoch())) > 30)) {
                    ledger.groups.put(g.id(), pose);
                    ledger.setDirty();
                }
                if (skip) continue;
                pose = proof.pose();
                var batch = new ArrayList<ProjectionBatch.Member>();
                var targets = new HashMap<Long, OrbitJump.Landing>();
                var revisions = new HashMap<Long, Integer>();
                var global = pose.arc().global(clockMotion(pose), pose.arc().epoch());
                for (int i = 0; i < ships.size(); i++) {
                    var s = ships.get(i);
                    var m = pose.members().get(i);

                    var p = global.position().add(m.offset(), new Vector3d());
                    var v = global.velocity().add(m.residual(), new Vector3d());
                    batch.add(ProjectionBatch.member(
                            world, s, dimension, new ProjectionBatch.Pose(p, m.rotation(), v, m.spin())));
                    var state = new StateVector(p, v);
                    var primary = pose.arc().primary();
                    targets.put(m.id(),
                            new OrbitJump.Landing(primary,
                                    OrbitalFrame.relative(state, primary, clockMotion(pose), pose.arc().epoch()), state,
                                    false));
                }
                long started = System.nanoTime();
                apply(g.id(), batch);
                if (batch.size() > 1)
                    batchTimes[batchSamples++ % batchTimes.length] =
                            (System.nanoTime() - started) / batch.size() / 1000;
                ledger.projectedThrough.put(g.id(), proof.through());
                ledger.setDirty();
                projectedArc.put(g.id(), pose);
                reserve(proof);
                blocked.remove(g.id());
                if (proof.through() < ledger.serial) {
                    due.remove(g.id());
                    continue;
                }
                if (repairing) {
                    ledger.groups.put(g.id(), pose);
                    ledger.setDirty();
                }
                for (var member : pose.members())
                    if (world.getLoadedShips().getById(member.id()) instanceof LoadedServerShipInternal internal)
                        revisions.put(member.id(), internal.getShipTeleportId());
                if (handback) {
                    forget(g);
                    ledger.groups.remove(g.id());
                    ledger.setDirty();
                } else if (!repairing && activate && pose.arc().contact() == null && revisions.size() == ships.size())
                    restoring.put(g.id(),
                            new Restore(g.generation(), tick, Map.copyOf(revisions), Map.copyOf(targets),
                                    pose.arc().epoch()));
                if (!handback) {
                    due.put(g.id(), tick + GenesisServerConfig.orbitalProjectionInterval());
                    lastProjection.put(g.id(), tick);
                }

            } catch (RuntimeException failure) {
                restoring.remove(g.id());
                if (repairing) {
                    LogUtils.getLogger().debug("Repair still pending for orbital group {}", g.id(), failure);
                    continue;
                }
                if (failure instanceof ProjectionBatch.Partial) {
                    ledger.groups.put(g.id(), g.quarantine(failure.toString()));
                    ledger.setDirty();
                    LogUtils.getLogger().error(
                            "Partial orbital projection for group {}; ledger retains ownership until verified repair",
                            g.id(), failure);
                    continue;
                }
                if (handback) {
                    LogUtils.getLogger().warn("Handback deferred for group {}", g.id(), failure);
                    continue;
                }
                if (g.quarantine(failure.toString()).equals(ledger.groups.get(g.id()))) continue;
                ledger.groups.put(g.id(), g.quarantine(failure.toString()));
                ledger.setDirty();
                LogUtils.getLogger().error(
                        "Orbital group {} members {} quarantined: {}. Restore the previous datapack to "
                                + "retry, or restart with orbitalMechanics off for last-certified handback.",
                        g.id(), g.members().stream().map(Member::id).toList(), failure.toString());
            }
        }
    }

    private static final String TRAVEL_INCIDENT = "Unverified dimensional transfer";

    private static boolean partial(Group group) {
        return group.problem() != null && group.problem().contains("Partial orbital projection");
    }

    private boolean land(Group group, Group witness, List<ServerShip> ships, Set<Long> ids, boolean ready) {
        if (!mutations.ordinary()) {
            mutationQueue.add(group.id());
            return false;
        }
        if (!leases.eligible(group.id(), game)) return false;
        if (correctNative(group, ships, ids)) return false;
        var missing = new HashSet<CoastLeases.Column>();
        var source = certify(group, witness, ships, ids, missing);
        if (source != null && source.pose() != witness) {
            var waypoint = source.pose();
            var batch = new ArrayList<ProjectionBatch.Member>();
            var world = VSGameUtilsKt.getShipObjectWorld(level);
            for (int i = 0; i < ships.size(); i++) {
                var member = waypoint.members().get(i);
                batch.add(ProjectionBatch.member(world, ships.get(i), dimension,
                        new ProjectionBatch.Pose(waypoint.global().position().add(member.offset(), new Vector3d()),
                                member.rotation(), waypoint.global().velocity().add(member.residual(), new Vector3d()),
                                member.spin())));
            }
            apply(group.id(), batch);
            reserve(source);
            projectedArc.put(group.id(), waypoint);
            ledger.projectedThrough.put(group.id(), source.through());
            ledger.setDirty();
            return false;
        }
        if (source == null) {
            if (!missing.isEmpty())
                leases.request(group.id(), missing, game);
            else
                leases.reject(group.id(), game, "historical approach not certified");
            return false;
        }

        var loaded = new ArrayList<LoadedServerShip>();
        var poses = new HashMap<Long, TravelHistory.Pose>();
        for (var m : witness.members()) {
            var s = VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips().getById(m.id());
            if (s == null) {
                requestLease(group, ships, true);
                return false;
            }
            loaded.add(s);
            poses.put(m.id(),
                    new TravelHistory.Pose(witness.global().position().add(m.offset(), new Vector3d()), m.rotation(),
                            witness.global().velocity().add(m.residual(), new Vector3d()), m.spin(), 0));
        }
        var destination = CelestialTravel.destinations(level, CelestialOrbitalSnapshot.time(witness.arc().epoch()))
                                  .stream()
                                  .filter(d -> d.id().toString().equals(witness.arc().contact()))
                                  .findFirst()
                                  .orElseThrow();
        var landing = ShipTravel.landingPlacement(destination, loaded, poses);
        var destinationCells = new ArrayList<AABB>();
        var needed = new HashSet<>(activationColumns(ships, true));
        boolean oversizedYard = needed.isEmpty();
        boolean needsLease = !ready;
        String targetDimension = VSGameUtilsKt.getDimensionId(destination.level());
        for (var ship : loaded) {
            var position = poses.get(ship.getId()).position();
            var target = landing.rotation()
                                 .transform(position.sub(landing.reference(), new Vector3d()))
                                 .add(landing.target());
            double r = OrbitPlacement.hullRadius(ship);
            var box = new AABB(
                    target.x() - r, target.y() - r, target.z() - r, target.x() + r, target.y() + r, target.z() + r);
            destinationCells.add(box);
            missing.clear();
            if (reserved(group.id(), targetDimension, witness.game(), game, box)
                    || !OrbitPlacement.clear(destination.level(), ids, targetDimension, box, missing)) {
                if (missing.isEmpty()) {
                    leases.reject(group.id(), game, "landing obstructed");
                    return false;
                }
                needsLease = true;
            }
            int x0 = Math.floorDiv((int) Math.floor(box.minX - 1e-7) - 1, 16),
                x1 = Math.floorDiv((int) Math.floor(box.maxX + 1e-7) + 1, 16);
            int z0 = Math.floorDiv((int) Math.floor(box.minZ - 1e-7) - 1, 16),
                z1 = Math.floorDiv((int) Math.floor(box.maxZ + 1e-7) + 1, 16);
            for (int x = x0; x <= x1 && needed.size() <= CoastLeases.MAX_COLUMNS; x++)
                for (int z = z0; z <= z1 && needed.size() <= CoastLeases.MAX_COLUMNS; z++)
                    needed.add(new CoastLeases.Column(destination.level(), new ChunkPos(x, z)));
        }
        if (needsLease) {
            if (oversizedYard || needed.size() > CoastLeases.MAX_COLUMNS)
                leases.reject(
                        group.id(), game, "combined source and destination landing footprint exceeds lease capacity");
            else
                leases.request(group.id(), needed, game);
            return false;
        }
        var clock = new OrbitalClock.Step(witness.arc().epoch(), witness.arc().epoch(), witness.rate());
        reserve(source);
        reserve(group.id(), targetDimension, witness.game(), game, new OrbitPlacement.Corridor(destinationCells));
        mutations.charge(ships.size());
        var service = VsCompat.gravityService;
        if (service != null) ids.forEach(service::resetCoastEncounter);
        var outcome = ShipTravel.catchUp(level, destination, loaded, clock, poses);
        if (outcome == ShipTravel.Outcome.INCIDENT) {
            ledger.groups.put(group.id(), group.quarantine(TRAVEL_INCIDENT));
            blocked.put(group.id(), TRAVEL_INCIDENT);
            leases.release(group.id());
            ledger.setDirty();
        } else if (outcome == ShipTravel.Outcome.HELD)
            leases.reject(group.id(), game, "active travel vetoed or failed");
        return outcome == ShipTravel.Outcome.COMMITTED;
    }
    boolean landingReady(List<LoadedServerShip> group, ServerLevel to, ShipTravel.ArrivalPlacement landing,
            Map<Long, TravelHistory.Pose> poses) {
        long root = group.stream().mapToLong(LoadedServerShip::getId).min().orElseThrow();
        if (!follow.contains(root)) return true;
        var missing = new HashSet<CoastLeases.Column>();
        var ids = new HashSet<Long>();
        group.forEach(s -> ids.add(s.getId()));
        for (var ship : group) {
            var m = poses.get(ship.getId());
            var p = m == null ? ship.getTransform().getPositionInWorld() : m.position();
            var target = landing.rotation().transform(p.sub(landing.reference(), new Vector3d())).add(landing.target());
            double r = OrbitPlacement.hullRadius(ship);
            if (!OrbitPlacement.clear(to, ids, VSGameUtilsKt.getDimensionId(to),
                        new AABB(target.x - r, target.y - r, target.z - r, target.x + r, target.y + r, target.z + r),
                        missing)) {
                if (!missing.isEmpty()) leases.request(root, missing, game);
                return false;
            }
        }
        return true;
    }
    void landed(Set<Long> ids) {
        for (var id : ids)
            if (follow.remove(id)) {
                leases.release(id);
                leases.retry(id);
            }
    }
    boolean jumpClear(long member, String dim, AABB box, long from, long until) {
        var envelope = new CoastIndex.Span(Math.min(from, until), Math.max(from, until), box);
        var q = index.query(member, envelope);
        return covered(member, envelope) && q.complete() && q.groups().isEmpty()
                && !reserved(member, dim, envelope.from(), envelope.until(), box)
                && OrbitPlacement.clear(level, Set.of(member), dim, box);
    }

    private boolean reserved(long self, String dim, long from, long until, AABB box) {
        return reservations.stream().anyMatch(r
                -> r.group() != self && dim.equals(r.dimension()) && from <= r.until() && r.from() <= until
                        && r.corridor().cells().stream().anyMatch(box::intersects));
    }

    private void reserve(long id, String dim, long from, long until, OrbitPlacement.Corridor corridor) {
        reservations.addLast(new Reservation(id, dim, from, until, corridor));
        ledger.setDirty();
    }

    private record Reach(Group anchor, long until, AABB box) {}
    private final Map<Long, Reach> reachCache = new HashMap<>();
    private boolean covered(long self, CoastIndex.Span query) {
        for (long id : index.missing(self, query.from(), query.until())) {
            var group = ledger.groups.get(id);
            if (group == null) continue;
            var anchor = projectedArc.getOrDefault(id, group);
            if (query.until() <= anchor.game()) continue;
            var cached = reachCache.get(id);
            if (cached != null && cached.anchor() == anchor && cached.until() >= query.until()) {
                if (cached.box().intersects(query.bounds()) && !historicalClear(anchor, query)) return false;
                continue;
            }

            double elapsed = 0;
            var epoch = anchor.arc().epoch();
            long at = anchor.game();
            double maxRate = Math.max(1, anchor.rate());
            long changes = 1;
            for (var clock :
                    ledger.clock.tailMap(ledger.projectedThrough.getOrDefault(id, ledger.serial), false).values()) {
                double dt = Math.abs(Epoch.ofTicks(clock.game()).since(Epoch.ofTicks(at)));
                double sky = Math.abs(clock.sky().since(epoch));
                if (dt > 0 && !clock.jump()) maxRate = Math.max(maxRate, sky / dt);
                elapsed += dt + sky + (clock.jump() ? dt * maxRate : 0);
                changes += 2;
                at = clock.game();
                epoch = clock.sky();
            }
            long until = Math.max(query.until(), game + forecastTicks());
            elapsed += Math.abs(Epoch.ofTicks(until).since(Epoch.ofTicks(at))) + OrbitalClock.MAX_LAG
                    + OrbitalClock.MAX_LEAD;
            var time = anchor.arc().epoch();
            var system = model.reachableDuringJump(
                    model, anchor.global(), anchor.arc().primary(), time, time.plus(elapsed * maxRate), time);
            var motion = new ClockedMotion(model, time, maxRate);
            double acceleration = system.accelerationBound(motion, time, time.plus(elapsed));
            double frameSpeed = 0;
            for (var body : system.bodies())
                frameSpeed = Math.max(
                        frameSpeed, motion.relativeSpeedBound(body.id(), Optional.empty(), time, time.plus(elapsed)));
            double reach = anchor.radius()
                    + elapsed
                            * (anchor.global().velocity().length() + 2 * changes * frameSpeed
                                    + 0.5 * acceleration * elapsed);
            if (!Double.isFinite(reach)) return false;
            var p = anchor.global().position();
            var box = new AABB(p.x(), p.y(), p.z(), p.x(), p.y(), p.z()).inflate(Math.nextUp(reach));
            reachCache.put(id, new Reach(anchor, until, box));
            if (box.intersects(query.bounds()) && !historicalClear(anchor, query)) return false;
        }
        return true;
    }

    private boolean historicalClear(Group anchor, CoastIndex.Span query) {
        if (query.until() > game || !fingerprint.equals(anchor.fingerprint()) || anchor.problem() != null) return false;
        var last = anchor;
        long cursor = ledger.projectedThrough.getOrDefault(anchor.id(), ledger.serial);
        for (var entry : ledger.clock.tailMap(cursor, false).entrySet()) {
            var c = entry.getValue();
            if (entry.getKey() != ++cursor || c.game() < last.game()) return false;
            var next = advance(last, new Moment(c.game(), c.day(), c.cycling(), c.sky()), c.jump(), false);
            if (next.game() >= query.from()
                    && !legClear(last, next, c.jump(), b -> !b.intersects(query.bounds()), new ArrayList<>()))
                return false;
            if (next.game() >= query.until()) return true;
            last = next;
        }
        return false;
    }

    private boolean matches(ServerShip ship, OrbitJump.Landing target, Frame observed) {
        if (target == null || observed == null || observed.sequence() < physicsSequence - 1) return false;
        var p = target.global().position();
        var v = target.global().velocity();
        double distance = Math.max(1e-6, 8 * Math.ulp(p.length()));
        double twist = Math.max(1e-6, 8 * Math.ulp((float) v.length()));
        return p.distance(ship.getTransform().getPositionInWorld()) <= distance
                && v.distance(ship.getVelocity()) <= twist && p.distance(observed.state().position()) <= distance
                && v.distance(observed.state().velocity()) <= twist;
    }

    private void handBack(Group g, List<ServerShip> ships, boolean restoreGlobal, String reason) {
        if (restoreGlobal) {
            var verified = projectedArc.get(g.id());
            if (verified == null || !restore(verified, ships)) return;
        }
        forget(g);
        ledger.groups.remove(g.id());
        ledger.setDirty();
        LogUtils.getLogger().warn(
                "Handed orbital group {} to VS at {} state: {}. An orbital discontinuity is possible.", g.id(),
                restoreGlobal ? "last certified global" : "observed native", reason);
    }

    private boolean correctNative(Group g, List<ServerShip> ships, Set<Long> ids) {
        var checkpoint = projectedArc.get(g.id());
        if (checkpoint == null) return false;
        var delta =
                checkpoint.global().position().sub(ships.get(0).getTransform().getPositionInWorld(), new Vector3d());
        if (delta.length() <= 16) return false;
        delta.normalize(16);
        var moves = new ArrayList<ProjectionBatch.Member>();
        var boxes = new ArrayList<AABB>();
        for (var s : ships) {
            var p = s.getTransform().getPositionInWorld();
            var q = p.add(delta, new Vector3d());
            var b = new AABB(p.x(), p.y(), p.z(), q.x(), q.y(), q.z()).inflate(OrbitPlacement.hullRadius(s));
            var missing = new HashSet<CoastLeases.Column>();
            var span = new CoastIndex.Span(game, game, b);
            var other = index.query(g.id(), span);
            if (!OrbitPlacement.clear(level, ids, dimension, b, missing) || !covered(g.id(), span) || !other.complete()
                    || !other.groups().isEmpty() || reserved(g.id(), dimension, game, game, b)) {
                if (!missing.isEmpty()) leases.request(g.id(), missing, game);
                return true;
            }
            boxes.add(b);
            moves.add(ProjectionBatch.member(VSGameUtilsKt.getShipObjectWorld(level), s, dimension,
                    new ProjectionBatch.Pose(
                            q, s.getTransform().getShipToWorldRotation(), s.getVelocity(), s.getAngularVelocity())));
        }
        apply(g.id(), moves);
        reserve(g.id(), dimension, game, game, new OrbitPlacement.Corridor(boxes));
        return true;
    }

    private boolean restore(Group g, List<ServerShip> ships) {
        if (!mutations.ordinary()) {
            mutationQueue.add(g.id());
            return false;
        }
        var moves = new ArrayList<ProjectionBatch.Member>();
        var targets = new ArrayList<OBB>();
        var corridors = new ArrayList<AABB>();
        double distance = 0;
        for (var ship : ships)
            if (!ship.isStatic())
                for (var member : g.members())
                    if (ship.getId() == member.id())
                        distance = Math.max(distance,
                                ship.getTransform().getPositionInWorld().distance(
                                        g.global().position().add(member.offset(), new Vector3d())));
        double fraction = distance > 16 ? 16 / distance : 1;
        var ids = new HashSet<Long>();
        for (var ship : ships)
            if (!ship.isStatic() && g.members().stream().anyMatch(m -> m.id() == ship.getId())) ids.add(ship.getId());
        for (var ship : ships) {
            if (ship.isStatic()) continue;
            for (var m : g.members())
                if (m.id() == ship.getId()) {
                    var p = g.global().position().add(m.offset(), new Vector3d());
                    var v = g.global().velocity().add(m.residual(), new Vector3d());
                    var rotation = m.rotation();
                    if (fraction < 1) {
                        p = ship.getTransform().getPositionInWorld().lerp(p, fraction, new Vector3d());
                        rotation = ship.getTransform().getShipToWorldRotation();
                    }
                    var target = TravelHistory.Shape.of(ship).at(new TravelHistory.Pose(p, rotation, v, m.spin(), 0));
                    if (targets.stream().anyMatch(target::overlapsInterior)) {
                        blocked.put(g.id(), "Overlapping orbital repair targets");
                        return false;
                    }
                    targets.add(target);
                    var old = ship.getTransform().getPositionInWorld();
                    var box = new AABB(old.x(), old.y(), old.z(), p.x(), p.y(), p.z())
                                      .inflate(OrbitPlacement.hullRadius(ship));
                    var missing = new HashSet<CoastLeases.Column>();
                    var span = new CoastIndex.Span(game, game, box);
                    var nearby = index.query(g.id(), span);
                    if (!OrbitPlacement.clear(level, ids, dimension, box, missing)
                            || reserved(g.id(), dimension, game, game, box) || !nearby.complete()
                            || !nearby.groups().isEmpty() || !covered(g.id(), span)) {
                        if (!missing.isEmpty()) leases.request(g.id(), missing, game);
                        blocked.put(g.id(), "Recovery projection obstructed or unloaded");
                        return false;
                    }
                    corridors.add(box);
                    moves.add(ProjectionBatch.member(VSGameUtilsKt.getShipObjectWorld(level), ship, dimension,
                            new ProjectionBatch.Pose(p, rotation, v, m.spin())));
                }
        }
        apply(g.id(), moves);
        reserve(g.id(), dimension, game, game, new OrbitPlacement.Corridor(corridors));
        return fraction == 1;
    }

    private record Placement(Group pose, long from, long through, List<Reservation> segments) {
        Placement {
            segments = List.copyOf(segments);
        }
    }
    private void reserve(Placement placement) {
        reservations.addAll(placement.segments());
        ledger.setDirty();
    }

    private Placement certify(
            Group anchor, Group pose, List<ServerShip> ships, Set<Long> ids, Set<CoastLeases.Column> missing) {
        var start = projectedArc.getOrDefault(anchor.id(), anchor);
        double radius = Math.max(start.radius(), pose.radius());
        var origin = ships.get(0).getTransform().getPositionInWorld();
        var from = start.global().position();
        var to = pose.global().position();

        long[] interval = {start.game(), start.game()};
        Predicate<AABB> clear = b -> {
            missing.clear();
            if (!OrbitPlacement.clear(level, ids, dimension, b, missing)) return false;
            if (reserved(start.id(), dimension, interval[0], interval[1], b)) return false;
            var span = new CoastIndex.Span(interval[0], interval[1], b);
            if (!covered(start.id(), span)) return false;
            var other = index.query(start.id(), span);
            if (!other.complete()) return false;
            for (var otherId : other.groups()) {
                var bounds = index.bounds(otherId);
                if (bounds != null && b.intersects(bounds)) return false;
            }
            return true;
        };
        var correction = OrbitPlacement.line(origin, from, radius, clear);
        if (correction == null) return null;
        var segments = new ArrayList<Reservation>();
        segments.add(new Reservation(start.id(), dimension, interval[0], interval[1], correction));
        long cursor = ledger.projectedThrough.getOrDefault(start.id(), ledger.serial);
        if (cursor > ledger.serial) throw new IllegalStateException("Invalid projection cursor");
        long through = cursor;
        var last = start;
        boolean arrival = pose == ledger.arrivals.get(anchor.id());
        for (var entry : ledger.clock.tailMap(cursor, false).entrySet()) {
            var c = entry.getValue();
            if (arrival && c.game() > pose.game()) break;
            if (entry.getKey() != through + 1) throw new IllegalStateException("Missing orbital clock publication");
            if (c.game() < last.game()) throw new IllegalStateException("Unordered orbital clock publication");
            var point = new Moment(c.game(), c.day(), c.cycling(), c.sky());
            var end = advance(last, point, c.jump());
            interval[0] = last.game();
            interval[1] = end.game();
            var leg = new ArrayList<AABB>();
            if (arrival && end.arc().contact() != null && last.arc().contact() == null) {
                if (!arrivalClear(last, point, c.jump(), pose, clear, leg)) return null;
                segments.add(new Reservation(
                        start.id(), dimension, interval[0], interval[1], new OrbitPlacement.Corridor(leg)));
                return new Placement(pose, start.game(), entry.getKey(), segments);
            }
            if (!legClear(last, end, c.jump(), clear, leg)) {
                if (through == cursor && c.jump() && last.arc().contact() == null && !arrival) {
                    double dt = Epoch.ofTicks(point.game()).since(Epoch.ofTicks(last.game()));
                    var split = last.arc().epoch().plus(dt * last.rate());
                    double span = point.sky().since(split);
                    for (double part = span / 2; Math.abs(part) >= 1.0 / 60; part /= 2) {
                        var mid = advance(
                                last, new Moment(point.game(), point.day(), point.cycling(), split.plus(part)), true);
                        if (mid.arc().contact() != null) break;
                        leg.clear();
                        if (legClear(last, mid, true, clear, leg)) {
                            segments.add(new Reservation(
                                    start.id(), dimension, interval[0], interval[1], new OrbitPlacement.Corridor(leg)));
                            return new Placement(mid, start.game(), through, segments);
                        }
                    }
                }
                return through == cursor ? null : new Placement(last, start.game(), through, segments);
            }
            segments.add(
                    new Reservation(start.id(), dimension, interval[0], interval[1], new OrbitPlacement.Corridor(leg)));
            last = end;
            through = entry.getKey();
            if (through - cursor == 64 && through < ledger.serial)
                return new Placement(last, start.game(), through, segments);
        }
        if (arrival) return null;
        if (!last.arc().epoch().equals(pose.arc().epoch()) || last.game() != pose.game()) {
            interval[0] = last.game();
            interval[1] = pose.game();
            var leg = new ArrayList<AABB>();
            if (!legClear(last, pose, false, clear, leg)) return null;
            segments.add(
                    new Reservation(start.id(), dimension, interval[0], interval[1], new OrbitPlacement.Corridor(leg)));
        }
        if (!clear.test(new AABB(to.x(), to.y(), to.z(), to.x(), to.y(), to.z()).inflate(radius))) return null;
        return new Placement(pose, start.game(), through, segments);
    }

    private boolean arrivalClear(
            Group from, Moment point, boolean jump, Group witness, Predicate<AABB> clear, List<AABB> boxes) {
        double dt = Epoch.ofTicks(point.game()).since(Epoch.ofTicks(from.game()));
        Epoch start = from.arc().epoch();
        double rate = dt == 0 || jump ? from.rate() : Math.max(0, point.sky().since(start) / dt);
        var motion = new ClockedMotion(model, start, rate);
        var arc = new CoastArc(start, from.arc().primary(),
                OrbitalFrame.relative(from.global(), from.arc().primary(), motion, start), null);
        var leg = CoastEncounter.advance(level, model, from, arc, motion, dt);
        if (!arrivalLegClear(arc, motion, leg.elapsed(), from.radius(), clear, boxes)) return false;
        if (leg.arc().contact() == null && jump) {
            var split = start.plus(dt * rate);
            arc = new CoastArc(split, leg.arc().primary(), leg.arc().relative(), null);
            motion = new ClockedMotion(model, split, 1);
            leg = CoastEncounter.advance(level, model, from, arc, motion, point.sky().since(split));
            if (!arrivalLegClear(arc, motion, leg.elapsed(), from.radius(), clear, boxes)) return false;
        }
        if (!witness.arc().contact().equals(leg.arc().contact())) return false;
        var a = leg.global().position();
        var b = witness.global().position();
        var endpoint = new AABB(a.x(), a.y(), a.z(), b.x(), b.y(), b.z()).inflate(witness.radius());
        if (!clear.test(endpoint)) return false;
        boxes.add(endpoint);
        return true;
    }

    private boolean arrivalLegClear(
            CoastArc arc, ClockedMotion motion, double dt, double radius, Predicate<AABB> clear, List<AABB> boxes) {
        var start = arc.epoch();
        var system =
                model.reachableDuringJump(model, arc.global(motion, start), arc.primary(), start, start.plus(dt), start)
                        .activeTravel(CelestialTravel.ARRIVAL_DISTANCE);
        var corridor = OrbitPlacement.certify(dt, system.accelerationBound(motion, start, start.plus(dt)), radius,
                t -> arc.advance(system, motion, start.plus(t), 0).global(motion, start.plus(t)).position(), clear);
        if (corridor == null) return false;
        boxes.addAll(corridor.cells());
        return true;
    }

    private boolean legClear(Group from, Group to, boolean jumped, Predicate<AABB> clear, List<AABB> boxes) {
        double dt = Epoch.ofTicks(to.game()).since(Epoch.ofTicks(from.game()));
        if (dt < 0) return false;
        var start = from.arc().epoch();
        double rate = dt == 0 ? from.rate() : jumped ? from.rate() : Math.max(0, to.arc().epoch().since(start) / dt);
        var motion = new ClockedMotion(model, start, rate);
        var source = new CoastArc(start, from.arc().primary(),
                OrbitalFrame.relative(from.global(), from.arc().primary(), motion, start), from.arc().contact());
        double radius = Math.max(from.radius(), to.radius());
        if (!arcClear(source, motion, dt, radius, clear, boxes)) return false;
        if (jumped) {
            var split = start.plus(dt * rate);
            var before = source.advance(
                    model.system().activeTravel(CelestialTravel.ARRIVAL_DISTANCE), motion, start.plus(dt), radius);
            var jumpArc = new CoastArc(split, before.primary(), before.relative(), before.contact());
            return arcClear(
                    jumpArc, new ClockedMotion(model, split, 1), to.arc().epoch().since(split), radius, clear, boxes);
        }
        return true;
    }

    private boolean arcClear(CoastArc source, ClockedMotion motion, double duration, double radius,
            Predicate<AABB> check, List<AABB> boxes) {
        if (boxes.size() > 256) return false;
        var start = source.epoch();
        var end = start.plus(duration);
        var initial = source.global(motion, start);
        var system = model.reachableDuringJump(model, initial, source.primary(), start, end, start)
                             .activeTravel(CelestialTravel.ARRIVAL_DISTANCE);
        var acceleration = system.accelerationBound(motion, start, end);
        var result = OrbitPlacement.certify(duration, acceleration, radius,
                t
                -> source.advance(system, motion, start.plus(t), radius).global(motion, start.plus(t)).position(),
                check);
        if (result == null) return false;
        boxes.addAll(result.cells());
        return true;
    }

    private boolean cycling() {
        return level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
    }
    private ClockedMotion clockMotion(Group g) {
        return new ClockedMotion(model, g.arc().epoch(), g.rate());
    }
    private void prioritize(double x, double y, double z) {
        var span = new CoastIndex.Span(game, game + 2, new AABB(x - 96, y - 96, z - 96, x + 96, y + 96, z + 96));
        urgent.addAll(index.query(Long.MIN_VALUE, span).groups());
        int remaining = 32;
        var box = new AABBd(x - 96, y - 96, z - 96, x + 96, y + 96, z + 96);
        for (var s : VSGameUtilsKt.getShipObjectWorld(level).getAllShips().getIntersecting(box, dimension)) {
            var root = roots.get(s.getId());
            if (root != null) urgent.add(root);
            if (--remaining == 0) break;
        }
    }
    private boolean near(Group g, List<ServerShip> ships) {
        double horizon = Math.max(GenesisServerConfig.orbitalProjectionInterval(),
                                 tick - lastProjection.getOrDefault(g.id(), tick))
                / 20.0;
        double r = g.radius() + 96
                + horizon * (g.arc().relative().velocity().length() + GenesisServerConfig.customCelestialSpeedBound());
        var p = ships.get(0).getTransform().getPositionInWorld();
        for (var player : level.players())
            if (player.distanceToSqr(p.x(), p.y(), p.z()) <= r * r) return true;
        var box = new AABBd(p.x() - r, p.y() - r, p.z() - r, p.x() + r, p.y() + r, p.z() + r);
        for (var ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips().getIntersecting(box, dimension))
            if (!owns(ship.getId())) return true;
        return false;
    }
    private final Set<Long> moving = new HashSet<>();
    private final Map<Long, Frame> projected = new HashMap<>();
    void observeProjection(PhysShip body, int revision) {
        var k = body.getKinematics();
        var pose = new Frame(Epoch.at(0), ledger.serial, game, day, physicsSequence + 1, false, 0,
                new StateVector(k.getPosition(), k.getVelocity()), null, null, null, revision);
        var prev = projected.put(body.getId(), pose);
        if (prev != null && prev.revision == revision
                && prev.state.position().distanceSquared(pose.state.position()) > 1e-10)
            moving.add(body.getId());
    }
    private boolean resumed(Group g) {
        boolean result = false;
        for (var member : g.members()) result |= moving.remove(member.id());
        return result;
    }

    private void capture(List<ServerShip> ships, boolean loss) {
        var frames = new ArrayList<Frame>();
        for (var s : ships) {
            var frame = interruptedLoss.contains(s.getId()) ? lossFrames.get(s.getId()) : good.get(s.getId());
            if (frame == null) {
                if (!loss) return;
                frame = new Frame(current.sky(), ledger.serial, game, day, -1, cycling(), cycling() ? 1 : 0,
                        new StateVector(s.getTransform().getPositionInWorld(), s.getVelocity()),
                        new Quaterniond(s.getTransform().getShipToWorldRotation()),
                        new Vector3d(s.getAngularVelocity()), null, 0);
            }
            frames.add(frame);
        }
        var captureGroup = lossGroups.get(ships.get(0).getId());
        if (ships.size() > 1 && ships.stream().anyMatch(s -> interruptedLoss.contains(s.getId()))) {
            if (captureGroup == null || !captureGroup.ids().equals(ships.stream().map(ServerShip::getId).toList()))
                return;
            frames = new ArrayList<>(captureGroup.frames());
        }
        if (frames.size() > 1 && frames.stream().map(Frame::sequence).distinct().count() > 1) {
            var last = coherent.get(ships.get(0).getId());
            if (last == null || !last.ids().equals(ships.stream().map(ServerShip::getId).toList())) return;
            frames = new ArrayList<>(last.frames());
        }
        var first = frames.get(0);
        var motion = new ClockedMotion(model, first.epoch, first.rate());
        var primary = model.system().primaryAfterRebase(
                first.state.position(), first.epoch, motion, Optional.ofNullable(first.primary));
        var arc = new CoastArc(
                first.epoch, primary, OrbitalFrame.relative(first.state, primary, motion, first.epoch), null);
        var members = new ArrayList<Member>();
        double radius = 0;
        for (int i = 0; i < frames.size(); i++) {
            var s = ships.get(i);
            var f = frames.get(i);
            var offset = f.state.position().sub(first.state.position(), new Vector3d());
            members.add(new Member(s.getId(), offset, f.rotation, f.spin,
                    f.state.velocity().sub(first.state.velocity(), new Vector3d())));
            radius = Math.max(radius, offset.length() + OrbitPlacement.hullRadius(s));
        }
        var g = new Group(ledger.next++, dimension, fingerprint, arc, first.state(), first.game, first.day,
                first.cycling(), first.rate(), members, radius, null);
        ledger.groups.put(g.id(), g);
        ledger.setDirty();
        projectedArc.put(g.id(), g);
        ledger.projectedThrough.put(g.id(), first.serial());
        ledger.cursors.put(g.id(), first.serial());
        ring.addLast(g.id());
        index.track(g.id());
        members.forEach(m -> {
            owned.add(m.id());
            roots.put(m.id(), g.id());
        });
        members.forEach(m -> {
            good.remove(m.id());
            frame.remove(m.id());
            lossFrames.remove(m.id());
            interruptedLoss.remove(m.id());
        });
        lossGroups.remove(g.id());
        coherent.remove(g.id());
        residency.put(g.id(), !loss);
    }
    private Group evaluate(Group g) {
        if (g.game() == current.game() && g.arc().epoch().equals(current.sky()) && g.cycling() == current.cycling())
            return g;
        if (previous != null && previous.game() >= g.game()
                && (previous.game() != g.game() || !previous.sky().equals(g.arc().epoch()))) {
            g = advance(g, previous, false);
        }
        boolean shifted = previous == null ? new OrbitalClock.Publication(current.day(), current.cycling())
                                                     .jumpFrom(new OrbitalClock.Publication(g.day(), g.cycling()))
                        && current.game() - g.game() <= 1
                                           : jump;
        return advance(g, current, shifted);
    }
    private Group advance(Group g, Moment to, boolean timeJump) {
        return advance(g, to, timeJump, true);
    }
    private Group advance(Group g, Moment to, boolean timeJump, boolean recordWitness) {
        Epoch start = g.arc().epoch();
        Epoch now = to.sky();
        double dt = Epoch.ofTicks(to.game()).since(Epoch.ofTicks(g.game()));
        if (dt < 0) throw new IllegalStateException("Orbital game clock moved backward");
        double rate = dt == 0 ? g.rate() : timeJump ? g.rate() : Math.max(0, now.since(start) / dt);
        var motion = new ClockedMotion(model, start, rate);
        var source = g.arc().contact() != null
                ? g.arc()
                : new CoastArc(start, g.arc().primary(),
                          OrbitalFrame.relative(g.global(), g.arc().primary(), motion, start), null);
        var target = start.plus(dt);
        var leg = CoastEncounter.advance(level, model, g, source, motion, dt);
        var arc = leg.arc();
        double spinTime = leg.elapsed();
        StateVector global = leg.global();
        Epoch witness = start.plus(spinTime * rate);
        double witnessRate = rate;
        if (timeJump && arc.contact() == null) {
            var end = start.plus(dt * rate);
            var authored = new CoastArc(end, arc.primary(), arc.relative(), null);
            var second =
                    CoastEncounter.advance(level, model, g, authored, new ClockedMotion(model, end, 1), now.since(end));
            arc = second.arc();
            spinTime += second.elapsed();
            global = second.global();
            witness = end.plus(second.elapsed());
            witnessRate = 1;
            rate = to.cycling() ? 1 : 0;
        }
        var base = g.members().get(0).spin();
        var turn = rotation(base, spinTime);
        var members = new ArrayList<Member>();
        for (var m : g.members()) {
            var offset = turn.transform(m.offset(), new Vector3d());
            var orientation = rotation(m.spin(), spinTime).mul(m.rotation());
            members.add(
                    new Member(m.id(), offset, orientation, m.spin(), turn.transform(m.residual(), new Vector3d())));
        }
        if (g.arc().contact() == null && arc.contact() != null
                && model.system().body(arc.contact()).arrivalRadius().isPresent()) {
            var evidence = new CoastArc(witness, arc.primary(), arc.relative(), arc.contact());
            if (recordWitness)
                ledger.arrivals.putIfAbsent(g.id(),
                        new Group(g.generation(), dimension, fingerprint, evidence, global, to.game(), to.day(),
                                to.cycling(), witnessRate, members, g.radius(), null));
            arc = new CoastArc(arc.epoch(), arc.primary(), new StateVector(arc.relative().position(), new Vector3d()),
                    arc.contact());
            ledger.setDirty();
        }
        double nextRate = to.cycling() ? rate : 0;
        var nextMotion = new ClockedMotion(model, now, nextRate);
        if (arc.contact() != null) global = OrbitalFrame.global(arc.relative(), arc.primary(), nextMotion, now);
        arc = new CoastArc(
                now, arc.primary(), OrbitalFrame.relative(global, arc.primary(), nextMotion, now), arc.contact());
        return new Group(g.generation(), dimension, g.fingerprint(), arc, global, to.game(), to.day(), to.cycling(),
                nextRate, members, g.radius(), g.problem());
    }
    static Quaterniond rotation(Vector3dc spin, double dt) {
        double rate = spin.length();
        return rate == 0 ? new Quaterniond()
                         : new Quaterniond().rotationAxis(rate * dt, spin.x() / rate, spin.y() / rate, spin.z() / rate);
    }
    void acknowledge(VsiPhysLevel world, TeleportRevision revision, Map<Long, ActiveOrbit> active) {
        if (revision == null) return;
        for (var entry : List.copyOf(restoring.entrySet())) {
            var g = ledger.groups.get(entry.getKey());
            var r = entry.getValue();
            if (g == null || g.generation() != r.generation()) continue;
            var ids = r.revisions().keySet();
            boolean ok = r.revisions().entrySet().stream().allMatch(x -> {
                var b = world.getShipById(x.getKey());
                return b != null && !b.isStatic() && ShipConnections.group(dimension, x.getKey(), ground).equals(ids)
                        && revision.read(b) == x.getValue();
            });
            if (!ok) continue;
            r.targets().forEach((id, landing) -> {
                var a = new ActiveOrbit(landing.primary().orElse(null));
                a.resume(landing, r.epoch());
                active.put(id, a);
            });
            if (leases.active(g.id())) follow.add(g.id());
            restoring.remove(g.id());
            released.add(g.id());
        }
    }
    private void forget(Group g) {
        ledger.projectedThrough.remove(g.id());
        ledger.arrivals.remove(g.id());
        ledger.cursors.remove(g.id());
        serviced.remove(g.id());
        urgent.remove(g.id());
        index.remove(g.id());
        if (!follow.contains(g.id())) {
            leases.release(g.id());
            leases.retry(g.id());
        }
        interactions.remove(g.id());
        wake.remove(g.id());
        predictAt.remove(g.id());
        mutationQueue.remove(g.id());
        projectedArc.remove(g.id());
        blocked.remove(g.id());
        lastProjection.remove(g.id());
        restoring.remove(g.id());
        due.remove(g.id());
        residency.remove(g.id());
        near.remove(g.id());
        ledger.handbackRetries.remove(g.id());
        for (var m : g.members()) {
            missingYard.remove(m.id());
            owned.remove(m.id());
            roots.remove(m.id());
            good.remove(m.id());
            still.remove(m.id());
            moving.remove(m.id());
            projected.remove(m.id());
        }
    }
}
