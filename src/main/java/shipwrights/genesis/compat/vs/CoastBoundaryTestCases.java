package shipwrights.genesis.compat.vs;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector3d;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;

import java.util.HashSet;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

final class CoastBoundaryTestCases {
    static void run(GameTestHelper helper, ServerLevel level) {
        var start = new BlockPos(2599984, 96, 2400000);
        var origin = new ChunkPos(start);
        var blocks = List.of(start, start.east(), start.above(), start.south());
        for (var p : blocks) level.setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
        var ship = ShipAssembler.INSTANCE.assembleToShip(level, blocks, true, 1, false);
        var wall = start.east(160);
        for (int y = -6; y <= 6; y++)
            for (int z = -5; z <= 5; z++)
                level.setBlockAndUpdate(wall.offset(0, y, z), Blocks.OBSIDIAN.defaultBlockState());
        var columns = new HashSet<ChunkPos>();
        ship.getActiveChunksSet().forEach((x, z) -> columns.add(new ChunkPos(x, z)));
        class Driver implements Runnable {
            int tick;
            long next;
            double held, closest = Double.POSITIVE_INFINITY;
            boolean resumed, impact;
            void load(int from, int until) {
                for (int x = from; x <= until; x++)
                    for (int z = -4; z <= 4; z++) columns.add(new ChunkPos(origin.x + x, origin.z + z));
                for (var c : columns) {
                    level.setChunkForced(c.x, c.z, true);
                    level.getChunk(c.x, c.z);
                }
            }
            public void run() {
                for (long delay; (delay = next - System.nanoTime()) > 0;) LockSupport.parkNanos(delay);
                next = System.nanoTime() + 50_000_000;
                tick++;
                if (tick == 1) load(-4, 4);
                if (VsCompat.gravityService.coastOwns(ship.getId()))
                    throw new IllegalStateException("Claimed ship with resident yard");
                if (tick == 400)
                    ShipTeleport.teleport(VSGameUtilsKt.getShipObjectWorld(level), ship,
                            new Vector3d(start.getX() + 2, 96, start.getZ()),
                            ship.getTransform().getShipToWorldRotation(), new Vector3d(100, 0, 0), new Vector3d(),
                            VSGameUtilsKt.getDimensionId(level), false);
                double x = ship.getTransform().getPositionInWorld().x();
                if (tick == 480) held = x;
                if (tick == 520) {
                    if (held <= start.getX() + 16 || held >= wall.getX() || x != held
                            || level.getChunkSource().getChunkNow(wall.getX() >> 4, origin.z) != null)
                        throw new IllegalStateException("No confirmed terrain-boundary hold: " + held + ", " + x);
                    load(5, 14);
                }
                if (tick > 520) {
                    resumed |= x > held + 16 && ship.getVelocity().x() > 0;
                    if (x > wall.getX() + 1) throw new IllegalStateException("Ship crossed solid wall");
                    closest = Math.min(closest, wall.getX() - ship.getWorldAABB().maxX());
                    impact |= resumed && ship.getVelocity().x() <= 0;
                }
                if (tick == 650) {
                    double sampleTravel = 100 * 0.05;
                    if (!resumed || !impact || closest > sampleTravel)
                        throw new IllegalStateException(
                                "Ship did not resume into wall: " + x + ", " + ship.getVelocity());
                    for (var c : columns) level.setChunkForced(c.x, c.z, false);
                    return;
                }
                helper.fail("observing terrain boundary");
            }
        }
        helper.startSequence().thenWaitUntil(new Driver()).thenSucceed();
    }
}
