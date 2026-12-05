package shipwrights.genesis.compat.vs;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;
import shipwrights.genesis.config.GenesisServerConfig;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class CoastFleetTestCases {
    private static final int COUNT = 160;
    static void run(GameTestHelper helper, ServerLevel level) {
        Set<ChunkPos> yards = new HashSet<>();
        Set<Long> ids = new HashSet<>();
        Set<ChunkPos> columns = new HashSet<>();
        var base = new BlockPos(2450000, 64, 2380000);
        int servicePeriod = (COUNT + 15) / 16;
        double horizon = (GenesisServerConfig.orbitalProjectionInterval() + servicePeriod) / 20.0;
        int spacing = 16 * (int) Math.ceil((96 + horizon * GenesisServerConfig.customCelestialSpeedBound() + 16) / 16);
        var ledger = CoastLedger.get(level.getServer(), false);
        class Driver implements Runnable {
            int tick;
            public void run() {
                if (tick++ < COUNT) {
                    var pos = base.offset(spacing * (tick % 16), 0, spacing * (tick / 16));
                    var chunk = new ChunkPos(pos);
                    for (int x = -1; x <= 1; x++)
                        for (int z = -1; z <= 1; z++) {
                            var c = new ChunkPos(chunk.x + x, chunk.z + z);
                            if (columns.add(c)) {
                                level.setChunkForced(c.x, c.z, true);
                                level.getChunk(c.x, c.z);
                            }
                        }
                    level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
                    var ship = ShipAssembler.INSTANCE.assembleToShip(level, List.of(pos), true, 1, false);
                    ids.add(ship.getId());
                    ship.getActiveChunksSet().forEach((x, z) -> {
                        var c = new ChunkPos(x, z);
                        if (yards.add(c)) level.setChunkForced(x, z, true);
                    });
                }
                if (tick == COUNT + 50)
                    for (var c : yards) level.setChunkForced(c.x, c.z, false);
                if (tick > 750) {
                    long ageBound = GenesisServerConfig.orbitalProjectionInterval() + (COUNT + 15) / 16;
                    for (long id : ids) {
                        var pose = ledger.projections.get(id);
                        if (pose == null || level.getGameTime() - pose.game() > ageBound)
                            throw new IllegalStateException("Fleet member " + id + " exceeds age bound " + ageBound
                                    + ": " + (pose == null ? "not owned" : level.getGameTime() - pose.game()));
                    }
                    if (tick == 850) {
                        for (var c : columns) level.setChunkForced(c.x, c.z, false);
                        return;
                    }
                }
                helper.fail("observing fleet rotation");
            }
        }
        helper.startSequence().thenWaitUntil(new Driver()).thenSucceed();
    }
}
