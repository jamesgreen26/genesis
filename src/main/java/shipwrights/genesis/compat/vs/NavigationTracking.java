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
import shipwrights.genesis.space.math.OBB;
import shipwrights.genesis.space.orbit.NavigationForecast;
import shipwrights.genesis.space.orbit.NavigationForecast.Destination;
import shipwrights.genesis.space.orbit.NavigationForecast.Shape;
import shipwrights.genesis.space.orbit.NavigationSeed;
import shipwrights.genesis.space.orbit.OrbitalClock;

import java.util.ArrayList;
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

final class NavigationTracking {
    private final ShipOrbitGravity gravity;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(8),r -> {
        var thread=new Thread(r,"Genesis navigation"); thread.setDaemon(true); return thread;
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
            } else ready.put(packet.pos(), packet);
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

    NavigationTracking(ShipOrbitGravity gravity) { this.gravity=gravity; }
    private final LinkedHashSet<NavigationProjector> loaded = new LinkedHashSet<>();

    void register(NavigationProjector p) { loaded.add(p); }
    private void cancel(NavigationProjector p) {
        if (p.job != null) {
            p.job.cancel(true);
            if (p.job instanceof Runnable task) worker.remove(task);
            p.job = null;
        }
    }
    void remove(NavigationProjector p) {
        loaded.remove(p); geometryKeys.remove(p); cancel(p);
        for (var box : outboxes.values()) { box.ready.remove(p.getBlockPos()); box.invalid.remove(p.getBlockPos()); }
    }
    void close() { worker.shutdownNow(); loaded.clear(); outboxes.clear(); geometryKeys.clear(); }

    void update(ServerLevel level) {
        int count = Math.min(32, loaded.size());
        for (int i = 0; i < count; i++) {
            var next = loaded.iterator();
            var projector = next.next();
            next.remove();
            if (projector.isRemoved() || projector.getLevel() != level || !level.hasChunkAt(projector.getBlockPos())) continue;
            loaded.add(projector);
            tick(level, projector);
        }
        long tick = level.getGameTime();
        outboxes.entrySet().removeIf(entry -> {
            var player = entry.getKey(); var box = entry.getValue();
            if (player.isRemoved() || player.level() != level) return true;
            var packet = box.next();
            if (tick >= box.nextSend && packet != null) {
                GenesisNetwork.sendTo(player, packet);
                box.delivered(packet, tick);
            }
            return packet == null && tick >= box.nextSend;
        });
    }

    void tick(ServerLevel level, NavigationProjector p) {
        var model=OrbitalMode.snapshot().orElse(null);
        long tick=level.getGameTime();
        if (model==null || model.system().bodies().size()>64) return;
        if (generation!=model) { generation=model; generationNumber++; }
        var pos=p.getBlockPos();
        var ship=VSGameUtilsKt.getShipManagingPos(level,pos);
        String dimension=VSGameUtilsKt.getDimensionId(level);
        var centre=new Vector3d(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5);
        if (ship!=null) ship.getShipToWorld().transformPosition(centre);
        List<ServerPlayer> viewers=level.getPlayers(player -> player.distanceToSqr(centre.x,centre.y,centre.z)<=24*24);
        NavigationSeed seed; TravelHistory.Frame frame;
        synchronized(gravity) {
            seed=ship==null || viewers.isEmpty() || ShipConnections.joined(dimension,ship.getId()) ? null : gravity.navigation(ship.getId());
            frame=gravity.history.latest(dimension);
        }
        var geometry = seed == null || frame == null || frame.sequence() != seed.sequence() ? null : frame.hulls().get(seed.ship());
        var pose = geometry == null ? null : frame.poses().get(seed.ship());
        if (pose == null || pose.revision() != geometry.revision() || !geometry.certifies(pose.pivot()) || geometry.group().size()!=1) geometry = null;
        var previousGeometry = geometryKeys.get(p);
        boolean geometryChanged = !Objects.equals(previousGeometry, geometry);
        if (geometryChanged) { if (geometry == null) geometryKeys.remove(p); else geometryKeys.put(p, geometry); }
        String owner=seed==null ? null : seed.primary().orElse("");
        boolean clockBreak = seed != null && p.observedSky != null && Math.abs(seed.sky().since(p.observedSky)
                - (seed.cycling() ? (tick-p.observedTick)/20d : 0)) > OrbitalClock.MAX_LEAD + OrbitalClock.MAX_LAG + 0.05;
        p.observedSky = seed == null ? null : seed.sky();
        p.observedTick = tick;
        if (seed==null || geometryChanged || clockBreak || seed.ship()!=p.ship || p.seedRevision!=seed.revision() || p.cycling!=seed.cycling() || !Objects.equals(owner,p.owner) || p.revision!=generationNumber) {
            cancel(p);
            if (p.owner!=null) {
                var clear=new NavigationPacket(level.dimension().location(),pos,tick,p.ship,p.frame==null ? Epoch.ofTicks(level.getDayTime()) : p.frame.sky(),p.cycling,"",1,new NavigationForecast.Path(List.of(),List.of(),true));
                send(viewers,clear);
            }
            p.frame=null; p.owner=owner; p.revision=generationNumber;
            if (seed==null) return;
            p.ship=seed.ship(); p.seedRevision=seed.revision(); p.cycling=seed.cycling();
        }
        if (p.job!=null) {
            if (!p.job.isDone()) return;
            try {
                var result=p.job.get();
                p.frame=result; send(viewers,result);
            } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            catch (CancellationException | ExecutionException ignored) { p.frame=null; }
            p.job=null;
        }
        if (tick-p.requestedAt<20 || lastSubmission==tick || frame==null || frame.clock()==null || !frame.clock().end().equals(seed.sky()) || geometry==null) return;
        var immutable=model.forecastMotion().orElse(null);
        if (immutable==null || owner.length()>128) return;
        var at=TravelHistory.Shape.of(ship);
        var hull=new Shape(at.bounds(),geometry.offset(pose.pivot()),CoastTracking.rotation(pose.omega(),frame.dt()).mul(pose.rotation()),pose.omega());
        var registry=level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var epoch=CelestialOrbitalSnapshot.time(seed.sky());
        var destinations=new ArrayList<Destination>();
        for (var body:model.system().bodies()) {
            if (body.id().length()>128) return;
            if (body.arrivalRadius().isEmpty()) continue;
            var celestial=registry.get(ResourceLocation.parse(body.id()));
            if (celestial==null) return;
            var provider=celestial.transformProvider();
            var rotation=provider.getRotation(registry,epoch);
            destinations.add(new Destination(body.id(),new Shape(OBB.createCube(celestial.size(),rotation,new Vector3d()),new Vector3d(),rotation,seed.cycling()?provider.getAngularVelocity(registry,epoch):new Vector3d())));
        }
        var primary=seed.primary().map(model.system()::body).orElse(null);
        double range=primary!=null && Double.isFinite(primary.soi()) ? primary.soi() : Math.max(100,seed.relative().position().length()*2);
        var dim=level.dimension().location(); var targets=List.copyOf(destinations);
        p.requestedAt=tick; lastSubmission=tick;
        try {
            long deadline=System.nanoTime()+10_000_000;
            p.job=worker.submit(() -> {
                var path=NavigationForecast.predict(immutable.system(),immutable,seed,hull,targets,range,() -> Thread.currentThread().isInterrupted() || System.nanoTime()-deadline>=0);
                return new NavigationPacket(dim,pos,tick,seed.ship(),seed.sky(),seed.cycling(),owner,range,path);
            });
        } catch (RejectedExecutionException ignored) { p.job=null; }
    }

    private long generationNumber;
    private void send(List<ServerPlayer> viewers, NavigationPacket packet) {
        for (var player : viewers) outboxes.computeIfAbsent(player, ignored -> new Outbox()).offer(packet);
    }
}
