package shipwrights.genesis.compat.vs;

import com.google.common.hash.Hashing;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.primitives.AABBd;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.api.ships.ServerShip;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

final class CoastTracking {
    record Frame(Epoch epoch, long game, long day, long sequence, boolean cycling,double rate, StateVector state, Quaterniondc rotation, Vector3dc spin,
            String primary, int revision) {}
    record Restore(
            long generation, long issued, Map<Long, Integer> revisions, Map<Long, OrbitJump.Landing> targets, Epoch epoch) {}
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
    private final Map<Long, Integer> missingYard = new HashMap<>();
    private record Moment(long game, long day, boolean cycling, Epoch sky) {}
    private Moment previous, current;
    private double intervalRate = Double.NaN;
    private boolean barrier, jump;

    private void publishClock(ShipOrbitGravity gravity) {
        if (current != null && current.game() == game && current.day() == day && current.cycling() == cycling())
            return;
        previous = current;
        var base = Epoch.ofTicks(day);
        var sample = gravity == null ? null : gravity.travelStep();
        var sky = base;
        if (previous != null && !cycling() && previous.day() == day)
            sky = previous.sky();
        else if (sample != null) {
            double lead = sample.end().since(base);
            if (lead >= -OrbitalClock.MAX_LAG && lead <= OrbitalClock.MAX_LEAD)
                sky = sample.end();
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
        this.level = level;
        this.ledger = ledger;
        dimension = VSGameUtilsKt.getDimensionId(level);
        ledger.groups.values().forEach(g -> g.members().forEach(m -> owned.add(m.id())));
    }

    boolean owns(long id) {
        return owned.contains(id);
    }

    void observe(PhysShip body, Epoch epoch, long sequence, String primary, int revision, boolean cycling, double rate) {
        if (owns(body.getId()))
            return;
        var k = body.getKinematics();
        var frame = new Frame(epoch, game, day, sequence, cycling,rate, new StateVector(k.getPosition(), k.getVelocity()),
                new Quaterniond(k.getRotation()), new Vector3d(k.getAngularVelocity()), primary, revision);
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
            if (entry.getValue().sequence() != sequence || !processed.add(id))
                continue;
            var group = ShipConnections.group(dimension, id, ground);
            if (group.size() == 1 || group.contains(ShipConnections.ANCHOR))
                continue;
            processed.addAll(group);
            if (group.stream().allMatch(m -> frame.get(m) != null && frame.get(m).sequence() == sequence)
                    && group.stream().anyMatch(m -> movedAt.getOrDefault(m, -1L) == sequence)) {
                var ids = new TreeSet<>(group);
                coherent.put(ids.first(), new GroupFrame(List.copyOf(ids), ids.stream().map(frame::get).toList()));
            }
        }
    }

    private boolean resident(ServerShip s) {
        boolean[] ready = {s.getActiveChunksSet().getSize() > 0};
        s.getActiveChunksSet().forEach((x, z) -> {
            if (ready[0] && level.getChunkSource().getChunkNow(x, z) == null)
                ready[0] = false;
        });
        return ready[0];
    }

    private void model(CelestialOrbitalSnapshot snapshot) {
        if (model == snapshot)
            return;
        var registry = level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var text = new StringBuilder("genesis-coast-v1:").append(GenesisServerConfig.customCelestialSpeedBound());
        registry.entrySet()
                .stream()
                .sorted(Comparator.comparing(e -> e.getKey().location()))
                .forEach(e
                        -> text.append('|')
                                .append(e.getKey().location())
                                .append('=')
                                .append(Celestial.CODEC.encodeStart(JsonOps.INSTANCE, e.getValue()).getOrThrow(false, s -> {
                                    throw new IllegalStateException(s);
                                })));
        snapshot.system().bodies().forEach(b -> text.append('|').append(b));
        fingerprint = Hashing.sha256().hashString(text, StandardCharsets.UTF_8).toString();
        model = snapshot;
    }

    void update(CelestialOrbitalSnapshot snapshot, boolean flush, boolean handback, ShipOrbitGravity gravity) {
        model(snapshot);
        game = level.getGameTime();
        day = level.dayTime();
        publishClock(gravity);
        var world = VSGameUtilsKt.getShipObjectWorld(level);
        for (long root : released) {
            var g = ledger.groups.remove(root);
            if (g != null)
                ledger.setDirty();
        }
        released.clear();
        if (!flush && !handback) {
            tick++;
            var present = new HashSet<Long>();
            for (var s : world.getAllShips())
                if (dimension.equals(s.getChunkClaimDimension()))
                    present.add(s.getId());
            missingYard.keySet().retainAll(present);
            firstSeen.keySet().retainAll(present);
            good.keySet().retainAll(present);
            frame.keySet().retainAll(present);
            still.keySet().retainAll(present);
            movedAt.keySet().retainAll(present);
            var seen = new HashSet<Long>();
            ground = Set.copyOf(world.getDimensionToGroundBodyIdImmutable().values());
            coherent.keySet().retainAll(present);
            for (var s : world.getAllShips()) {
                if (!dimension.equals(s.getChunkClaimDimension()) || s.isStatic() || owns(s.getId()) || !seen.add(s.getId()))
                    continue;
                long since = firstSeen.computeIfAbsent(s.getId(), id -> tick);
                if (tick - since < 5)
                    continue;
                var ids = ShipConnections.group(dimension, s.getId(), ground);
                seen.addAll(ids);
                if (ids.contains(ShipConnections.ANCHOR) || ids.stream().anyMatch(this::owns) || !gravity.canCoast(ids))
                    continue;
                var members = new ArrayList<ServerShip>();
                boolean loss = false, stopped = true;
                for (long id : new TreeSet<>(ids)) {
                    var m = world.getAllShips().getById(id);
                    if (m == null || m.isStatic() || !dimension.equals(m.getChunkClaimDimension()))
                        break;
                    members.add(m);
                    boolean[] any = {false};
                    m.getActiveChunksSet().forEach((x, z) -> {
                        if (!any[0])
                            any[0] = level.getChunkSource().getChunkNow(x, z) != null;
                    });
                    int absent = any[0] ? 0 : Math.min(3, missingYard.getOrDefault(id, 0) + 1);
                    missingYard.put(id, absent);
                    loss |= absent >= 3;
                    boolean movingRecently = physicsSequence - movedAt.getOrDefault(id, Long.MIN_VALUE / 2) < 3;
                    stopped &= !movingRecently && (absent >= 3 || still.getOrDefault(id, 0) >= 6);
                }
                if (stopped && members.size() == ids.size())
                    capture(members, loss);
            }
        }
        int budget = 32;
        var scheduled = new ArrayList<>(ledger.groups.values());
        scheduled.sort(Comparator.comparingLong(g -> due.getOrDefault(g.id(), Long.MIN_VALUE)));
        for (var g : scheduled) {
            try {
                if (!dimension.equals(g.dimension()))
                    throw new IllegalStateException("Coast dimension mismatch");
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
                    var connected = ShipConnections.group(
                            dimension, s.getId(), world.getDimensionToGroundBodyIdImmutable().values());
                    topologyChanged |= s.isStatic() || !connected.equals(ids);
                    allReady &= loaded != null && resident(s);
                }
                if (gone || topologyChanged) {
                    handBack(g, ships, !topologyChanged, "membership, static state or anchor changed");
                    continue;
                }
                if (!fingerprint.equals(g.fingerprint())) {
                    if (handback) {
                        handBack(g, ships, true, "orbital data changed; using last certified global state");
                        continue;
                    }
                    throw new IllegalStateException("Celestial fingerprint changed");
                }
                if (g.problem() != null) {
                    if (handback) {
                        handBack(g, ships, true, "quarantine: " + g.problem());
                        continue;
                    }
                    if (!flush && !barrier && tick % 20 != 0)
                        continue;
                    LogUtils.getLogger().debug("Retrying orbital group {} after revalidation", ids);
                    g = g.quarantine(null);
                    ledger.groups.put(g.id(), g);
                    ledger.setDirty();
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
                boolean close = near(g, ships);
                boolean approach = close && near.add(g.id());
                if (!close)
                    near.remove(g.id());
                boolean activate =
                        g.arc().contact() == null && allReady && (attempt != null || !before || approach || motionResumed);
                boolean skip = !flush && !handback && !approach && !activate
                        && (tick < due.getOrDefault(g.id(), 0L) || budget <= 0);
                if (skip && !barrier)
                    continue;
                var pose = evaluate(g);
                if (barrier || flush || pose.arc().contact() != null || g.cycling() != cycling()
                        || Math.abs(pose.arc().epoch().since(g.arc().epoch())) > 30) {
                    ledger.groups.put(g.id(), pose);
                    ledger.setDirty();
                }
                if (skip)
                    continue;
                var targets = new HashMap<Long, OrbitJump.Landing>();
                var revisions = new HashMap<Long, Integer>();
                var global = pose.arc().global(clockMotion(pose), pose.arc().epoch());
                for (int i = 0; i < ships.size(); i++) {
                    var s = ships.get(i);
                    var m = pose.members().get(i);
                    var old = world.getLoadedShips().getById(m.id());
                    var p = global.position().add(m.offset(), new Vector3d());
                    var v = global.velocity().add(m.residual(), new Vector3d());
                    ShipTeleport.teleport(world, s, p, m.rotation(), v, m.spin(), dimension, false);
                    var state = new StateVector(p, v);
                    var primary = pose.arc().primary();
                    targets.put(m.id(),
                            new OrbitJump.Landing(primary,
                                    OrbitalFrame.relative(state, primary, clockMotion(pose), pose.arc().epoch()), state,
                                    false));
                    if (old instanceof LoadedServerShipInternal internal)
                        revisions.put(m.id(), internal.getShipTeleportId());
                }
                if (handback) {
                    forget(g);
                    ledger.groups.remove(g.id());
                    ledger.setDirty();
                } else if (activate && pose.arc().contact() == null && revisions.size() == ships.size())
                    restoring.put(g.id(),
                            new Restore(
                                    g.generation(), tick, Map.copyOf(revisions), Map.copyOf(targets), pose.arc().epoch()));
                if (!handback) {
                    due.put(g.id(), tick + GenesisServerConfig.orbitalProjectionInterval());
                    lastProjection.put(g.id(), tick);
                }
                budget -= ships.size();
            } catch (RuntimeException failure) {
                if (handback) {
                    var available = new ArrayList<ServerShip>();
                    for (var m : g.members()) {
                        var s = world.getAllShips().getById(m.id());
                        if (s != null && dimension.equals(s.getChunkClaimDimension()))
                            available.add(s);
                    }
                    handBack(g, available, true, "recovery after " + failure);
                    continue;
                }
                if (g.quarantine(failure.toString()).equals(ledger.groups.get(g.id())))
                    continue;
                ledger.groups.put(g.id(), g.quarantine(failure.toString()));
                ledger.setDirty();
                LogUtils.getLogger().error("Orbital group {} members {} quarantined: {}. Restore the previous datapack to "
                                           + "retry, or restart with orbitalMechanics off for last-certified handback.",
                        g.id(), g.members().stream().map(Member::id).toList(), failure.toString());
            }
        }
    }

    private boolean matches(ServerShip ship, OrbitJump.Landing target, Frame observed) {
        if (target == null || observed == null || observed.sequence() < physicsSequence - 1)
            return false;
        var p = target.global().position();
        var v = target.global().velocity();
        double distance = Math.max(1e-6, 8 * Math.ulp(p.length()));
        double twist = Math.max(1e-6, 8 * Math.ulp((float) v.length()));
        return p.distance(ship.getTransform().getPositionInWorld()) <= distance && v.distance(ship.getVelocity()) <= twist
                && p.distance(observed.state().position()) <= distance && v.distance(observed.state().velocity()) <= twist;
    }

    private void handBack(Group g, List<ServerShip> ships, boolean restoreGlobal, String reason) {
        for (var ship : ships) {
            if (!restoreGlobal || ship.isStatic())
                continue;
            for (var m : g.members())
                if (m.id() == ship.getId()) {
                    var p = g.global().position().add(m.offset(), new Vector3d());
                    var v = g.global().velocity().add(m.residual(), new Vector3d());
                    ShipTeleport.teleport(
                            VSGameUtilsKt.getShipObjectWorld(level), ship, p, m.rotation(), v, m.spin(), dimension, false);
                }
        }
        forget(g);
        ledger.groups.remove(g.id());
        ledger.setDirty();
        LogUtils.getLogger().warn("Handed orbital group {} to VS at {} state: {}. An orbital discontinuity is possible.",
                g.id(), restoreGlobal ? "last certified global" : "observed native", reason);
    }

    private boolean cycling() {
        return level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
    }
    private ClockedMotion clockMotion(Group g) {
        return new ClockedMotion(model, g.arc().epoch(), g.rate());
    }
    private boolean near(Group g, List<ServerShip> ships) {
        double horizon =
                Math.max(GenesisServerConfig.orbitalProjectionInterval(), tick - lastProjection.getOrDefault(g.id(), tick))
                / 20.0;
        double r = g.radius() + 96
                + horizon * (g.arc().relative().velocity().length() + GenesisServerConfig.customCelestialSpeedBound());
        var p = ships.get(0).getTransform().getPositionInWorld();
        for (var player : level.players())
            if (player.distanceToSqr(p.x(), p.y(), p.z()) <= r * r)
                return true;
        var box = new AABBd(p.x() - r, p.y() - r, p.z() - r, p.x() + r, p.y() + r, p.z() + r);
        for (var ship : VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips().getIntersecting(box, dimension))
            if (!owns(ship.getId()))
                return true;
        return false;
    }
    private final Set<Long> moving = new HashSet<>();
    private final Map<Long, Frame> projected = new HashMap<>();
    void observeProjection(PhysShip body, int revision) {
        var k = body.getKinematics();
        var pose = new Frame(Epoch.at(0), game, day, physicsSequence + 1,false,0, new StateVector(k.getPosition(), k.getVelocity()),
                null, null, null, revision);
        var prev = projected.put(body.getId(), pose);
        if (prev != null && prev.revision == revision
                && prev.state.position().distanceSquared(pose.state.position()) > 1e-10)
            moving.add(body.getId());
    }
    private boolean resumed(Group g) {
        boolean result = false;
        for (var member : g.members())
            result |= moving.remove(member.id());
        return result;
    }

    private void capture(List<ServerShip> ships, boolean loss) {
        var frames = new ArrayList<Frame>();
        for (var s : ships) {
            var frame = good.get(s.getId());
            if (frame == null) {
                if (!loss)
                    return;
                frame = new Frame(current.sky(), game, day, -1,cycling(),cycling()?1:0,
                        new StateVector(s.getTransform().getPositionInWorld(), s.getVelocity()),
                        new Quaterniond(s.getTransform().getShipToWorldRotation()), new Vector3d(s.getAngularVelocity()),
                        null, 0);
            }
            frames.add(frame);
        }
        if (frames.size() > 1 && frames.stream().map(Frame::sequence).distinct().count() > 1) {
            var last = coherent.get(ships.get(0).getId());
            if (last == null || !last.ids().equals(ships.stream().map(ServerShip::getId).toList()))
                return;
            frames = new ArrayList<>(last.frames());
        }
        var first = frames.get(0);
        var motion = new ClockedMotion(model, first.epoch, first.rate());
        var primary = model.system().primaryAfterRebase(
                first.state.position(), first.epoch, motion, Optional.ofNullable(first.primary));
        var arc = new CoastArc(first.epoch, primary, OrbitalFrame.relative(first.state, primary, motion, first.epoch), null);
        var members = new ArrayList<Member>();
        double radius = 0;
        for (int i = 0; i < frames.size(); i++) {
            var s = ships.get(i);
            var f = frames.get(i);
            var offset = f.state.position().sub(first.state.position(), new Vector3d());
            members.add(new Member(
                    s.getId(), offset, f.rotation, f.spin, f.state.velocity().sub(first.state.velocity(), new Vector3d())));
            var box = s.getWorldAABB();
            radius = Math.max(radius,
                    offset.length()
                            + new Vector3d(box.maxX() - box.minX(), box.maxY() - box.minY(), box.maxZ() - box.minZ())
                                    .length());
        }
        var g = new Group(ledger.next++, dimension, fingerprint, arc, first.state(), first.game, first.day, first.cycling(),
                first.rate(), members, radius, null);
        ledger.groups.put(g.id(), g);
        ledger.setDirty();
        members.forEach(m -> owned.add(m.id()));
        residency.put(g.id(), !loss);
    }
    private Group evaluate(Group g) {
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
        Epoch start = g.arc().epoch();
        Epoch now = to.sky();
        double dt = Epoch.ofTicks(to.game()).since(Epoch.ofTicks(g.game()));
        if (dt < 0)
            throw new IllegalStateException("Orbital game clock moved backward");
        double rate = dt == 0 ? g.rate() : timeJump ? g.rate() : Math.max(0, now.since(start) / dt);
        var motion = new ClockedMotion(model, start, rate);
        var source = g.arc().contact() != null
                ? g.arc()
                : new CoastArc(start, g.arc().primary(), OrbitalFrame.relative(g.global(), g.arc().primary(), motion, start),
                          null);
        var target = start.plus(dt);
        var arc = source.advance(model.system(), motion, target, g.radius());
        double spinTime = arc.contact() == null ? dt : arc.epoch().since(start);
        StateVector global = arc.global(motion, target);
        if (timeJump) {
            var end = start.plus(dt * rate);
            var authored = new CoastArc(end, arc.primary(), arc.relative(), arc.contact());
            arc = authored.advance(model.system(), model, now, g.radius());
            if (arc.contact() == null)
                spinTime += now.since(end);
            global = arc.global(model, now);
            rate = to.cycling() ? 1 : 0;
        }
        var base = g.members().get(0).spin();
        var turn = rotation(base, spinTime);
        var members = new ArrayList<Member>();
        for (var m : g.members()) {
            var offset = turn.transform(m.offset(), new Vector3d());
            var orientation = rotation(m.spin(), spinTime).mul(m.rotation());
            members.add(new Member(m.id(), offset, orientation, m.spin(), turn.transform(m.residual(), new Vector3d())));
        }
        double nextRate = to.cycling() ? rate : 0;
        var nextMotion = new ClockedMotion(model, now, nextRate);
        if (arc.contact() != null)
            global = OrbitalFrame.global(arc.relative(), arc.primary(), nextMotion, now);
        arc = new CoastArc(now, arc.primary(), OrbitalFrame.relative(global, arc.primary(), nextMotion, now), arc.contact());
        return new Group(g.generation(), dimension, g.fingerprint(), arc, global, to.game(), to.day(), to.cycling(),
                nextRate, members, g.radius(), g.problem());
    }
    private static Quaterniond rotation(Vector3dc spin, double dt) {
        double rate = spin.length();
        return rate == 0 ? new Quaterniond()
                         : new Quaterniond().rotationAxis(rate * dt, spin.x() / rate, spin.y() / rate, spin.z() / rate);
    }
    void acknowledge(VsiPhysLevel world, TeleportRevision revision, Map<Long, ActiveOrbit> active) {
        if (revision == null)
            return;
        for (var entry : List.copyOf(restoring.entrySet())) {
            var g = ledger.groups.get(entry.getKey());
            var r = entry.getValue();
            if (g == null || g.generation() != r.generation())
                continue;
            var ids = r.revisions().keySet();
            boolean ok = r.revisions().entrySet().stream().allMatch(x -> {
                var b = world.getShipById(x.getKey());
                return b != null && !b.isStatic() && ShipConnections.group(dimension, x.getKey(), ground).equals(ids)
                        && revision.read(b) == x.getValue();
            });
            if (!ok)
                continue;
            r.targets().forEach((id, landing) -> {
                var a = new ActiveOrbit(landing.primary().orElse(null));
                a.resume(landing, r.epoch());
                active.put(id, a);
            });
            forget(g);
            released.add(g.id());
        }
    }
    private void forget(Group g) {
        lastProjection.remove(g.id());
        restoring.remove(g.id());
        due.remove(g.id());
        residency.remove(g.id());
        near.remove(g.id());
        for (var m : g.members()) {
            owned.remove(m.id());
            good.remove(m.id());
            still.remove(m.id());
            moving.remove(m.id());
            projected.remove(m.id());
        }
    }
}
