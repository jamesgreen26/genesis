package shipwrights.genesis.compat.vs;

import com.mojang.authlib.GameProfile;
import g_mungus.zps.block.ModBlocks;
import g_mungus.zps.reactor.Reactor;
import g_mungus.zps.reactor.ReactorManager;
import g_mungus.zps.room.Room;
import g_mungus.zps.room.RoomManager;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityTravelToDimensionEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.LogicalSide;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.core.impl.api.LoadedServerShipInternal;
import org.valkyrienskies.core.internal.world.VsiServerShipWorld;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.ValkyrienSkiesMod;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;
import org.valkyrienskies.mod.common.block.TestHingeBlock;
import org.valkyrienskies.mod.common.blockentity.TestHingeBlockEntity;
import org.valkyrienskies.mod.common.util.EntityDragger;
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider;
import org.valkyrienskies.mod.common.util.VectorConversionsMCKt;
import shipwrights.genesis.config.GenesisCommonConfig;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.Time;
import shipwrights.genesis.space.math.OBB;
import shipwrights.genesis.space.math.TravelSweep;
import shipwrights.genesis.space.orbit.OrbitalClock;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/// The tests of {@link ShipTravelGameTests}, apart so they're only loaded with Valkyrien Skies
final class ShipTravelTestCases {

    /// Corners of the hollow cubes the ZPS tests make ships of
    private static final BlockPos SHELL_MIN = new BlockPos(0, 1, 0);
    private static final BlockPos SHELL_MAX = new BlockPos(4, 5, 4);
    private static final ResourceLocation FLUX = ResourceLocation.fromNamespaceAndPath("zps", "flux");

    static void crossing(GameTestHelper helper, boolean moon, boolean launch, boolean moving) {
        crossing(helper, moon, launch, moving, 0);
    }

    static void crossing(GameTestHelper helper, boolean moon, boolean launch, boolean moving, int clockSteps) {
        var space = space(helper);
        var overworld = helper.getLevel();
        var surface = moon ? space.getServer().getLevel(ResourceKey.create(Registries.DIMENSION,
                ResourceLocation.fromNamespaceAndPath("genesis", "moon"))) : overworld;
        var registry = space.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var body = registry.getOptional(surface.dimension().location()).orElseThrow();
        var provider = body.transformProvider();
        var from = launch ? surface : space;
        var to = launch ? space : surface;
        var staging = helper.absolutePos(new BlockPos(1, 1, 1));
        from.getChunkAt(staging);
        var assembled = assembleShip(from, staging);
        var world = VSGameUtilsKt.getShipObjectWorld(overworld);
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(world.getLoadedShips().getById(assembled.getId()) != null && VsCompat.gravityService.travelStep() != null,
                "Ship not loaded")).thenExecute(() -> {
            var ship = world.getLoadedShips().getById(assembled.getId());
            synchronized (VsCompat.gravityService) {
                var step = VsCompat.gravityService.travelStep();
                if (clockSteps == -1) {
                    OrbitalMode.onDatapackSync(new OnDatapackSyncEvent(space.getServer().getPlayerList(), null));
                    helper.assertTrue(VsCompat.gravityService.travelStep() == null, "Old generation retained its travel step");
                    step = null;
                }
                if (clockSteps > 0) {
                    var clock = new OrbitalClock();
                    var publication = new OrbitalClock.Publication(space.dayTime() - 40, true);
                    for (int i = 0; i < clockSteps; i++) step = clock.sample(publication, OrbitalClock.MAX_LEAD * 2 / 3);
                    helper.assertTrue(Math.abs(step.rate() - (clockSteps == 2 ? 0.5 : 0)) < 1e-12, "Unexpected fixture rate");
                }
                var t = step == null ? Time.get(space) : CelestialOrbitalSnapshot.time(step.start());
                var center = provider.getPosition(registry, t);
                var attitude = provider.getRotation(registry, t);
                var local = moving ? new Vector3d(2, 4, -3) : new Vector3d();
                var localSpin = moving ? new Vector3d(0.2, -0.4, 0.3) : new Vector3d();
                var face = new Quaterniond().setFromNormalized(new Matrix3d(new Vector3d(-1, 0, 0),
                        new Vector3d(0, 0, -1), new Vector3d(0, -1, 0)));
                var axes = new Quaterniond(attitude).mul(face);
                var position = launch ? new Vector3d(0, GenesisCommonConfig.atmosphereExitHeight() + 2, 0)
                        : attitude.transform(new Vector3d(0, 0, -(body.size() / 2 + 30))).add(center);
                var v = provider.getVelocity(registry, t).mul(step == null ? 0 : step.rate(), new Vector3d());
                var w = provider.getAngularVelocity(registry, t).mul(step == null ? 0 : step.rate(), new Vector3d());
                var velocity = launch ? local : axes.transform(local, new Vector3d()).add(v)
                        .add(w.cross(position.sub(center, new Vector3d()), new Vector3d()));
                var omega = launch ? localSpin : axes.transform(localSpin, new Vector3d()).add(w);
                ShipTeleport.teleport(world,ship,position,new Quaterniond(),velocity,omega,VSGameUtilsKt.getDimensionId(from),false);
                VsCompat.gravityService.history.reset();
                if (clockSteps <= 0) ShipTravel.onLevelTick(new TickEvent.LevelTickEvent(LogicalSide.SERVER, TickEvent.Phase.END, from, () -> true));
                else {
                    VsCompat.gravityService.history.reset();
                    ShipTravel.tick(from, step);
                }
                helper.assertTrue(VSGameUtilsKt.getDimensionId(to).equals(ship.getChunkClaimDimension()), "No crossing");
                var r = ship.getTransform().getPositionInWorld().sub(center, new Vector3d());
                var expected = launch ? axes.transform(local, new Vector3d()).add(v).add(w.cross(r, new Vector3d())) : local;
                var expectedSpin = launch ? axes.transform(localSpin, new Vector3d()).add(w) : localSpin;
                helper.assertTrue(ship.getVelocity().distance(expected) < 1e-8, "Wrong crossing velocity: " + ship.getVelocity() + " expected " + expected);
                helper.assertTrue(ship.getOmega().distance(expectedSpin) < 1e-8, "Wrong crossing spin: " + ship.getOmega());
                var point = ship.getTransform().getPositionInWorld();
                var block = BlockPos.containing(point.x(), point.y(), point.z());
                var chunk = new ChunkPos(block);
                to.getChunkSource().addRegionTicket(TicketType.PORTAL, chunk, 3, block);
                to.getChunk(chunk.x, chunk.z);
                ship.getActiveChunksSet().forEach((x, z) -> {
                    var yard = new ChunkPos(x, z);
                    to.getChunkSource().addRegionTicket(TicketType.PORTAL, yard, 3, block);
                });
            }
        }).thenWaitUntil(() -> {
            var sample = VsCompat.gravityService.sample(assembled.getId());
            if (launch) {
                helper.assertTrue(sample != null, "No destination physics observation");
                helper.assertTrue(surface.dimension().location().toString().equals(sample.primary()), "Wrong primary " + sample.primary());
                helper.assertTrue(sample.reference() != null, "No launch orbit inside old minimum radius");
            } else {
                helper.assertTrue(VsCompat.gravityService.departed(assembled.getId()), "Missing stale callback gate after landing");
                helper.assertTrue(sample == null, "Space gravity retained a landed ship");
            }
        }).thenExecute(() -> ShipAssembler.INSTANCE.deleteShip(to, shipById(to, assembled.getId()), true, false)).thenSucceed();
    }

    static void cargoRollback(GameTestHelper helper) { cargoRollback(helper,false); }

    static void cargoRollback(GameTestHelper helper, boolean beforeTerrain) {
        var source = helper.getLevel();
        var space = space(helper);
        var ship = assembleShell(helper, Blocks.STONE.defaultBlockState());
        var inside = centreInShip(ship);
        addFlux(source, inside, 5);
        var room = RoomManager.get(source).roomAt(inside);
        helper.assertTrue(room != null, "No room in source ship");
        var attempted = new AtomicLong();
        var mover = new ShipTravel((world, member, p, q, v, w, dimension, together) -> {
            ShipTeleport.teleport(world,member,p,q,v,w,beforeTerrain ? member.getChunkClaimDimension() : dimension,together);
            attempted.incrementAndGet();
            throw new IllegalStateException("Injected post-teleport failure");
        });
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(VSGameUtilsKt.getShipObjectWorld(source).getLoadedShips().getById(ship.getId()) != null,
                "Ship not yet loaded")).thenExecute(() -> {
            lift(source,ship);
            var old = new Vector3d(ship.getTransform().getPositionInWorld());
            var oldVelocity = new Vector3d(ship.getVelocity());
            var occupant = EntityType.CHICKEN.create(source);
            var seat = ship.getTransform().getPositionInShip();
            occupant.moveTo(seat.x(),seat.y()+1,seat.z());
            source.addFreshEntity(occupant);
            double mass = RoomManager.get(source).roomAt(inside).massKg().getOrDefault(FLUX,0.0);
            VsCompat.gravityService.history.reset();
            mover.visit(source,VsCompat.gravityService.travelStep());
            helper.assertTrue(attempted.get() == 1, "No injected transfer");
            helper.assertTrue(ship.getChunkClaimDimension().equals(VSGameUtilsKt.getDimensionId(source)),"Ship not restored");
            helper.assertTrue(old.distance(ship.getTransform().getPositionInWorld()) < 1e-8 && oldVelocity.distance(ship.getVelocity()) < 1e-8,"Source kinematics not restored");
            helper.assertTrue(source.getEntity(occupant.getUUID()) == occupant && space.getEntity(occupant.getUUID()) == null,"Source occupant not restored");
            occupant.discard();
            var restored = RoomManager.get(source).knownRoomAt(inside);
            helper.assertTrue(restored != null && restored.massKg().getOrDefault(FLUX,0.0) == mass, "Cargo changed during rollback: " + mass + " -> " + (restored == null ? "missing" : restored.massKg()));
            helper.assertTrue(RoomManager.get(space).knownRoomAt(inside) == null, "Duplicated destination cargo");
            helper.assertTrue(VsCompat.gravityService.sample(ship.getId()) == null,"Duplicate orbital owner");
            ShipAssembler.INSTANCE.deleteShip(source,ship,true,false);
        }).thenSucceed();
    }

    private static void onFinish(GameTestHelper helper, Runnable cleanup) {
        try {
            var field = Arrays.stream(GameTestHelper.class.getDeclaredFields()).filter(f -> f.getType() == GameTestInfo.class).findFirst().orElseThrow();
            field.setAccessible(true);
            var once = new AtomicBoolean();
            ((GameTestInfo)field.get(helper)).addListener(new GameTestListener() {
                public void testStructureLoaded(GameTestInfo info) {}
                public void testPassed(GameTestInfo info) { if (once.compareAndSet(false,true)) cleanup.run(); }
                public void testFailed(GameTestInfo info) { if (once.compareAndSet(false,true)) cleanup.run(); }
            });
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
    }

    static void liveSweep(GameTestHelper helper, boolean launch) {
        var surface = helper.getLevel();
        var space = space(helper);
        var from = launch ? surface : space;
        var to = launch ? space : surface;
        boolean cycling = space.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
        if (!launch) space.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false,space.getServer());
        var body = overworldCelestial(space);
        var blocks = new ArrayList<BlockPos>();
        var staging = helper.absolutePos(new BlockPos(1,1,1));
        var startPose = CelestialTravel.placement(space,body);
        var warmLocation = launch ? new Vector3d(staging.getX(), GenesisCommonConfig.atmosphereExitHeight()-18, staging.getZ())
                : startPose.rotation().transform(new Vector3d(430,295,0)).add(startPose.position());
        var assembly = BlockPos.containing(warmLocation.x,warmLocation.y,warmLocation.z);
        if (launch) assembly = staging.offset(32,16,32);
        from.getChunkSource().addRegionTicket(TicketType.PORTAL,new ChunkPos(assembly),3,assembly);
        from.getChunkAt(assembly);
        for (int i = 0; i < (launch ? 25 : 3); i++) {
            var block = assembly.offset(i,0,0);
            from.getChunkAt(block);
            from.setBlockAndUpdate(block,Blocks.STONE.defaultBlockState());
            helper.assertTrue(from.getBlockState(block).is(Blocks.STONE),"Missing live-sweep fixture stone at " + block);
            blocks.add(block);
        }
        var ship = ShipAssembler.INSTANCE.assembleToShip(from,blocks,true,1,false);
        var world = VSGameUtilsKt.getShipObjectWorld(from);
        var dimension = VSGameUtilsKt.getDimensionId(from);
        var warmed = new AtomicLong();
        var marker = new AtomicLong();
        var nextTick = new AtomicLong();
        var traversed = new AtomicBoolean();
        var clearedAgain = new AtomicBoolean();
        var staged = new AtomicBoolean();
        var armed = new AtomicBoolean();
        var nativeDt = new AtomicReference<Double>();
        var targetPose = new AtomicReference<Vector3d>();
        var shape = new AtomicReference<TravelHistory.Shape>();
        var fixed = new AtomicReference<>(CelestialTravel.placement(space,body));
        var listener = VSGameUtilsKt.getVsCore().getPhysTickEvent().on(event -> {
            if (!dimension.equals(event.getWorld().getDimension())) return;
            var observed = event.getWorld().getShipById(ship.getId());
            if (observed == null) return;
            warmed.incrementAndGet();
            nativeDt.set(event.getDelta());
            var k = observed.getKinematics();
            var target = targetPose.get();
            if (target == null) return;
            if (k.getPosition().distance(target)<1 || !launch && k.getVelocity().length()>100) staged.set(true);
            if (launch && staged.get()) {
                double correction = (target.y-k.getPosition().y())/event.getDelta()-k.getVelocity().y();
                observed.applyWorldForce(new Vector3d(0,observed.getMass()*(10 + correction/event.getDelta()),0),k.getPosition());
            }
            if (!armed.get()) return;
            if (launch) {
                var omega = k.getRotation().transformInverse(new Vector3d(0,0,clearedAgain.get()?0:15).sub(k.getAngularVelocity()));
                observed.applyModelTorque(omega.mul(observed.getMomentOfInertia()).div(event.getDelta()));
            }
            var hull = shape.get().at(new TravelHistory.Pose(k.getPosition(),k.getRotation(),k.getVelocity(),k.getAngularVelocity(),0));
            double top = Double.NEGATIVE_INFINITY;
            for (var point : hull.getCorners()) top = Math.max(top,point.y());
            boolean inside = launch ? top > GenesisCommonConfig.atmosphereExitHeight() : TravelSweep.inside(hull,fixed.get().obb(),32);
            if (inside) traversed.set(true);
            if (launch && traversed.get() && !inside) clearedAgain.set(true);
            if (!launch && marker.get() >= 8 && !inside) clearedAgain.set(true);
            marker.incrementAndGet();
        });
        onFinish(helper,() -> {
            try { listener.unregister(); }
            finally { if (!launch) space.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(cycling,space.getServer()); }
        });
        var yardTicket = BlockPos.containing(warmLocation.x,warmLocation.y,warmLocation.z);
        ship.getActiveChunksSet().forEach((x,z) -> { from.getChunkSource().addRegionTicket(TicketType.PORTAL,new ChunkPos(x,z),3,yardTicket); from.getChunk(x,z); });
        helper.startSequence().thenWaitUntil(() -> {
            for (long wait; (wait=nextTick.get()-System.nanoTime())>0;) LockSupport.parkNanos(wait);
            nextTick.set(System.nanoTime()+50_000_000L);
            helper.assertTrue(world.getLoadedShips().getById(ship.getId()) != null && warmed.get() >= 6,"Waiting for live body");
        }).thenExecute(() -> {
            var epoch = VsCompat.gravityService.travelStep();
            var currentBody = epoch == null ? CelestialTravel.placement(space,body) : CelestialTravel.Placement.of(body,space.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY),CelestialOrbitalSnapshot.time(epoch.start()));
            var model = TravelHistory.Shape.of(world.getLoadedShips().getById(ship.getId()));
            double dt = nativeDt.get();
            double speed = 600;
            double tangent = speed * dt * 5.5;
            double halfChord = speed * dt / 4;
            double radial = Math.sqrt(32*32 - halfChord*halfChord);
            var box = model.bounds().localAabb();
            var local = new Vector3d(body.size()/2 - box.minX() + (radial+tangent)/Math.sqrt(2),
                    body.size()/2 - box.minY() + (radial-tangent)/Math.sqrt(2),0).sub(model.offset());
            var target = launch ? new Vector3d(staging.getX(), GenesisCommonConfig.atmosphereExitHeight()-6, staging.getZ())
                    : currentBody.rotation().transform(local).add(currentBody.position());
            var block = BlockPos.containing(target.x,target.y,target.z);
            var chunk = new ChunkPos(block);
            from.getChunkSource().addRegionTicket(TicketType.PORTAL,chunk,3,block);
            from.getChunk(chunk.x,chunk.z);
            if (!launch) {
                var end = currentBody.rotation().transform(new Vector3d(332,432,0)).add(currentBody.position());
                for (int i = 0; i <= 48; i++) {
                    var sample = target.lerp(end,i/48.0,new Vector3d());
                    var c = new ChunkPos(BlockPos.containing(sample.x,sample.y,sample.z));
                    for (int x=-1;x<=1;x++) for (int z=-1;z<=1;z++) {
                        var tile = new ChunkPos(c.x+x,c.z+z);
                        from.getChunkSource().addRegionTicket(TicketType.PORTAL,tile,3,block);
                        from.getChunk(tile.x,tile.z);
                    }
                }
            }
            ship.getActiveChunksSet().forEach((x,z) -> from.getChunkSource().addRegionTicket(TicketType.PORTAL,new ChunkPos(x,z),3,block));
            fixed.set(currentBody);
            shape.set(TravelHistory.Shape.of(world.getLoadedShips().getById(ship.getId())));
            targetPose.set(target);
            var velocity = launch ? new Vector3d() : currentBody.rotation().transform(new Vector3d(-1,1,0).normalize(speed));
            ShipTeleport.teleport(world,ship,target,launch ? new Quaterniond() : currentBody.rotation(),velocity,new Vector3d(),dimension,false);
        }).thenWaitUntil(() -> helper.assertTrue(staged.get(),"Waiting for native staging acknowledgement"))
                .thenIdle(1).thenExecute(() -> {
                    if (launch) ShipTravel.onLevelTick(new TickEvent.LevelTickEvent(LogicalSide.SERVER,TickEvent.Phase.END,from,()->true));
                    armed.set(true);
                    if (launch) {
                        long end = System.nanoTime() + 1_000_000_000L;
                        while (!clearedAgain.get() && System.nanoTime()<end) LockSupport.parkNanos(1_000_000);
                    }
                }).thenWaitUntil(() -> {
            long now = System.nanoTime();
            for (long pending; (pending = nextTick.get() - System.nanoTime()) > 0;) LockSupport.parkNanos(pending);
            nextTick.set(Math.max(now,nextTick.get()) + 1_000_000_000L / 20);
            helper.assertTrue(VSGameUtilsKt.getDimensionId(to).equals(ship.getChunkClaimDimension()),"No live sweep: samples=" + marker.get() + " entered=" + traversed.get() + " exited=" + clearedAgain.get());
        })
                .thenExecute(() -> {
                    try {
                        var event = VsCompat.gravityService.crossing(ship.getId());
                        helper.assertTrue(marker.get() > 0,"No live physics traversal");
                        helper.assertTrue(event != null && event.trigger() == ShipOrbitGravity.Trigger.SWEEP && event.startClear() && event.endClear(),
                                "Game endpoints do not prove sweep-only transfer: " + event);
                    } finally {
                        ShipAssembler.INSTANCE.deleteShip(to,ship,true,false);
                    }
                }).thenSucceed();
    }

    static void cornerSweep(GameTestHelper helper) {
        var space = space(helper);
        var surface = helper.getLevel();
        var body = overworldCelestial(space);
        var registry = space.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var staging = helper.absolutePos(new BlockPos(1, 1, 1));
        space.getChunkAt(staging);
        var ship = assembleShip(space, staging);
        var dimension = VSGameUtilsKt.getDimensionId(space);
        var world = VSGameUtilsKt.getShipObjectWorld(space);
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(world.getLoadedShips().getById(ship.getId()) != null
                && VsCompat.gravityService.travelStep() != null, "Waiting for hull and clock")).thenExecute(() -> {
            var gravity = VsCompat.gravityService;
            synchronized (gravity) {
                var step = gravity.travelStep();
                var at = CelestialTravel.Placement.of(body, registry, CelestialOrbitalSnapshot.time(step.start()));
                var a = at.rotation().transform(new Vector3d(430,337,0)).add(at.position());
                var b = at.rotation().transform(new Vector3d(337,430,0)).add(at.position());
                moveShip(space, ship, space, b, new Vector3d());
                int revision = ((LoadedServerShipInternal)world.getLoadedShips().getById(ship.getId())).getShipTeleportId();
                var rotation = new Quaterniond(ship.getTransform().getShipToWorldRotation());
                var velocity = b.sub(a,new Vector3d()).mul(60);
                var frozen = new OrbitalClock.Step(step.start(),step.start(),0);
                var hulls = Map.of(ship.getId(), TravelHistory.Hull.of(world.getLoadedShips().getById(ship.getId()), Set.of(ship.getId())));
                var f0 = new TravelHistory.Frame(frozen, 1.0/60, Map.of(ship.getId(),
                        new TravelHistory.Pose(a,rotation,velocity,new Vector3d(),revision,hulls.get(ship.getId()).pivot())),hulls);
                var f1 = new TravelHistory.Frame(frozen, 1.0/60, Map.of(ship.getId(),
                        new TravelHistory.Pose(b,rotation,velocity,new Vector3d(),revision,hulls.get(ship.getId()).pivot())),hulls);
                var other = new CelestialTravel.Destination(ResourceLocation.fromNamespaceAndPath("test", "other"),surface,body,at);
                var destination = new CelestialTravel.Destination(surface.dimension().location(),surface,body,at);
                var candidates = List.of(other,destination);
                var group = List.of(world.getLoadedShips().getById(ship.getId()));
                var picked = ShipEncounter.first(space, new TravelHistory.Batch(List.of(f0,f1),false), group, candidates,true,840);
                helper.assertTrue(picked != null && picked.destination().id().equals(destination.id()), "Wrong destination on tie");
                var movedPivot = hulls.get(ship.getId()).pivot().add(0.25,0,0,new Vector3d());
                var shifted = new TravelHistory.Frame(frozen,1.0/60,Map.of(ship.getId(),
                        new TravelHistory.Pose(b, rotation,velocity,new Vector3d(),revision,movedPivot)),hulls);
                var changed = ShipEncounter.first(space,new TravelHistory.Batch(List.of(f0,shifted),false),group,candidates,true,840);
                helper.assertTrue(changed != null && changed.status() == TravelSweep.Status.UNRESOLVED,"Native pivot shift between publications was certified");
                var skipped = new TravelHistory.Frame(frozen,1.0/60,Map.of(ship.getId(),
                        new TravelHistory.Pose(a,rotation,velocity,new Vector3d(),revision-1,hulls.get(ship.getId()).pivot())),hulls);
                helper.assertTrue(ShipEncounter.first(space,new TravelHistory.Batch(List.of(skipped,f1),false),group,candidates,true,840)==null,
                        "Swept a teleport discontinuity");
                var exhausted = ShipEncounter.first(space,new TravelHistory.Batch(List.of(f0,f1),true),group,candidates,true,840);
                helper.assertTrue(exhausted != null && exhausted.status() == TravelSweep.Status.UNRESOLVED && exhausted.time()==0,
                        "Skipped an unresolved source interval");
                gravity.history.reset();
                gravity.history.append(dimension,f0);
                gravity.history.append(dimension,f1);
                helper.assertTrue(at.obb().distanceTo(OBB.fromShip(ship.getShipAABB(),ship.getShipToWorld())) > 32,"Endpoint not outside shell");
                ShipTravel.onLevelTick(new TickEvent.LevelTickEvent(LogicalSide.SERVER,TickEvent.Phase.END,space,()->true));
                helper.assertTrue(VSGameUtilsKt.getDimensionId(surface).equals(ship.getChunkClaimDimension()), "Missed swept corner");
                helper.assertTrue(gravity.sample(ship.getId()) == null, "Retained source gravity");
            }
            ShipAssembler.INSTANCE.deleteShip(surface,ship,true,false);
        }).thenSucceed();
    }

    static void standingPlayer(GameTestHelper helper) {
        var surface = helper.getLevel();
        var space = space(helper);
        var ship = assembleShip(helper, new BlockPos(1,1,1));
        var world = VSGameUtilsKt.getShipObjectWorld(surface);
        var player = new ServerPlayer(surface.getServer(), surface, new GameProfile(UUID.randomUUID(), "genesis_test"));
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        connection.setProtocol(ConnectionProtocol.PLAY);
        player.connection = new ServerGamePacketListenerImpl(surface.getServer(), connection, player);
        surface.addNewPlayer(player);
        var anchor = new Vector3d();
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(world.getLoadedShips().getById(ship.getId()) != null,
                "Ship not yet loaded")).thenExecute(() -> {
            var point = ship.getTransform().getPositionInWorld().add(1,2,0,new Vector3d());
            player.moveTo(point.x,point.y,point.z);
            ((IEntityDraggingInformationProvider) player).vs$dragImmediately(ship);
            ship.getWorldToShip().transformPosition(point,anchor);
        }).thenIdle(1).thenExecute(() -> {
            try {
                var prior = ship.getShipToWorld().transformPosition(anchor,new Vector3d());
                player.moveTo(prior.x,prior.y,prior.z);
                ((IEntityDraggingInformationProvider) player).vs$dragImmediately(ship);
                VsCompat.gravityService.standing.observe(surface,List.of(world.getLoadedShips().getById(ship.getId())),surface.getGameTime()-1);
                lift(surface, ship);
                var walk = new Vector3d(0.025,0,0.05);
                var point = ship.getShipToWorld().transformPosition(anchor,new Vector3d()).add(walk);
                var original = new Quaterniond(ship.getTransform().getShipToWorldRotation());
                player.moveTo(point.x,point.y,point.z);
                player.setDeltaMovement(0,0,0);
                ((IEntityDraggingInformationProvider) player).vs$dragImmediately(ship);
                ShipTravel.onLevelTick(new TickEvent.LevelTickEvent(LogicalSide.SERVER,TickEvent.Phase.END,surface,()->true));
                helper.assertTrue(player.level() == space && surface.getEntity(player.getUUID()) == null, "Standing player did not transfer once");
                var expected = new Quaterniond(ship.getTransform().getShipToWorldRotation()).mul(original.conjugate()).transform(walk);
                var actual = player.getDeltaMovement();
                helper.assertTrue(expected.distance(actual.x,actual.y,actual.z) < 1e-8,"Standing player lost sampled foot motion: " + actual);
                var arrived = player.position();
                EntityDragger.INSTANCE.dragEntitiesWithShips(List.of(player),true);
                helper.assertTrue(arrived.equals(player.position()),"Standing player dragged across the frame twice");
            } finally {
                player.serverLevel().removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
                channel.finishAndReleaseAll();
                ShipAssembler.INSTANCE.deleteShip(space,ship,true,false);
            }
        }).thenSucceed();
    }

    static void standingDrag(GameTestHelper helper) {
        var level = helper.getLevel();
        var ship = assembleShip(helper, new BlockPos(1, 1, 1));
        var chicken = EntityType.CHICKEN.create(level);
        var sentinel = new Vec3(0.015625, 0, -0.03125);
        var world = VSGameUtilsKt.getShipObjectWorld(level);
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(world.getLoadedShips().getById(ship.getId()) != null,
                "Ship not yet loaded")).thenExecute(() -> {
            var p = ship.getTransform().getPositionInWorld();
            chicken.moveTo(p.x(), p.y()+2, p.z());
            chicken.setNoAi(true);
            chicken.setDeltaMovement(sentinel);
            level.addFreshEntity(chicken);
            var old = chicken.position();
            moveShip(level, ship, level, p.add(2,0,0,new Vector3d()), new Vector3d());
            var info = ((IEntityDraggingInformationProvider) chicken).getDraggingInformation();
            info.setLastShipStoodOn(ship.getId());
            info.setTicksSinceStoodOnShip(0);
            info.setShouldImpulseMovement(false);
            EntityDragger.INSTANCE.dragEntitiesWithShips(List.of(chicken), true);
            helper.assertTrue(!chicken.position().equals(old), "Standing ship drag did not move root");
            helper.assertTrue(chicken.getDeltaMovement().equals(sentinel), "VS added standing carry to native velocity");
            lift(level,ship);
            p = ship.getTransform().getPositionInWorld();
            chicken.moveTo(p.x(),p.y()+2,p.z());
            ShipTravel.onLevelTick(new TickEvent.LevelTickEvent(LogicalSide.SERVER,TickEvent.Phase.END,level,()->true));
            var arrived = space(helper).getEntity(chicken.getUUID());
            helper.assertTrue(arrived != null,"Standing root did not transfer");
            var after = arrived.position();
            EntityDragger.INSTANCE.dragEntitiesWithShips(List.of(arrived),true);
            helper.assertTrue(arrived.position().equals(after),"Applied source-to-destination displacement twice");
            arrived.discard();
            ShipAssembler.INSTANCE.deleteShip(space(helper), ship, true, false);
        }).thenSucceed();
    }

    static void vetoRecovery(GameTestHelper helper) {
        var surface = helper.getLevel();
        var ship = assembleShip(helper,new BlockPos(1,1,1));
        var world = VSGameUtilsKt.getShipObjectWorld(surface);
        var source = VSGameUtilsKt.getDimensionId(surface);
        var ids = Set.of(ship.getId());
        var denied = new AtomicBoolean(true);
        var attempts = new AtomicLong();
        class Veto {
            @SubscribeEvent public void travel(CelestialShipTravelEvent event) {
                if (!event.group().contains(ship.getId())) return;
                attempts.incrementAndGet();
                if (denied.get()) event.setCanceled(true);
            }
        }
        var veto = new Veto();
        MinecraftForge.EVENT_BUS.register(veto);
        onFinish(helper,() -> {
            try { MinecraftForge.EVENT_BUS.unregister(veto); }
            finally { ShipAssembler.INSTANCE.deleteShip(source.equals(ship.getChunkClaimDimension()) ? surface : space(helper),ship,true,false); }
        });
        double exit = GenesisCommonConfig.atmosphereExitHeight();
        var previous = new AtomicReference<Double>();
        var next = new AtomicLong();
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(world.getLoadedShips().getById(ship.getId()) != null,"Ship not loaded"))
                .thenExecute(() -> {
                    var point = ship.getTransform().getPositionInWorld();
                    double lift = exit+0.125-ship.getWorldAABB().maxY();
                    var block = BlockPos.containing(point.x(),exit,point.z());
                    surface.getChunkSource().addRegionTicket(TicketType.PORTAL,new ChunkPos(block),3,block);
                    ship.getActiveChunksSet().forEach((x,z) -> {
                        surface.getChunkSource().addRegionTicket(TicketType.PORTAL,new ChunkPos(x,z),3,block);
                        surface.getChunk(x,z);
                    });
                    moveShip(surface,ship,surface,point.add(0,lift,0,new Vector3d()),new Vector3d());
                    ShipTravel.onLevelTick(new TickEvent.LevelTickEvent(LogicalSide.SERVER,TickEvent.Phase.END,surface,()->true));
                }).thenWaitUntil(() -> {
                    long now = System.nanoTime();
                    for (long wait; (wait=next.get()-System.nanoTime())>0;) LockSupport.parkNanos(wait);
                    next.set(Math.max(now,next.get())+50_000_000L);
                    helper.assertTrue(source.equals(ship.getChunkClaimDimension()),"Vetoed ship transferred");
                    double top = ship.getWorldAABB().maxY();
                    Double last = previous.getAndSet(top);
                    if (last != null && top > last + 32*Math.ulp(exit)) throw new IllegalStateException("Vetoed hull moved deeper into exit plane");
                    helper.assertTrue(attempts.get()>0 && top < exit && VsCompat.gravityService.canTravel(ids),"Waiting for safe clearance and release: top="+top+", attempts="+attempts.get()+", ready="+VsCompat.gravityService.canTravel(ids));
                }).thenExecute(() -> {
                    denied.set(false);
                    lift(surface,ship);
                    ShipTravel.onLevelTick(new TickEvent.LevelTickEvent(LogicalSide.SERVER,TickEvent.Phase.END,surface,()->true));
                    helper.assertTrue(!source.equals(ship.getChunkClaimDimension()),"Safe ship did not retry cleanly");
                }).thenSucceed();
    }

    static void veto(GameTestHelper helper, boolean shipVeto) {
        veto(helper, shipVeto, false);
    }

    static void veto(GameTestHelper helper, boolean shipVeto, boolean ineligible) { veto(helper,shipVeto,ineligible,false); }

    static void veto(GameTestHelper helper, boolean shipVeto, boolean ineligible, boolean denyReturn) {
        var surface = helper.getLevel();
        var space = space(helper);
        var ship = assembleShip(helper, new BlockPos(1, 1, 1));
        var root = EntityType.CHICKEN.create(surface);
        var rider = ineligible ? new Chicken(EntityType.CHICKEN, surface) {
            @Override public boolean canChangeDimensions() { return false; }
        } : EntityType.CHICKEN.create(surface);
        var yard = ship.getTransform().getPositionInShip();
        for (var entity : List.of(root, rider)) {
            entity.setNoAi(true);
            entity.moveTo(yard.x(), yard.y()+1, yard.z());
            surface.addFreshEntity(entity);
        }
        rider.startRiding(root, true);
        class Veto {
            boolean seen;
            @SubscribeEvent public void beforeShip(CelestialShipTravelEvent event) {
                if (shipVeto && event.group().contains(ship.getId())) { seen = true; event.setCanceled(true); }
            }
            @SubscribeEvent public void beforeRider(EntityTravelToDimensionEvent event) {
                if (denyReturn && root.getUUID().equals(event.getEntity().getUUID()) && event.getDimension().equals(surface.dimension())) event.setCanceled(true);
                if (!shipVeto && !ineligible && rider.getUUID().equals(event.getEntity().getUUID()) && event.getDimension().equals(space.dimension())) {
                    seen = true;
                    event.setCanceled(true);
                }
            }
        }
        var veto = new Veto();
        MinecraftForge.EVENT_BUS.register(veto);
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(VSGameUtilsKt.getShipObjectWorld(surface).getLoadedShips().getById(ship.getId()) != null,
                "Ship not yet loaded")).thenExecute(() -> {
            try {
                lift(surface, ship);
                ShipTravel.onLevelTick(new TickEvent.LevelTickEvent(LogicalSide.SERVER, TickEvent.Phase.END, surface, () -> true));
                if (ineligible) helper.assertTrue(!CelestialTravel.canTravel(root), "Rider was not ineligible");
                else helper.assertTrue(veto.seen, "Expected veto did not run");
                var restored = surface.getEntity(root.getUUID());
                var passenger = surface.getEntity(rider.getUUID());
                if (denyReturn) {
                    helper.assertTrue(VsCompat.gravityService.incident(Set.of(ship.getId())) && passenger != null && restored == null,
                            "Return veto failed to gate split occupants");
                    var stranded = space.getEntity(root.getUUID());
                    if (stranded != null) stranded.discard();
                    passenger.discard();
                    return;
                }
                helper.assertTrue(restored != null && passenger != null && passenger.getVehicle() == restored, "Source riding graph missing");
                helper.assertTrue(space.getEntity(root.getUUID()) == null && space.getEntity(rider.getUUID()) == null, "Duplicate occupants");
                helper.assertTrue(VSGameUtilsKt.getDimensionId(surface).equals(ship.getChunkClaimDimension()), "Ship not restored");
                helper.assertTrue(VsCompat.gravityService.sample(ship.getId()) == null, "Unexpected destination ownership");
                restored.discard();
                passenger.discard();
            } finally {
                MinecraftForge.EVENT_BUS.unregister(veto);
                ShipAssembler.INSTANCE.deleteShip(surface, ship, true, false);
            }
        }).thenSucceed();
    }

    static void shipLeavesForSpaceWithWhatsAboard(GameTestHelper helper) {
        ServerLevel overworld = helper.getLevel();
        ServerLevel space = space(helper);
        ServerShip ship = assembleShip(helper, new BlockPos(1, 1, 1));

        Vector3dc start = ship.getTransform().getPositionInWorld();
        moveShip(overworld, ship, overworld,
                new Vector3d(start.x(), GenesisCommonConfig.atmosphereExitHeight() + 10, start.z()),
                new Vector3d(0, 5, 0));

        // A chicken in the ship's own coordinates, as in a seat
        Vector3dc inShip = ship.getTransform().getPositionInShip();
        Chicken chicken = EntityType.CHICKEN.create(overworld);
        helper.assertTrue(chicken != null, "couldn't create a chicken");
        chicken.setNoAi(true);
        chicken.moveTo(inShip.x(), inShip.y() + 1, inShip.z());
        overworld.addFreshEntity(chicken);
        UUID chickenId = chicken.getUUID();
        Vec3 chickenInShip = chicken.position();

        helper.succeedWhen(() -> {
            ServerShip found = shipById(overworld, ship.getId());
            helper.assertTrue(VSGameUtilsKt.getDimensionId(space).equals(found.getChunkClaimDimension()),
                    "ship is in " + found.getChunkClaimDimension());
            Entity arrived = space.getEntity(chickenId);
            helper.assertTrue(arrived != null, "chicken in the ship didn't go with it");
            helper.assertTrue(arrived.position().distanceTo(chickenInShip) < 1,
                    "chicken moved in the ship, to " + arrived.position() + " from " + chickenInShip);

            OBB cube = cube(space);
            OBB shipObb = OBB.fromShip(found.getShipAABB(), found.getShipToWorld());
            double distance = cube.distanceTo(shipObb);
            // The overworld has moved on since, by up to a sixth of a block a tick
            helper.assertTrue(distance > CelestialTravel.DEPARTURE_DISTANCE - 8
                            && distance < CelestialTravel.DEPARTURE_DISTANCE + 24,
                    "ship arrived " + distance + " blocks from the overworld");

            // Up, which it was moving, is out from the overworld in space
            Vector3d centre = new Vector3d(found.getTransform().getPositionInWorld());
            Vector3d outward = new Vector3d(centre).sub(cube.closestPointTo(centre)).normalize();
            Vector3d velocity = new Vector3d(found.getVelocity());
            helper.assertTrue(velocity.length() > 0.5 && velocity.normalize().dot(outward) > 0.9,
                    "ship isn't moving away from the overworld: " + found.getVelocity());

            arrived.discard();
            ShipAssembler.INSTANCE.deleteShip(space, found, true, false);
        });
    }

    static void shipArrivesFromSpace(GameTestHelper helper) {
        ServerLevel overworld = helper.getLevel();
        ServerLevel space = space(helper);
        ServerShip ship = assembleShip(helper, new BlockPos(1, 1, 1));

        // Just off the overworld's north face, to one side of the middle, moving towards it
        Celestial celestial = overworldCelestial(space);
        CelestialTravel.Placement placement = CelestialTravel.placement(space, celestial);
        Quaterniondc rotation = placement.rotation();
        Vector3d start = rotation.transform(new Vector3d(10, 0, -(celestial.size() / 2 + 4))).add(placement.position());
        moveShip(overworld, ship, space, start, rotation.transform(new Vector3d(0, 0, 5)));

        helper.succeedWhen(() -> {
            ServerShip found = shipById(overworld, ship.getId());
            helper.assertTrue(VSGameUtilsKt.getDimensionId(overworld).equals(found.getChunkClaimDimension()),
                    "ship is in " + found.getChunkClaimDimension());
            double top = found.getWorldAABB().maxY();
            helper.assertTrue(top < GenesisCommonConfig.atmosphereExitHeight()
                            && top > CelestialTravel.arrivalHeight() - 20,
                    "ship's top arrived at " + top);
            Vector3dc position = found.getTransform().getPositionInWorld();
            helper.assertTrue(Math.abs(position.x()) < GenesisCommonConfig.worldSize() / 8.0
                            && Math.abs(position.z()) < GenesisCommonConfig.worldSize() / 8.0,
                    "ship arrived at " + position + ", off the north face");
            helper.assertTrue(found.getVelocity().y() < -1, "ship isn't moving down: " + found.getVelocity());

            ShipAssembler.INSTANCE.deleteShip(overworld, found, true, false);
        });
    }

    static void joinedShipsTravelTogether(GameTestHelper helper) {
        ServerLevel overworld = helper.getLevel();
        ServerLevel space = space(helper);
        ServerShip first = assembleShip(helper, new BlockPos(1, 1, 1));
        long firstId = first.getId();
        AtomicLong secondId = new AtomicLong(-1);

        // VS's test hinge makes a second ship, hinged to the first, once the first is in the physics world
        helper.runAfterDelay(10, () -> {
            Vector3dc inShip = first.getTransform().getPositionInShip();
            BlockPos hinge = new BlockPos((int) (inShip.x() - 0.5), (int) (inShip.y() - 0.5), (int) (inShip.z() - 0.5));
            overworld.setBlockAndUpdate(hinge, ValkyrienSkiesMod.TEST_HINGE.defaultBlockState());
            TestHingeBlockEntity hingeEntity = (TestHingeBlockEntity) overworld.getBlockEntity(hinge);
            helper.assertTrue(hingeEntity != null, "no test hinge");
            TestHingeBlock.INSTANCE.use(ValkyrienSkiesMod.TEST_HINGE.defaultBlockState(), overworld, hinge,
                    FakePlayerFactory.get(overworld, new GameProfile(UUID.randomUUID(), "genesis_test")),
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(hinge), Direction.UP, hinge, false));
            BlockPos otherHinge = hingeEntity.getOtherHingePos();
            helper.assertTrue(otherHinge != null, "test hinge made no second ship");
            ServerShip second = VSGameUtilsKt.getShipManagingPos(overworld, otherHinge);
            helper.assertTrue(second != null, "no second ship");
            secondId.set(second.getId());
        });

        // Once the joint is made, on the physics side, lift the first above the exit height
        helper.runAfterDelay(40, () -> {
            ServerShip lifted = shipById(overworld, firstId);
            var hinged = shipById(overworld, secondId.get());
            double rise = GenesisCommonConfig.atmosphereExitHeight() + 10 - lifted.getTransform().getPositionInWorld().y();
            boolean orbital = VsCompat.gravityService != null;
            var local = new Vector3d(0,2,0);
            for (var member : List.of(lifted, hinged)) moveShip(overworld, member, overworld,
                    member.getTransform().getPositionInWorld().add(0,rise,0,new Vector3d()), orbital ? local : new Vector3d());
            if (orbital) synchronized (VsCompat.gravityService) {
                var step = VsCompat.gravityService.travelStep();
                var before = new Quaterniond(lifted.getTransform().getShipToWorldRotation());
                ShipTravel.tick(overworld,step);
                var rotation = new Quaterniond(lifted.getTransform().getShipToWorldRotation()).mul(before.conjugate());
                var reg = space.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
                var provider = overworldCelestial(space).transformProvider();
                var time = step == null ? Time.get(space) : CelestialOrbitalSnapshot.time(step.start());
                double rate = step == null ? 0 : step.rate();
                var spin = provider.getAngularVelocity(reg,time).mul(rate,new Vector3d());
                var centre = provider.getPosition(reg,time);
                for (var member : List.of(lifted,hinged)) {
                    var boosted = ShipTeleport.movesJoinedShips() ? lifted : member;
                    var r = boosted.getTransform().getPositionInWorld().sub(centre,new Vector3d());
                    var expected = rotation.transform(local,new Vector3d()).add(provider.getVelocity(reg,time).mul(rate,new Vector3d())).add(spin.cross(r,new Vector3d()));
                    helper.assertTrue(expected.distance(member.getVelocity()) < 1e-8,"Wrong member launch boost: " + member.getId());
                    var pos = member.getTransform().getPositionInWorld();
                    var bp = BlockPos.containing(pos.x(),pos.y(),pos.z());
                    space.getChunkSource().addRegionTicket(TicketType.PORTAL,new ChunkPos(bp),3,bp);
                    member.getActiveChunksSet().forEach((x,z) -> space.getChunkSource().addRegionTicket(TicketType.PORTAL,new ChunkPos(x,z),3,bp));
                }
            }
        });

        String spaceId = VSGameUtilsKt.getDimensionId(space);
        helper.succeedWhen(() -> {
            helper.assertTrue(secondId.get() >= 0, "no second ship yet");
            ServerShip a = shipById(overworld, firstId);
            ServerShip b = shipById(overworld, secondId.get());
            helper.assertTrue(spaceId.equals(a.getChunkClaimDimension()), "first ship is in " + a.getChunkClaimDimension());
            helper.assertTrue(spaceId.equals(b.getChunkClaimDimension()),
                    "hinged ship didn't go with it: it's in " + b.getChunkClaimDimension());
            helper.assertTrue(a.getTransform().getPositionInWorld().distance(b.getTransform().getPositionInWorld()) < 16,
                    "Jointed ships separated during transfer");
            if (VsCompat.gravityService != null) {
                var graph = ShipConnections.group(spaceId,firstId,VSGameUtilsKt.getShipObjectWorld(space).getDimensionToGroundBodyIdImmutable().values());
                helper.assertTrue(graph.contains(b.getId()),"Hinge not observed in destination physics");
            }
            ShipAssembler.INSTANCE.deleteShip(space, a, true, false);
            ShipAssembler.INSTANCE.deleteShip(space, b, true, false);
        });
    }

    static void staticShipStays(GameTestHelper helper) {
        ServerLevel overworld = helper.getLevel();
        ServerShip ship = assembleShip(helper, new BlockPos(1, 1, 1));
        Vector3dc start = ship.getTransform().getPositionInWorld();
        moveShip(overworld, ship, overworld,
                new Vector3d(start.x(), GenesisCommonConfig.atmosphereExitHeight() + 10, start.z()), new Vector3d());
        ship.setStatic(true);

        helper.runAfterDelay(20, () -> {
            ServerShip found = shipById(overworld, ship.getId());
            helper.assertTrue(VSGameUtilsKt.getDimensionId(overworld).equals(found.getChunkClaimDimension()),
                    "static ship travelled to " + found.getChunkClaimDimension());
            ShipAssembler.INSTANCE.deleteShip(overworld, found, true, false);
            helper.succeed();
        });
    }

    static void reactorTravelsWithShip(GameTestHelper helper) {
        ServerLevel overworld = helper.getLevel();
        ServerLevel space = space(helper);
        ServerShip ship = assembleShell(helper, ModBlocks.REINFORCED_PLATING.get().defaultBlockState());
        BlockPos inside = centreInShip(ship);
        helper.assertTrue(ReactorManager.get(overworld).reactorForInterior(inside) != null,
                "the plating shell made no reactor in the ship");
        lift(overworld, ship);

        helper.succeedWhen(() -> {
            ServerShip found = shipById(overworld, ship.getId());
            helper.assertTrue(VSGameUtilsKt.getDimensionId(space).equals(found.getChunkClaimDimension()),
                    "ship is in " + found.getChunkClaimDimension());
            helper.assertTrue(ReactorManager.get(overworld).reactorForInterior(inside) == null,
                    "the reactor was left behind in the overworld");
            ReactorManager reactors = ReactorManager.get(space);
            Reactor arrived = reactors.reactorForInterior(inside);
            helper.assertTrue(arrived != null, "the reactor didn't arrive in space");
            helper.assertTrue(reactors.reading(space, arrived) != null, "the reactor's chamber isn't simulated in space");

            ShipAssembler.INSTANCE.deleteShip(space, found, true, false);
        });
    }

    static void roomTravelsWithShip(GameTestHelper helper) {
        ServerLevel overworld = helper.getLevel();
        ServerLevel space = space(helper);
        ServerShip ship = assembleShell(helper, Blocks.STONE.defaultBlockState());
        BlockPos inside = centreInShip(ship);
        addFlux(overworld, inside, 5.0);
        Room sealed = RoomManager.get(overworld).roomAt(inside);
        helper.assertTrue(sealed != null, "gas into the shell made no room");
        double flux = sealed.massKg().getOrDefault(FLUX, 0.0);
        helper.assertTrue(flux >= 5.0, "the room holds " + flux + " kg of flux");
        if (VsCompat.gravityService == null) lift(overworld,ship);
        else helper.startSequence().thenWaitUntil(() -> helper.assertTrue(VSGameUtilsKt.getShipObjectWorld(overworld).getLoadedShips().getById(ship.getId()) != null,
                "Waiting for source cargo ship")).thenExecute(() -> lift(overworld,ship));

        helper.succeedWhen(() -> {
            ServerShip found = shipById(overworld, ship.getId());
            helper.assertTrue(VSGameUtilsKt.getDimensionId(space).equals(found.getChunkClaimDimension()),
                    "ship is in " + found.getChunkClaimDimension());
            helper.assertTrue(RoomManager.get(overworld).knownRoomAt(inside) == null,
                    "the room was left behind in the overworld");
            Room arrived = RoomManager.get(space).roomAt(inside);
            helper.assertTrue(arrived != null, "the room didn't arrive in space");
            // It leaks toward space from the moment it's there, but slowly
            double now = arrived.massKg().getOrDefault(FLUX, 0.0);
            helper.assertTrue(now > flux * 0.9, "the room arrived with " + now + " kg of flux, of " + flux);

            ShipAssembler.INSTANCE.deleteShip(space, found, true, false);
        });
    }

    /// A ship of a hollow 5×5×5 cube of {@code wall}, in the test's structure
    private static ServerShip assembleShell(GameTestHelper helper, BlockState wall) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> blocks = new ArrayList<>();
        for (BlockPos relative : BlockPos.betweenClosed(SHELL_MIN, SHELL_MAX)) {
            boolean edge = relative.getX() == SHELL_MIN.getX() || relative.getX() == SHELL_MAX.getX()
                    || relative.getY() == SHELL_MIN.getY() || relative.getY() == SHELL_MAX.getY()
                    || relative.getZ() == SHELL_MIN.getZ() || relative.getZ() == SHELL_MAX.getZ();
            BlockPos block = helper.absolutePos(relative);
            level.setBlock(block, edge ? wall : Blocks.AIR.defaultBlockState(), 3);
            if (edge) blocks.add(block);
        }
        return ShipAssembler.INSTANCE.assembleToShip(level, blocks, true, 1.0, false);
    }

    /// The middle of a hollow cube's cavity, in its ship's shipyard: where its centre of mass is
    private static BlockPos centreInShip(ServerShip ship) {
        return BlockPos.containing(VectorConversionsMCKt.toMinecraft(ship.getTransform().getPositionInShip()));
    }

    /// Puts {@code ship} above the exit height, for it to leave for space
    private static void lift(ServerLevel overworld, ServerShip ship) {
        Vector3dc start = ship.getTransform().getPositionInWorld();
        moveShip(overworld, ship, overworld,
                new Vector3d(start.x(), GenesisCommonConfig.atmosphereExitHeight() + 10, start.z()), new Vector3d());
    }

    /// Puts {@code kg} of ZPS's flux into the air at {@code pos}. By reflection, as the gas's type is Kelvin's, which
    /// Genesis doesn't compile against
    private static void addFlux(ServerLevel level, BlockPos pos, double kg) {
        try {
            Object flux = Class.forName("g_mungus.zps.gas.ModGases").getField("FLUX").get(null);
            RoomManager.class.getMethod("addGas", ServerLevel.class, BlockPos.class, Map.class, double.class)
                    .invoke(RoomManager.get(level), level, pos, Map.of(flux, kg), 300.0);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("couldn't put flux into the room", e);
        }
    }

    /// A ship of a 3×3 stone platform at {@code relative} in the test's structure
    private static ServerShip assembleShip(GameTestHelper helper, BlockPos relative) {
        return assembleShip(helper.getLevel(), helper.absolutePos(relative));
    }

    private static ServerShip assembleShip(ServerLevel level, BlockPos centre) {
        List<BlockPos> blocks = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos block = centre.offset(dx, 0, dz);
                level.setBlock(block, Blocks.STONE.defaultBlockState(), 3);
                blocks.add(block);
            }
        }
        return ShipAssembler.INSTANCE.assembleToShip(level, blocks, true, 1.0, false);
    }

    /// Puts {@code ship}, now in {@code from}, at {@code position} in {@code to}, moving at {@code velocity}
    private static void moveShip(ServerLevel from, ServerShip ship, ServerLevel to, Vector3dc position,
                                 Vector3dc velocity) {
        VsiServerShipWorld shipWorld = VSGameUtilsKt.getShipObjectWorld(from);
        ShipTeleport.teleport(shipWorld, ship, position, ship.getTransform().getShipToWorldRotation(), velocity,
                new Vector3d(), VSGameUtilsKt.getDimensionId(to), false);
    }

    private static ServerShip shipById(ServerLevel level, long id) {
        ServerShip ship = VSGameUtilsKt.getShipObjectWorld(level).getAllShips().getById(id);
        if (ship == null) throw new IllegalStateException("lost ship " + id);
        return ship;
    }

    private static ServerLevel space(GameTestHelper helper) {
        Optional<ServerLevel> space = CelestialTravel.space(helper.getLevel());
        helper.assertTrue(space.isPresent(), "no space dimension");
        return space.get();
    }

    private static Celestial overworldCelestial(ServerLevel space) {
        return space.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY).getOptional(Level.OVERWORLD.location())
                .orElseThrow();
    }

    private static OBB cube(ServerLevel space) {
        return CelestialTravel.placement(space, overworldCelestial(space)).obb();
    }
}
