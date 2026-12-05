package shipwrights.genesis.compat.vs;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraft.world.level.block.Blocks;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.util.HashSet;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

final class CoastScenarioTestCases {
    private static final TicketType<String> TEST = TicketType.create("genesis_coast_scenario", String::compareTo);
    static void run(GameTestHelper helper, ServerLevel level) {
        var dim = VSGameUtilsKt.getDimensionId(level);
        var world = VSGameUtilsKt.getShipObjectWorld(level);
        var savedCycling = level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, level.getServer());
        var destination = CelestialTravel.destinations(level)
                                  .stream()
                                  .filter(d -> d.level() == helper.getLevel())
                                  .findFirst()
                                  .orElseThrow();
        var axis = destination.placement().rotation().transform(new Vector3d(1, 0, 0));
        var face = new Vector3d(destination.placement().position()).fma(destination.celestial().size() / 2.0, axis);
        var start = new Vector3d(face).fma(500, axis);
        start.add(destination.placement().rotation().transform(new Vector3d(0, 0, 65)));
        var terrain = new HashSet<ChunkPos>();
        for (int i = 0; i <= 520; i += 8) {
            var at = new Vector3d(start).fma(-i, axis);
            var c = new ChunkPos(BlockPos.containing(at.x, at.y, at.z));
            for (int dx = -2; dx <= 2; dx++)
                for (int dz = -2; dz <= 2; dz++) terrain.add(new ChunkPos(c.x + dx, c.z + dz));
        }
        for (var c : terrain) {
            level.getChunkSource().addRegionTicket(TEST, c, 2, "course");
            level.getChunk(c.x, c.z);
        }
        var ship = make(level, start);
        var yard = new HashSet<ChunkPos>();
        ship.getActiveChunksSet().forEach((x, z) -> yard.add(new ChunkPos(x, z)));
        for (var c : yard) {
            level.getChunkSource().addRegionTicket(TEST, c, 2, "yard");
            level.getChunk(c.x, c.z);
        }
        var block = new Vector3d(2500000, 64, 2500000);
        var other = make(level, block);
        var wallYard = new HashSet<ChunkPos>();
        other.getActiveChunksSet().forEach((x, z) -> wallYard.add(new ChunkPos(x, z)));
        for (var c : wallYard) {
            level.setChunkForced(c.x, c.z, true);
            level.getChunk(c.x, c.z);
        }
        var course = new ChunkPos(BlockPos.containing(block.x, block.y, block.z));
        for (int x = -1; x <= 40; x++)
            for (int z = -1; z <= 1; z++) {
                var c = new ChunkPos(course.x + x, course.z + z);
                level.getChunkSource().addRegionTicket(TEST, c, 2, "wall");
                level.getChunk(c.x, c.z);
            }
        for (int y = -4; y <= 4; y++)
            for (int z = -4; z <= 4; z++)
                level.setBlockAndUpdate(BlockPos.containing(block.x + 160, block.y + y, block.z + z),
                        Blocks.OBSIDIAN.defaultBlockState());
        class Veto {
            int attempts;
            boolean removed;
            @SubscribeEvent
            public void travel(CelestialShipTravelEvent event) {
                if (!event.group().contains(ship.getId())) return;
                attempts++;
                if (!removed) event.setCanceled(true);
            }
        }
        var veto = new Veto();
        MinecraftForge.EVENT_BUS.register(veto);
        class Driver implements Runnable {
            int t;
            long next;
            boolean coast, leased, blocked;
            int landedAt;
            CoastLedger.Group held;
            long beforeJump;
            double jumpSeconds;
            CoastTracking.Frame beforeClaim;
            boolean replayedClaim, yardReleased;
            public void run() {
                long now = System.nanoTime();
                for (long left; (left = next - System.nanoTime()) > 0;) LockSupport.parkNanos(left);
                next = Math.max(now, next) + 50_000_000;
                t++;
                if (t == 100) {
                    ShipTeleport.teleport(
                            world, other, block, new Quaterniond(), new Vector3d(12, 0, 0), new Vector3d(), dim, false);
                }
                if (t > 100 && !yardReleased && other.getTransform().getPositionInWorld().x() > block.x + 1
                        && other.getVelocity().x() > 0) {
                    for (var c : wallYard) level.setChunkForced(c.x, c.z, false);
                    yardReleased = true;
                }
                if (t == 175) {
                    ShipTeleport.teleport(world, ship, start, new Quaterniond(), axis.mul(-60, new Vector3d()),
                            new Vector3d(), dim, false);
                    for (var c : yard) level.getChunkSource().removeRegionTicket(TEST, c, 2, "yard");
                }
                var service = VsCompat.gravityService;
                if (veto.attempts > 0 && !veto.removed) {
                    if (!service.coastOwns(ship.getId()) || !dim.equals(ship.getChunkClaimDimension()))
                        throw new IllegalStateException("Veto lost source ownership");
                    veto.removed = true;
                    if (!service.coast.retry(ship.getId())) throw new IllegalStateException("Coast retry rejected");
                }
                if (t > 100 && beforeClaim == null && service.coast.yardMisses(other.getId()) > 0
                        && !service.coastOwns(other.getId())) {
                    beforeClaim = service.coast.lossFrame(other.getId());
                    if (beforeClaim != null) level.getServer().overworld().setDayTime(level.dayTime() - 20);
                }
                if (beforeClaim != null && !replayedClaim && service.coastOwns(other.getId())) {
                    var anchored = CoastLedger.get(level.getServer(), false).groups.get(other.getId());
                    if (anchored.day() == beforeClaim.day() - 20 && anchored.game() > beforeClaim.game()) {
                        var expected = new Vector3d(beforeClaim.state().position())
                                               .fma((anchored.game() - beforeClaim.game()) / 20.0 - 1,
                                                       beforeClaim.state().velocity());
                        if (expected.distance(anchored.global().position())
                                > Math.ulp(expected.length()) * (anchored.game() - beforeClaim.game() + 1) * 4)
                            throw new IllegalStateException("Dropped backward jump during claim: x=" + expected.x
                                    + " vs " + anchored.global().position().x());
                        replayedClaim = true;
                    }
                }
                if (t > 175) {
                    coast |= service.coastOwns(ship.getId());
                    leased |= service.coast.leased(ship.getId());
                }
                if (t > 60) blocked |= service.coast.obstructed(other.getId());
                if ((landedAt == 0 || t <= landedAt + 10)
                        && other.getTransform().getPositionInWorld().x() > block.x + 160.5)
                    throw new IllegalStateException("Projection crossed solid wall");
                var ledger = CoastLedger.get(level.getServer(), false);
                if (landedAt == 0 && !dim.equals(ship.getChunkClaimDimension()) && blocked
                        && ledger.serial - ledger.projectedThrough.getOrDefault(other.getId(), ledger.serial) > 64) {
                    held = ledger.projections.get(other.getId());
                    if (!blocked || held == null || ledger.serial - ledger.projectedThrough.get(other.getId()) <= 64)
                        throw new IllegalStateException("Wall did not delay the placement cursor");
                    beforeJump = level.dayTime();
                    level.getServer().overworld().setDayTime(beforeJump + 80);
                    landedAt = t;
                }
                if (landedAt != 0 && t == landedAt + 5) level.getServer().overworld().setDayTime(beforeJump - 20);
                if (landedAt != 0 && t == landedAt + 10) {
                    jumpSeconds = (level.dayTime() - beforeJump) / 20.0;
                    if (jumpSeconds != -1) throw new IllegalStateException("Signed jump not published");
                    for (int y = -4; y <= 4; y++)
                        for (int z = -4; z <= 4; z++)
                            level.removeBlock(BlockPos.containing(block.x + 160, block.y + y, block.z + z), false);
                }
                if (t >= 950 || landedAt != 0 && t == landedAt + 50) {
                    if (held == null)
                        throw new IllegalStateException("Missing delayed coast: native wall x="
                                + other.getTransform().getPositionInWorld().x() + ", v=" + other.getVelocity().x()
                                + ", flight=" + beforeClaim + ", replay=" + replayedClaim + ", released="
                                + yardReleased + ", destination=" + ship.getChunkClaimDimension() + ", vetoCount="
                                + veto.attempts + ", blocked=" + blocked + ", " + service.coast.status());
                    var pose = ledger.projections.get(other.getId());
                    if (pose == null || level.getGameTime() - pose.game() > 5)
                        throw new IllegalStateException("Placement cursor never caught up");
                    double dt = (pose.game() - held.game()) / 20.0 + jumpSeconds;
                    var expected = new Vector3d(held.global().position()).fma(dt, held.global().velocity());
                    if (expected.distance(other.getTransform().getPositionInWorld())
                            > Math.ulp(expected.length()) * (pose.game() - held.game() + 1) * 4)
                        throw new IllegalStateException("Delayed signed replay missed inertial position: " + expected
                                + " actual " + other.getTransform().getPositionInWorld());
                    level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(savedCycling, level.getServer());
                    MinecraftForge.EVENT_BUS.unregister(veto);
                    if (!replayedClaim || veto.attempts != 2 || !coast || !leased || !blocked
                            || !VSGameUtilsKt.getDimensionId(destination.level()).equals(ship.getChunkClaimDimension()))
                        throw new IllegalStateException("Coast encounter: owned=" + coast + ", leased=" + leased
                                + ", blocked=" + blocked + ", dimension=" + ship.getChunkClaimDimension() + ", "
                                + service.coast.status());
                    return;
                }
                helper.fail("flight in progress");
            }
        }
        helper.startSequence().thenWaitUntil(new Driver()).thenSucceed();
    }
    private static ServerShip make(ServerLevel level, Vector3d p) {
        var at = BlockPos.containing(p.x, p.y, p.z);
        level.setBlockAndUpdate(at, Blocks.STONE.defaultBlockState());
        return ShipAssembler.INSTANCE.assembleToShip(level, List.of(at), true, 1, false);
    }
}
