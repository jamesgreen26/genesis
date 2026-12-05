package shipwrights.genesis.compat.vs;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

final class CoastPairTestCases {
    private static final TicketType<String> TEST = TicketType.create("genesis_coast_pair", String::compareTo);
    static void run(GameTestHelper helper, ServerLevel level) {
        double x = 2400000, z = 2500000;
        var base = new ChunkPos(BlockPos.containing(x, 64, z));
        for (int dx = -15; dx <= 15; dx++)
            for (int dz = -2; dz <= 2; dz++) {
                var c = new ChunkPos(base.x + dx, base.z + dz);
                level.getChunkSource().addRegionTicket(TEST, c, 2, "course");
                level.getChunk(c.x, c.z);
            }
        var ships = new ServerShip[2];
        for (int i = 0; i < 2; i++) {
            var at = BlockPos.containing(x + (i == 0 ? -180 : 180), 64, z);
            level.setBlockAndUpdate(at, Blocks.STONE.defaultBlockState());
            ships[i] = ShipAssembler.INSTANCE.assembleToShip(level, List.of(at), true, 1, false);
        }
        var yard = new HashSet<ChunkPos>();
        for (var ship : ships) ship.getActiveChunksSet().forEach((cx, cz) -> yard.add(new ChunkPos(cx, cz)));
        for (var c : yard) {
            level.setChunkForced(c.x, c.z, true);
            level.getChunk(c.x, c.z);
        }
        var world = VSGameUtilsKt.getShipObjectWorld(level);
        var dim = VSGameUtilsKt.getDimensionId(level);
        class Driver implements Runnable {
            int t, jumpAt;
            long next;
            boolean both, leased;
            double before;
            boolean jumped;
            public void run() {
                long now = System.nanoTime();
                for (long left; (left = next - System.nanoTime()) > 0;) LockSupport.parkNanos(left);
                next = Math.max(now, next) + 50_000_000;
                t++;
                if (t == 120) {
                    for (int i = 0; i < 2; i++)
                        ShipTeleport.teleport(world, ships[i], new Vector3d(x + (i == 0 ? -180 : 180), 64, z),
                                new Quaterniond(), new Vector3d(i == 0 ? 10 : -10, 0, 0), new Vector3d(), dim, false);
                    for (var c : yard) level.setChunkForced(c.x, c.z, false);
                }
                var service = VsCompat.gravityService;
                if (t > 30) {
                    both |= service.coastOwns(ships[0].getId()) && service.coastOwns(ships[1].getId());
                    leased |= service.coast.leased(ships[0].getId()) && service.coast.leased(ships[1].getId());
                }
                if (t >= 140 && jumpAt == 0 && both) {
                    jumpAt = t;
                    before = ships[0].getTransform().getPositionInWorld().x();
                    level.getServer().overworld().setDayTime(level.dayTime() + 40);
                }
                if (jumpAt != 0 && t == jumpAt + 10) {
                    double delta = ships[0].getTransform().getPositionInWorld().x() - before;
                    jumped = delta >= 19 && delta <= 30;
                }
                if (t > 150 && leased && !service.coastOwns(ships[0].getId()) && !service.coastOwns(ships[1].getId())) {
                    if (!jumped) throw new IllegalStateException("Coast time jump not certified");
                    return;
                }
                if (t == 650)
                    throw new IllegalStateException("Pair wake failed: coasting=" + both + ", leased=" + leased
                            + ", jumped=" + jumped + ", " + service.coast.status());
                helper.fail("observing approaching orbits");
            }
        }
        helper.startSequence().thenWaitUntil(new Driver()).thenSucceed();
    }
}
