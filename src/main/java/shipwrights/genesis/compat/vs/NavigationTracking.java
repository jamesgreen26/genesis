package shipwrights.genesis.compat.vs;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.resources.ResourceLocation;
import shipwrights.genesis.space.orbit.Epoch;
import org.joml.Vector3d;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import shipwrights.genesis.content.navigation.NavigationProjector;
import shipwrights.genesis.network.GenesisNetwork;
import shipwrights.genesis.network.NavigationPacket;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.OrbitingTransformProvider;
import shipwrights.genesis.space.math.OBB;
import shipwrights.genesis.space.orbit.NavigationForecast;
import shipwrights.genesis.space.orbit.NavigationForecast.Destination;
import shipwrights.genesis.space.orbit.NavigationForecast.Shape;
import shipwrights.genesis.space.orbit.NavigationSeed;
import shipwrights.genesis.space.orbit.OrbitalClock;

import java.util.ArrayList;
import java.util.TreeSet;
import java.util.Optional;
import shipwrights.genesis.space.orbit.NavigationView;
import shipwrights.genesis.space.orbit.OrbitalElements;
import shipwrights.genesis.space.orbit.StateVector;
import shipwrights.genesis.space.orbit.OrbitalFrame;
import shipwrights.genesis.space.orbit.ClockedMotion;
import shipwrights.genesis.network.NavigationScene.Kind;
import shipwrights.genesis.config.GenesisServerConfig;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Map;
import java.util.LinkedHashMap;
import net.minecraft.core.BlockPos;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class NavigationTracking {
    private final ShipOrbitGravity gravity;
    private final ThreadPoolExecutor worker =
            new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8), r -> {
                var thread = new Thread(r, "Genesis navigation");
                thread.setDaemon(true);
                return thread;
            });
    private final WeakHashMap<ServerPlayer, Outbox> outboxes = new WeakHashMap<>();
    private final Map<NavigationProjector, TravelHistory.Hull> geometryKeys = new WeakHashMap<>();

    static final class Outbox {
        private final Map<BlockPos, NavigationPacket> invalid = new LinkedHashMap<>(), ready = new LinkedHashMap<>();
        long nextSend;

        void offer(NavigationPacket packet) {
            if (packet.path().points().isEmpty()) {
                invalid.put(packet.pos(), packet);
                ready.remove(packet.pos());
            } else
                ready.put(packet.pos(), packet);
        }
        NavigationPacket next() {
            var queue = invalid.isEmpty() ? ready : invalid;
            return queue.isEmpty() ? null : queue.values().iterator().next();
        }
        void delivered(NavigationPacket packet, long tick) {
            (packet.path().points().isEmpty() ? invalid : ready).remove(packet.pos(), packet);
            nextSend = tick + 5;
        }
    }
    private CelestialOrbitalSnapshot generation;
    private long lastSubmission = Long.MIN_VALUE;

    NavigationTracking(ShipOrbitGravity gravity) {
        this.gravity = gravity;
    }
    private final LinkedHashSet<NavigationProjector> loaded = new LinkedHashSet<>();

    void register(NavigationProjector p) {
        loaded.add(p);
    }
    private void cancel(NavigationProjector p) {
        if (p.job != null) {
            p.job.cancel(true);
            if (p.job instanceof Runnable task) worker.remove(task);
            p.job = null;
        }
    }
    void remove(NavigationProjector p) {
        loaded.remove(p);
        geometryKeys.remove(p);
        cancel(p);
        for (var box : outboxes.values()) {
            box.ready.remove(p.getBlockPos());
            box.invalid.remove(p.getBlockPos());
        }
    }
    void close() {
        worker.shutdownNow();
        loaded.clear();
        outboxes.clear();
        geometryKeys.clear();
    }

    void update(ServerLevel level) {
        int count = Math.min(32, loaded.size());
        for (int i = 0; i < count; i++) {
            var next = loaded.iterator();
            var projector = next.next();
            next.remove();
            if (projector.isRemoved() || projector.getLevel() != level || !level.hasChunkAt(projector.getBlockPos()))
                continue;
            loaded.add(projector);
            tick(level, projector);
        }
        long tick = level.getGameTime();
        outboxes.entrySet().removeIf(entry -> {
            var player = entry.getKey();
            var box = entry.getValue();
            if (player.isRemoved() || player.level() != level) return true;
            var packet = box.next();
            if (tick >= box.nextSend && packet != null) {
                GenesisNetwork.sendTo(player, packet);
                box.delivered(packet, tick);
            }
            return packet == null && tick >= box.nextSend;
        });
    }

    String nextTarget(String current, int direction, long own) {
        var model = OrbitalMode.snapshot().orElse(null);
        if (model == null || model.system().bodies().size() > 64) return "";
        boolean forward = direction > 0;
        var names = new TreeSet<String>();
        for (var b : model.system().bodies())
            if (b.id().length() <= 128) names.add(b.id());
        if (!current.startsWith("#")) {
            String name = forward ? names.higher(current) : names.lower(current);
            if (name != null) return name;
        }
        long start = forward ? Long.MIN_VALUE : Long.MAX_VALUE;
        if (current.startsWith("#")) try {
                start = Long.parseLong(current.substring(1));
            } catch (NumberFormatException ignored) {
            }
        Long next = gravity.neighbour(start, forward);
        if (next != null && next == own) next = gravity.neighbour(next, forward);
        return next == null ? (names.isEmpty() ? "" : forward ? names.first() : names.last()) : "#" + next;
    }

    private List<NavigationSurvey.Vessel> vessels(NavigationProjector p, NavigationSeed seed, long game) {
        var ids = new LinkedHashSet<Long>();
        if (p.target.startsWith("#")) try {
                ids.add(Long.parseLong(p.target.substring(1)));
            } catch (NumberFormatException ignored) {
            }
        for (int i = 0; i < 8; i++) {
            Long id = gravity.neighbour(p.fleetCursor, true);
            if (id == null) {
                p.fleetCursor = Long.MIN_VALUE;
                break;
            }
            p.fleetCursor = id;
            ids.add(id);
        }
        var result = new ArrayList<NavigationSurvey.Vessel>();
        for (long id : ids) {
            if (id == seed.ship()) continue;
            var g = gravity.coast.navigationGroup(id);
            var member = g == null || g.members().size() > 64
                    ? null
                    : g.members().stream().filter(m -> m.id() == id).findFirst().orElse(null);
            var state = gravity.navigationState(id, seed.sequence());
            var sample = state == null ? null : gravity.sample(id);
            result.add(new NavigationSurvey.Vessel(id, state, g, member, game,
                    g != null ? g.arc().primary() : Optional.ofNullable(sample == null ? null : sample.primary())));
        }
        return List.copyOf(result);
    }

    void tick(ServerLevel level, NavigationProjector p) {
        var model = OrbitalMode.snapshot().orElse(null);
        long tick = level.getGameTime();
        if (model == null || model.system().bodies().size() > 64) return;
        if (generation != model) {
            generation = model;
            generationNumber++;
        }
        var pos = p.getBlockPos();
        var ship = VSGameUtilsKt.getShipManagingPos(level, pos);
        String dimension = VSGameUtilsKt.getDimensionId(level);
        var centre = new Vector3d(pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5);
        if (ship != null) ship.getShipToWorld().transformPosition(centre);
        List<ServerPlayer> viewers =
                level.getPlayers(player -> player.distanceToSqr(centre.x, centre.y, centre.z) <= 24 * 24);
        NavigationSeed seed;
        TravelHistory.Frame frame;
        synchronized (gravity) {
            seed = ship == null || viewers.isEmpty() || ShipConnections.joined(dimension, ship.getId())
                    ? null
                    : gravity.navigation(ship.getId());
            frame = gravity.history.latest(dimension);
        }
        var geometry = seed == null || frame == null || frame.sequence() != seed.sequence()
                ? null
                : frame.hulls().get(seed.ship());
        var pose = geometry == null ? null : frame.poses().get(seed.ship());
        if (pose == null || pose.revision() != geometry.revision() || !geometry.certifies(pose.pivot())
                || geometry.group().size() != 1)
            geometry = null;
        var previousGeometry = geometryKeys.get(p);
        boolean geometryChanged = !Objects.equals(previousGeometry, geometry);
        if (geometryChanged) {
            if (geometry == null)
                geometryKeys.remove(p);
            else
                geometryKeys.put(p, geometry);
        }
        String owner = seed == null ? null : seed.primary().orElse("");
        boolean clockBreak = seed != null && p.observedSky != null
                && Math.abs(seed.sky().since(p.observedSky) - (seed.cycling() ? (tick - p.observedTick) / 20d : 0))
                        > OrbitalClock.MAX_LEAD + OrbitalClock.MAX_LAG + 0.05;
        p.observedSky = seed == null ? null : seed.sky();
        p.observedTick = tick;
        if (seed == null || p.settings != p.scheduledSettings || geometryChanged || clockBreak || seed.ship() != p.ship
                || p.seedRevision != seed.revision() || p.cycling != seed.cycling() || !Objects.equals(owner, p.owner)
                || p.revision != generationNumber) {
            p.scheduledSettings = p.settings;
            cancel(p);
            if (p.owner != null) {
                var clear = new NavigationPacket(level.dimension().location(), pos, tick, p.ship,
                        p.frame == null ? Epoch.ofTicks(level.getDayTime()) : p.frame.sky(), p.cycling, "", 1,
                        new NavigationForecast.Path(List.of(), List.of(), true));
                send(viewers, clear);
            }
            p.frame = null;
            p.owner = owner;
            p.revision = generationNumber;
            if (seed == null) return;
            p.ship = seed.ship();
            p.seedRevision = seed.revision();
            p.cycling = seed.cycling();
        }
        if (p.job != null) {
            if (!p.job.isDone()) return;
            try {
                var result = p.job.get();
                p.frame = result;
                send(viewers, result);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (CancellationException | ExecutionException ignored) {
                p.frame = null;
            }
            p.job = null;
        }
        if (tick - p.requestedAt < 20 || lastSubmission == tick || frame == null || frame.clock() == null
                || !frame.clock().end().equals(seed.sky()) || geometry == null)
            return;
        var immutable = model.forecastMotion().orElse(null);
        if (immutable == null || owner.length() > 128) return;
        var at = TravelHistory.Shape.of(ship);
        var hull = new Shape(at.bounds(), geometry.offset(pose.pivot()),
                CoastTracking.rotation(pose.omega(), frame.dt()).mul(pose.rotation()), pose.omega());
        var registry = level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var epoch = CelestialOrbitalSnapshot.time(seed.sky());
        var destinations = new ArrayList<Destination>();
        for (var body : model.system().bodies()) {
            if (body.id().length() > 128) return;
            if (body.arrivalRadius().isEmpty()) continue;
            var celestial = registry.get(ResourceLocation.parse(body.id()));
            if (celestial == null) return;
            var provider = celestial.transformProvider();
            var rotation = provider.getRotation(registry, epoch);
            destinations.add(new Destination(body.id(),
                    new Shape(OBB.createCube(celestial.size(), rotation, new Vector3d()), new Vector3d(), rotation,
                            seed.cycling() ? provider.getAngularVelocity(registry, epoch) : new Vector3d())));
        }
        var primary = seed.primary().map(model.system()::body).orElse(null);
        var anchor = new Vector3d();
        var centreId = seed.primary();
        double distance = seed.relative().position().length();
        double range = primary != null && Double.isFinite(primary.soi()) ? primary.soi() : Math.max(100, distance * 2);
        if (p.zoom == NavigationView.Zoom.SYSTEM) {
            while (centreId.isPresent() && model.system().body(centreId.get()).parent().isPresent())
                centreId = model.system().body(centreId.get()).parent();
            var centrePosition = centreId.map(id -> model.position(id, seed.sky())).orElseGet(Vector3d::new);
            range = 1;
            for (var body : model.system().bodies())
                if (centreId.isEmpty() || centreId.get().equals(model.system().rootId(body.id())))
                    range = Math.max(range, model.position(body.id(), seed.sky()).distance(centrePosition) * 1.1);
            range = Math.max(range,
                    OrbitalFrame.global(seed.relative(), seed.primary(),
                                        new ClockedMotion(model, seed.sky(), seed.cycling() ? 1 : 0), seed.sky())
                                    .position()
                                    .distance(centrePosition)
                            * 1.1);
        } else if (p.zoom == NavigationView.Zoom.LOCAL) {
            anchor.set(seed.relative().position());
            range = Math.max(32,
                    primary == null ? seed.relative().velocity().length() * 10
                                    : Math.abs(distance - primary.minimumRadius()) * 1.5);
        }
        if (p.zoom == NavigationView.Zoom.PRIMARY && primary != null) {
            range = distance;
            try {
                range = OrbitalElements.of(primary.mu(), seed.relative()).apoapsis().orElse(distance);
            } catch (IllegalArgumentException ignored) {
            }
            for (var child : model.system().bodies())
                if (child.parent().equals(centreId)) {
                    var celestial = registry.get(ResourceLocation.parse(child.id()));
                    if (celestial.transformProvider() instanceof OrbitingTransformProvider orbit)
                        range = Math.max(range, orbit.distance() * (1 + orbit.eccentricity()));
                }
            range = Math.min(primary.soi(), Math.max(1, range * 1.12));
        }
        double displayRange = NavigationView.stableRange(range, p.lastRange);
        if (p.zoom == NavigationView.Zoom.PRIMARY && primary != null)
            displayRange = Math.min(displayRange, primary.soi());
        p.lastRange = displayRange;
        displayRange /= p.magnification();
        var view = new NavigationView(p.zoom, centreId, new StateVector(anchor, new Vector3d()), displayRange,
                Math.min(p.diameter, GenesisServerConfig.projectorDiameter()) * .5);
        var kinds = new LinkedHashMap<String, Kind>();
        var periods = new LinkedHashMap<String, NavigationSurvey.Track>();
        for (var body : model.system().bodies()) {
            var celestial = registry.get(ResourceLocation.parse(body.id()));
            kinds.put(body.id(), celestial.castsLight() ? Kind.STAR : Kind.BODY);
            if (celestial.transformProvider() instanceof OrbitingTransformProvider orbit)
                periods.put(body.id(),
                        new NavigationSurvey.Track(
                                Math.abs(orbit.effectivePeriod(registry)) / 20, orbit.eccentricity() == 0,
                                orbit.distance() * (1 + orbit.eccentricity())));
        }
        NavigationSurvey survey;
        synchronized (gravity) {
            var current = gravity.sample(seed.ship());
            if (current == null || current.sequence() != seed.sequence()) return;
            survey = new NavigationSurvey(seed, view, p.target, gravity.elapsed, vessels(p, seed, tick),
                    Map.copyOf(kinds), Map.copyOf(periods));
        }
        var dim = level.dimension().location();
        var targets = List.copyOf(destinations);
        p.requestedAt = tick;
        lastSubmission = tick;
        try {
            long deadline = System.nanoTime() + 10_000_000;
            p.job = worker.submit(() -> {
                BooleanSupplier stop =
                        () -> Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0;
                var scene = survey.build(immutable, stop);
                var path = NavigationForecast.predict(immutable.system(), immutable, seed, hull, targets, view, stop);
                return new NavigationPacket(
                        dim, pos, tick, seed.ship(), seed.sky(), seed.cycling(), owner, view.range(), path, scene);
            });
        } catch (RejectedExecutionException ignored) {
            p.job = null;
        }
    }

    private long generationNumber;
    private void send(List<ServerPlayer> viewers, NavigationPacket packet) {
        for (var player : viewers) outboxes.computeIfAbsent(player, ignored -> new Outbox()).offer(packet);
    }
}
