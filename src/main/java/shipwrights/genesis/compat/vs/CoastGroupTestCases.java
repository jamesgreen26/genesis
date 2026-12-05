package shipwrights.genesis.compat.vs;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayerFactory;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.core.impl.api.LoadedServerShipInternal;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.ValkyrienSkiesMod;
import org.valkyrienskies.mod.common.block.TestHingeBlock;
import org.valkyrienskies.mod.common.blockentity.TestHingeBlockEntity;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;

final class CoastGroupTestCases {
    private static final TicketType<String> TEST = TicketType.create("genesis_group_test", String::compareTo);
    static void run(GameTestHelper helper, ServerLevel level) {
        var a = new BlockPos(2400000, 70, 2400000);
        var terrain = new HashSet<ChunkPos>();
        for (int x = -2; x <= 12; x++)
            for (int z = -2; z <= 2; z++) {
                var c = new ChunkPos((a.getX() >> 4) + x, (a.getZ() >> 4) + z);
                terrain.add(c);
                level.getChunkSource().addRegionTicket(TEST, c, 2, "course");
                level.getChunk(c.x, c.z);
            }
        level.setBlockAndUpdate(a, Blocks.STONE.defaultBlockState());
        var first = ShipAssembler.INSTANCE.assembleToShip(level, List.of(a), true, 1, false);
        var dim = VSGameUtilsKt.getDimensionId(level);
        var world = VSGameUtilsKt.getShipObjectWorld(level);
        var yard = new HashSet<ChunkPos>();
        class Driver implements Runnable {
            int t;
            long next;
            ServerShip second;
            Set<Long> ids;
            boolean coast;
            double spacing;
            int injected;
            boolean incident;
            Vector3d jumpA, jumpB;
            long jumpTeleportA, jumpTeleportB;
            void yard(ServerShip s) {
                s.getActiveChunksSet().forEach((x, z) -> {
                    var c = new ChunkPos(x, z);
                    yard.add(c);
                    level.getChunkSource().addRegionTicket(TEST, c, 2, "yard");
                    level.getChunk(x, z);
                });
            }
            public void run() {
                long now = System.nanoTime();
                for (long left; (left = next - System.nanoTime()) > 0;) LockSupport.parkNanos(left);
                next = Math.max(now, next) + 50_000_000;
                t++;
                if (t == 1) yard(first);
                if (t == 45) {
                    var p = first.getTransform().getPositionInShip();
                    var hinge = new BlockPos((int) (p.x() - 0.5), (int) (p.y() - 0.5), (int) (p.z() - 0.5));
                    level.setBlockAndUpdate(hinge, ValkyrienSkiesMod.TEST_HINGE.defaultBlockState());
                    var be = (TestHingeBlockEntity) level.getBlockEntity(hinge);
                    TestHingeBlock.INSTANCE.use(ValkyrienSkiesMod.TEST_HINGE.defaultBlockState(), level, hinge,
                            FakePlayerFactory.get(level, new GameProfile(UUID.randomUUID(), "orbit_hinge")),
                            InteractionHand.MAIN_HAND,
                            new BlockHitResult(Vec3.atCenterOf(hinge), Direction.UP, hinge, false));
                    second = VSGameUtilsKt.getShipManagingPos(level, be.getOtherHingePos());
                    yard(second);
                    ids = Set.of(first.getId(), second.getId());
                }
                if (t == 130) {
                    for (var s : List.of(first, second))
                        ShipTeleport.teleport(world, s, s.getTransform().getPositionInWorld(),
                                s.getTransform().getShipToWorldRotation(), new Vector3d(2, 0, 0), new Vector3d(), dim,
                                false);
                }
                if (t == 150) {
                    jumpA = new Vector3d(first.getTransform().getPositionInWorld());
                    jumpB = new Vector3d(second.getTransform().getPositionInWorld());
                    jumpTeleportA = ((LoadedServerShipInternal) world.getLoadedShips().getById(first.getId()))
                                            .getShipTeleportId();
                    jumpTeleportB = ((LoadedServerShipInternal) world.getLoadedShips().getById(second.getId()))
                                            .getShipTeleportId();
                    level.getServer().overworld().setDayTime(level.dayTime() + 2000);
                }
                if (t == 160) {
                    if (((LoadedServerShipInternal) world.getLoadedShips().getById(first.getId())).getShipTeleportId()
                                    != jumpTeleportA
                            || ((LoadedServerShipInternal) world.getLoadedShips().getById(second.getId()))
                                            .getShipTeleportId()
                                    != jumpTeleportB
                            || jumpA.distance(first.getTransform().getPositionInWorld()) > 2
                            || jumpB.distance(second.getTransform().getPositionInWorld()) > 2)
                        throw new IllegalStateException("Connected time jump moved a held member");
                }
                if (t == 180) {
                    if (!ShipConnections.group(dim, first.getId(), world.getDimensionToGroundBodyIdImmutable().values())
                                    .equals(ids))
                        throw new IllegalStateException("Missing native hinge before coasting");
                    for (var s : List.of(first, second))
                        ShipTeleport.teleport(world, s, s.getTransform().getPositionInWorld(),
                                s.getTransform().getShipToWorldRotation(), new Vector3d(2, 0, 0), new Vector3d(), dim,
                                false);
                    for (var c : yard) level.getChunkSource().removeRegionTicket(TEST, c, 2, "yard");
                }
                var service = VsCompat.gravityService;
                if (t > 180 && t < 880 && service.coastOwns(first.getId())) {
                    var entry = CoastLedger.get(level.getServer(), false)
                                        .groups.get(Math.min(first.getId(), second.getId()));
                    if (entry == null || entry.members().size() != 2 || !service.coastOwns(second.getId()))
                        throw new IllegalStateException("Group split while coasting");
                    if (!coast) {
                        coast = true;
                        spacing = first.getTransform().getPositionInWorld().distance(
                                second.getTransform().getPositionInWorld());
                    }
                }
                if (t == 440 || t == 540) {
                    int failAt = t == 440 ? 0 : 1;
                    service.coast.projectionProbe((group, member, rollback) -> {
                        if (group != Math.min(first.getId(), second.getId())) return;
                        if (!rollback && member == failAt || rollback && member == 0 && failAt == 1) {
                            injected++;
                            throw new IllegalStateException("fixture projection failure");
                        }
                    });
                }
                if (t == 575) {
                    if (!incident) throw new IllegalStateException("Missing incident before topology change");
                    second.setStatic(true);
                }
                if (t >= 576 && t <= 590 && (!service.coastOwns(first.getId()) || !service.coastOwns(second.getId())))
                    throw new IllegalStateException("Topology change released partial group");
                if (t == 590) second.setStatic(false);
                if (t == 475 || t == 630) {
                    if (injected == 0) throw new IllegalStateException("Injection never reached a projection");
                    if (t == 630 && !incident) throw new IllegalStateException("Missing durable projection incident");
                    service.coast.projectionProbe(null);
                    injected = 0;
                }
                if (t > 540 && t < 630) {
                    var ledger = CoastLedger.get(level.getServer(), false);
                    var root = Math.min(first.getId(), second.getId());
                    var g = ledger.groups.get(root);
                    if (g != null && g.problem() != null && g.problem().contains("Partial orbital projection")) {
                        var saved = CoastLedger.read(ledger.save(new CompoundTag()));
                        if (!g.problem().equals(saved.groups.get(root).problem()) || !service.coastOwns(first.getId())
                                || !service.coastOwns(second.getId()))
                            throw new IllegalStateException("Partial group escaped recovery");
                        incident = true;
                    }
                }
                if (t == 880) {
                    var times = service.coast.batchMicros();
                    if (!coast || times.length < 10)
                        throw new IllegalStateException("Insufficient jointed projections: " + times.length);
                    LogUtils.getLogger().info(
                            "Orbital group benchmark: {} samples, median {} us/member, p95 {} us/member", times.length,
                            times[times.length / 2], times[(times.length - 1) * 95 / 100]);
                    yard(first);
                    yard(second);
                }
                if (t == 1100) {
                    if (service.coastOwns(first.getId()) || service.coastOwns(second.getId())
                            || !ShipConnections
                                    .group(dim, first.getId(), world.getDimensionToGroundBodyIdImmutable().values())
                                    .equals(ids)
                            || Math.abs(first.getTransform().getPositionInWorld().distance(
                                                second.getTransform().getPositionInWorld())
                                       - spacing)
                                    > 1)
                        throw new IllegalStateException("Reload lost joint or changed spacing");
                    return;
                }
                helper.fail("observing connected orbit");
            }
        }
        helper.startSequence().thenWaitUntil(new Driver()).thenSucceed();
    }
}
