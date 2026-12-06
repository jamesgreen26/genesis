package shipwrights.genesis.compat.vs;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;
import shipwrights.genesis.content.GenesisBlocks;
import shipwrights.genesis.content.navigation.NavigationProjector;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.util.List;
import java.util.HashSet;
import java.util.concurrent.locks.LockSupport;
import java.util.UUID;
import java.util.Optional;
import org.joml.Vector3d;
import org.joml.Quaterniond;
import shipwrights.genesis.space.orbit.CoastArc;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.StateVector;
import shipwrights.genesis.space.orbit.NavigationView.Zoom;

@GameTestHolder("genesis_orbit_navigation")
@PrefixGameTestTemplate(false)
public class NavigationShipGameTests {
    private static final TicketType<String> TICKET = TicketType.create("navigation_ship", String::compareTo);

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "navigationShip")
    public static void shipyardProjection(GameTestHelper h) {
        if (OrbitalMode.snapshot().isEmpty()) {
            h.succeed();
            return;
        }
        var level = CelestialTravel.space(h.getLevel()).orElseThrow();
        var start = new BlockPos(2600000, 96, 2400000);
        var viewer = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "navigator"));
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        connection.setProtocol(ConnectionProtocol.PLAY);
        viewer.connection = new ServerGamePacketListenerImpl(level.getServer(), connection, viewer);
        viewer.moveTo(start.getX() + 3, start.getY() + 1, start.getZ());
        level.addNewPlayer(viewer);
        level.setBlockAndUpdate(start, GenesisBlocks.NAV_PROJECTOR.get().defaultBlockState());
        var ship = ShipAssembler.INSTANCE.assembleToShip(level, List.of(start), true, 1, false);
        var pivot = ship.getTransform().getPositionInShip();
        var yard = BlockPos.containing(pivot.x(), pivot.y(), pivot.z());
        var chunks = new HashSet<ChunkPos>();
        var course = new ChunkPos(start);
        for (int x = -2; x <= 2; x++)
            for (int z = -2; z <= 2; z++) chunks.add(new ChunkPos(course.x + x, course.z + z));
        ship.getActiveChunksSet().forEach((x, z) -> chunks.add(new ChunkPos(x, z)));
        for (var chunk : chunks) {
            level.getChunkSource().addRegionTicket(TICKET, chunk, 2, "flight");
            level.getChunk(chunk.x, chunk.z);
        }
        long[] nextTick = {System.nanoTime()};
        h.startSequence()
                .thenWaitUntil(() -> {
                    long now = System.nanoTime();
                    nextTick[0] = Math.max(now, nextTick[0] + 50_000_000L);
                    LockSupport.parkNanos(nextTick[0] - now);
                    var block = level.getBlockEntity(yard);
                    h.assertTrue(block instanceof NavigationProjector, "Projector missing from shipyard");
                    var p = (NavigationProjector) block;
                    var service = VsCompat.gravityService;
                    var sample = service.sample(ship.getId());
                    var clock = service.travelStep();
                    h.assertTrue(p.frame != null,
                            "No ship forecast: ticker=" + p.observedTick + ", requested=" + p.requestedAt + ", owner="
                                    + p.owner + ", rate=" + (sample == null ? "no sample" : sample.rate())
                                    + ", clock=" + clock + ", coast=" + service.coastOwns(ship.getId()) + ", seed="
                                    + service.navigation(ship.getId()) + ", players=" + level.players().size());
                    h.assertTrue(p.frame.ship() == ship.getId() && p.frame.path().points().size() >= 2,
                            "Missing own-ship path");
                })
                .thenExecute(() -> {
                    var block = level.getBlockEntity(yard);
                    var p = (NavigationProjector) block;
                    var emitter = ship.getShipToWorld().transformPosition(
                            new Vector3d(yard.getX() + .5, yard.getY() + .5, yard.getZ() + .5));
                    viewer.moveTo(emitter.x + 2, emitter.y, emitter.z);
                    VsCompat.projectorControl(level, p, viewer, 0, 1);
                    h.assertTrue(p.zoom == Zoom.LOCAL && p.diameter == 3, "Zoom and size controls were coupled");
                    VsCompat.projectorControl(level, p, viewer, 1, 1);
                    VsCompat.projectorControl(level, p, viewer, 2, 1);
                    long revision = p.settings;
                    VsCompat.projectorControl(level, p, viewer, 4, 1);
                    h.assertTrue(p.visibilitySize && p.settings == revision, "Visibility changed forecast revision");
                    VsCompat.projectorControl(level, p, viewer, 3, 1);
                    var restored = new NavigationProjector(yard, p.getBlockState());
                    restored.load(p.saveWithoutMetadata());
                    h.assertTrue(restored.zoom == Zoom.LOCAL && restored.diameter == 4 && !restored.target.isBlank()
                                    && restored.visibilitySize && restored.magnification() == 1.5,
                            "Shared settings failed persistence");
                    viewer.moveTo(0, 0, 0);
                    VsCompat.projectorControl(level, p, viewer, 0, -1);
                    h.assertTrue(p.zoom == Zoom.LOCAL, "Out-of-reach control changed the zoom");
                    level.removePlayerImmediately(viewer, Entity.RemovalReason.DISCARDED);
                    channel.finishAndReleaseAll();
                    var live = VSGameUtilsKt.getShipObjectWorld(level).getLoadedShips().getById(ship.getId());
                    ShipAssembler.INSTANCE.deleteShip(level, live, true, false);
                    for (var chunk : chunks) level.getChunkSource().removeRegionTicket(TICKET, chunk, 2, "flight");
                    h.assertTrue(block.isRemoved(), "Removed projector retained on ship");
                })
                .thenSucceed();
    }
    @GameTest(template = "celestialtravelgametests.emptyplatform")
    public static void catalogueReadNeedsNoPhysicalShip(GameTestHelper h) {
        if (OrbitalMode.snapshot().isEmpty()) {
            h.succeed();
            return;
        }
        var level = CelestialTravel.space(h.getLevel()).orElseThrow();
        var ledger = new CoastLedger();
        var position = new Vector3d(2500000, 50, 2300000);
        var state = new StateVector(position, new Vector3d(0, 0, 20));
        var arc = new CoastArc(Epoch.ofTicks(100), Optional.empty(), state, null);
        var member = new CoastLedger.Member(91, new Vector3d(), new Quaterniond(), new Vector3d(), new Vector3d());
        var group = new CoastLedger.Group(
                1, VSGameUtilsKt.getDimensionId(level), "", arc, state, 100, 100, true, 1, List.of(member), 2, null);
        ledger.groups.put(91L, group);
        var tracker = new CoastTracking(level, ledger);
        int chunks = level.getChunkSource().getLoadedChunksCount();
        h.assertTrue(tracker.navigationNeighbour(90, true) == 91 && tracker.navigationGroup(91) == group,
                "Ship not discoverable from analytic ledger");
        h.assertTrue(tracker.owns(91) && !tracker.leased(91) && ledger.projections.isEmpty() && !ledger.isDirty()
                        && chunks == level.getChunkSource().getLoadedChunksCount(),
                "Map read changed coast ownership, chunks or ledger");
        tracker.close();
        h.succeed();
    }
}
