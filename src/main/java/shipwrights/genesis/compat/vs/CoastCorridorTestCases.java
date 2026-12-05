package shipwrights.genesis.compat.vs;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

final class CoastCorridorTestCases {
    static void run(GameTestHelper h, ServerLevel level, boolean restart) throws Exception {
        var base = new BlockPos(2410000, 64, 2350000);
        var world = VSGameUtilsKt.getShipObjectWorld(level);
        var dim = VSGameUtilsKt.getDimensionId(level);
        var ledger = CoastLedger.get(level.getServer(), true);
        var checkpoint = Path.of("overlapping-corridors.txt");
        var yard = new HashSet<ChunkPos>();
        var ships = new ServerShip[2];
        var walls = new BlockPos[2];
        var start = new Vector3d[2];
        double speed = 16;
        var lines = restart ? Files.readAllLines(checkpoint) : List.<String>of();
        for (int i = 0; i < 2; i++) {
            var p = base.offset(0, 0, 192 * i);
            walls[i] = p.offset(120, 0, 120);
            for (int dist = 0; dist <= 1152; dist += 16) {
                var c = new ChunkPos(p.offset(dist, 0, dist));
                for (int z = -1; z <= 1; z++)
                    for (int x = -1; x <= 1; x++) {
                        level.setChunkForced(c.x + x, c.z + z, true);
                        level.getChunk(c.x + x, c.z + z);
                    }
            }
            if (restart) {
                ships[i] = world.getAllShips().getById(Long.parseLong(lines.get(i)));
                if (ships[i] == null || !VsCompat.gravityService.coastOwns(ships[i].getId()))
                    throw new IllegalStateException("Restart lost a delayed coast");
                start[i] = new Vector3d(ships[i].getTransform().getPositionInWorld());
            } else {
                level.setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
                ships[i] = ShipAssembler.INSTANCE.assembleToShip(level, List.of(p), true, 1, false);
                ships[i].getActiveChunksSet().forEach((x, z) -> {
                    yard.add(new ChunkPos(x, z));
                    level.setChunkForced(x, z, true);
                    level.getChunk(x, z);
                });
            }
            for (int y = -4; y <= 4; y++)
                for (int z = -5; z <= 5; z++)
                    level.setBlockAndUpdate(
                            walls[i].offset(0, y, z), (restart ? Blocks.AIR : Blocks.OBSIDIAN).defaultBlockState());
        }
        class Driver implements Runnable {
            int tick;
            long next;
            public void run() {
                for (long d; (d = next - System.nanoTime()) > 0;) LockSupport.parkNanos(d);
                next = System.nanoTime() + 50_000_000;
                tick++;
                if (!restart && tick == 120) {
                    for (int i = 0; i < 2; i++)
                        ShipTeleport.teleport(world, ships[i], new Vector3d(base.getX(), 64, base.getZ() + 192 * i),
                                ships[i].getTransform().getShipToWorldRotation(), new Vector3d(speed, 0, speed),
                                new Vector3d(), dim, false);
                    for (var c : yard) level.setChunkForced(c.x, c.z, false);
                }
                if (!restart && tick == 750) {
                    var boxes = new AABB[2];
                    for (int i = 0; i < 2; i++) {
                        long id = ships[i].getId();
                        var g = ledger.groups.get(id);
                        var last = ledger.projections.get(id);
                        if (g == null || last == null || ledger.serial - ledger.projectedThrough.get(id) <= 64
                                || !VsCompat.gravityService.coast.obstructed(id))
                            throw new IllegalStateException("Expected two delayed coasts");
                        var p = last.global().position();
                        var q = g.global().position();
                        boxes[i] = new AABB(p.x(), p.y(), p.z(), q.x(), q.y(), q.z()).inflate(g.radius());
                    }
                    if (!boxes[0].intersects(boxes[1]))
                        throw new IllegalStateException("Delayed broad-phase boxes do not overlap");
                    level.getServer().saveEverything(false, true, true);
                    try {
                        Files.write(
                                checkpoint, List.of(Long.toString(ships[0].getId()), Long.toString(ships[1].getId())));
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                    return;
                }
                if (restart && tick >= 80) {
                    for (int i = 0; i < 2; i++) {
                        var g = ledger.projections.get(ships[i].getId());
                        if (g == null || level.getGameTime() - g.game() > 5)
                            throw new IllegalStateException("Restart corridor stalled: pose="
                                    + (g == null ? "missing"
                                                 : g.global().position().x() + "," + g.global().position().z() + " at "
                                                            + g.game())
                                    + " game=" + level.getGameTime() + " " + VsCompat.gravityService.coast.status());
                        var at = ships[i].getTransform().getPositionInWorld();
                        if (at.x() <= walls[i].getX()
                                || Math.abs(at.z() - base.getZ() - 192 * i - (at.x() - base.getX())) > 1e-5)
                            throw new IllegalStateException("Missed diagonal inertial lane");
                    }
                    if (tick == 80)
                        for (int i = 0; i < 2; i++)
                            start[i] = new Vector3d(ships[i].getTransform().getPositionInWorld());
                    if (tick == 160) {
                        for (int i = 0; i < 2; i++)
                            if (ships[i].getTransform().getPositionInWorld().x() - start[i].x < speed * (80 - 5) / 20)
                                throw new IllegalStateException("Delayed lane stopped after restart");
                        return;
                    }
                }
                h.fail("observing delayed corridors");
            }
        }
        h.startSequence().thenWaitUntil(new Driver()).thenSucceed();
    }
}
