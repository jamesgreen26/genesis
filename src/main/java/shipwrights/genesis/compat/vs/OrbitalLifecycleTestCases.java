package shipwrights.genesis.compat.vs;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.ServerShip;
import shipwrights.genesis.space.OrbitalMode;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;

final class OrbitalLifecycleTestCases {
    private static final TicketType<String> TICKET = TicketType.create("orbital_lifecycle", String::compareTo);
    private static final Vector3d CENTRE = new Vector3d(2000000, 0, 0);

    public static void lifecycle(GameTestHelper h) throws Exception {
        var level = CelestialTravel.space(h.getLevel()).orElseThrow();
        var server = level.getServer();
        var world = VSGameUtilsKt.getShipObjectWorld(level);
        var stage = System.getProperty("genesis.lifecycleStage", "flight");
        if(stage.equals("corridors") || stage.equals("corridorRestart")){CoastCorridorTestCases.run(h,level,stage.equals("corridorRestart"));return;}
        if(stage.equals("fleet")){CoastFleetTestCases.run(h,level);return;}
        if(stage.equals("boundary")){CoastBoundaryTestCases.run(h,level);return;}
        if(stage.equals("pair")){CoastPairTestCases.run(h,level);return;}
        if(stage.equals("groups")){CoastGroupTestCases.run(h,level);return;}
        if(stage.equals("scenarios")){CoastScenarioTestCases.run(h,level);return;}
        var marker = Path.of("coast-checkpoint.txt");
        var ledger = CoastLedger.get(server, false);
        if (stage.equals("defaultOff")) {
            h.assertTrue(
                    VsCompat.gravityService == null && ledger == null, "Off world created an orbital service or ledger");
            h.succeed();
            return;
        }
        if (!stage.equals("flight")) {
            var line = Files.readString(marker).split(" ");
            long id = Long.parseLong(line[0]);
            var s = world.getAllShips().getById(id);
            h.assertTrue(s != null, "Lost VS ship on restart");
            boolean off = stage.equals("off");
            if (off) {
                h.startSequence().thenWaitUntil(() -> {
                    if (VsCompat.gravityService != null) throw new IllegalStateException("Mode-off gravity still running");
                    var remaining = CoastLedger.get(server,false);
                    if (remaining != null && !remaining.groups.isEmpty()) {
                        for (var g : remaining.groups.values()) for (var m : g.members())
                            if (!VsCompat.releasing(m.id())) throw new IllegalStateException("Lost handback protection");
                        h.fail("handback still in progress");
                    }
                    h.assertTrue(remaining == null && VsCompat.tracking() == null,"Empty handback retained ledger or tracker");
                    var expected = new Vector3d(Double.parseDouble(line[2]),Double.parseDouble(line[3]),Double.parseDouble(line[4]));
                    double elapsed = (level.dayTime() - Long.parseLong(line[1])) / 20.0;
                    h.assertTrue(s.getTransform().getPositionInWorld().distance(expected) <= 50 * (Math.abs(elapsed) + 0.10), "Off handback exceeded elapsed motion");
                }).thenSucceed();
                return;
            }
            h.assertTrue(VsCompat.gravityService.coastOwns(id),
                    "Wrong owner after restart: " + stage);
            var expected =
                    new Vector3d(Double.parseDouble(line[2]), Double.parseDouble(line[3]), Double.parseDouble(line[4]));
            double elapsed = (level.dayTime() - Long.parseLong(line[1])) / 20.0;
            h.assertTrue(s.getTransform().getPositionInWorld().distance(expected) <= 50 * (Math.abs(elapsed) + 0.10),
                    "Saved projection moved beyond elapsed simulated time");
            h.succeed();
            return;
        }
        var a = new BlockPos(2000064, 64, 0);
        var blocks = List.of(a, a.east(), a.above(), a.south());
        for (var b : blocks)
            level.setBlockAndUpdate(b, Blocks.STONE.defaultBlockState());
        var s = ShipAssembler.INSTANCE.assembleToShip(level, blocks, true, 1, false);
        long id = s.getId();
        var yard = new HashSet<ChunkPos>();
        s.getActiveChunksSet().forEach((x, z) -> yard.add(new ChunkPos(x, z)));
        for (int x = -6; x <= 6; x++)
            for (int z = -6; z <= 6; z++) {
                var c = new ChunkPos((2000000 >> 4) + x, z);
                level.getChunkSource().addRegionTicket(TICKET, c, 2, "course");
                level.getChunk(c.x, c.z);
            }
        for (var c : yard)
            level.getChunkSource().addRegionTicket(TICKET, c, 2, "yard");
        class Driver implements Runnable {
            int tick;
            long next;
            Vector3d anchor;
            long anchorGame;
            long frozenDay;
            ServerShip sunProbe;
            Vector3d first;
            int changes;
            ServerPlayer player;
            EmbeddedChannel channel;
            void check(boolean ok, String message) {
                if (!ok)
                    throw new IllegalStateException(message);
            }
            public void run() {
                long now = System.nanoTime();
                for (long d; (d = next - System.nanoTime()) > 0;)
                    LockSupport.parkNanos(d);
                next = Math.max(now, next) + 50_000_000;
                tick++;
                if (tick == 20) {
                    var sun = OrbitalMode.snapshot().orElseThrow().system().body("genesis:sun");
                    var block = BlockPos.containing(sun.minimumRadius() + 140, 10, 0);
                    level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
                    sunProbe = ShipAssembler.INSTANCE.assembleToShip(level, List.of(block), true, 1, false);
                }
                if (tick == 22) {
                    var sun = OrbitalMode.snapshot().orElseThrow().system().body("genesis:sun");
                    ShipTeleport.teleport(world, sunProbe, new Vector3d(sun.minimumRadius() + 140, 10, 0), new Quaterniond(),
                            new Vector3d(-30, 0, 0), new Vector3d(), VSGameUtilsKt.getDimensionId(level), false);
                }
                if (tick == 320)
                    ShipTeleport.teleport(world, s, new Vector3d(CENTRE).add(64, 0, 0),
                            s.getTransform().getShipToWorldRotation(), new Vector3d(0, 0, 50), new Vector3d(),
                            VSGameUtilsKt.getDimensionId(level), false);
                if (tick == 390)
                    for (var c : yard)
                        level.getChunkSource().removeRegionTicket(TICKET, c, 2, "yard");
                if (tick > 390 && anchor == null && VsCompat.gravityService.coastOwns(id)) {
                    var g = ledger.groups.get(id);
                    check(g != null && g.mode() == CoastLedger.Mode.COASTING, "Missing coasting record");
                    anchor = g.arc().relative().position().get(new Vector3d());
                    anchorGame = g.game();
                    first = new Vector3d(s.getTransform().getPositionInWorld());
                }
                if (anchor != null && tick < 720) {
                    var p = s.getTransform().getPositionInWorld();
                    if (first.distance(p) > 0.01) {
                        changes++;
                        first = new Vector3d(p);
                    }
                    double radius = p.distance(CENTRE);
                    check(Math.abs(radius - 64) < 1, "Projection radius " + radius);
                }
                if (tick == 520) {
                    check(anchor != null, "No coasting ship before daylight freeze");
                    frozenDay = level.dayTime();
                    level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
                }
                if (tick == 620 || tick == 690) {
                    double dt = (level.getGameTime() - anchorGame) / 20.0;
                    double phase = Math.atan2(anchor.z, anchor.x) + dt * 50 / 64;
                    var expected = new Vector3d(CENTRE).add(64 * Math.cos(phase), 0, 64 * Math.sin(phase));
                    check(s.getTransform().getPositionInWorld().distance(expected) < 16,
                            "Lost flight time across daylight transition");
                    if (tick == 620) {
                        check(level.dayTime() == frozenDay, "Celestial clock did not freeze");
                        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(true, server);
                    } else
                        check(level.dayTime() > frozenDay, "Celestial clock did not restart");
                }
                if (tick == 720) {
                    check(anchor != null && changes > 5, "Did not coast or move projection: " + changes);
                    double dt = (level.getGameTime() - anchorGame) / 20.0;
                    double angle = Math.atan2(anchor.z, anchor.x) + dt * 50 / 64;
                    var expected = new Vector3d(CENTRE).add(64 * Math.cos(angle), 0, 64 * Math.sin(angle));
                    check(s.getTransform().getPositionInWorld().distance(expected) < 50 * (6 / 20.0) + 1,
                            "Projection outside interval bound");
                    player = new ServerPlayer(server, level, new GameProfile(UUID.randomUUID(), "orbit_approach"));
                    var connection = new Connection(PacketFlow.SERVERBOUND);
                    channel = new EmbeddedChannel(connection);
                    connection.setProtocol(ConnectionProtocol.PLAY);
                    player.connection = new ServerGamePacketListenerImpl(server, connection, player);
                    player.moveTo(expected.x, expected.y + 5, expected.z);
                    level.addNewPlayer(player);
                }
                if (tick == 721) {
                    var p = s.getTransform().getPositionInWorld();
                    check(player.distanceToSqr(p.x(), p.y(), p.z()) < 225, "Approach did not refresh projection");
                    level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
                    channel.finishAndReleaseAll();
                    for (var c : yard)
                        level.getChunkSource().addRegionTicket(TICKET, c, 2, "yard");
                }
                if (tick == 950) {
                    check(!VsCompat.gravityService.coastOwns(id), "Reload never handed back");
                    check(Math.abs(s.getVelocity().length() - 50) < 1, "Wrong restored orbital velocity");
                    for (var c : yard)
                        level.getChunkSource().removeRegionTicket(TICKET, c, 2, "yard");
                }
                if (tick == 1200) {
                    check(VsCompat.gravityService.coastOwns(id), "Second unload not detected");
                    var stopped = ledger.groups.get(sunProbe.getId());
                    check(stopped != null && stopped.mode() == CoastLedger.Mode.PENDING
                                    && "genesis:sun".equals(stopped.arc().contact()),
                            "Unloaded Sun encounter was not held");
                    check(sunProbe.getTransform().getPositionInWorld().length()
                                    > OrbitalMode.snapshot().orElseThrow().system().body("genesis:sun").minimumRadius(),
                            "Sun projection penetrated the body");
                    server.saveEverything(false, true, true);
                    var p = s.getTransform().getPositionInWorld();
                    try {
                        Files.writeString(marker, id + " " + level.dayTime() + " " + p.x() + " " + p.y() + " " + p.z());
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    return;
                }
                h.fail("observing orbit");
            }
        }
        h.startSequence().thenWaitUntil(new Driver()).thenSucceed();
    }
}
