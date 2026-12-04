package shipwrights.genesis.compat.vs;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.valkyrienskies.core.api.event.RegisteredListener;
import org.valkyrienskies.core.api.events.PhysTickEvent;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.mod.common.IShipObjectWorldServerProvider;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;
import shipwrights.genesis.space.orbit.KeplerPropagator;
import shipwrights.genesis.space.orbit.PropagationResult;
import shipwrights.genesis.space.orbit.StateVector;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

final class OrbitMeasurementTestCases {
    private static final double PERIOD = 8;
    private static final int PERIODS = 4;
    private static final TicketType<String> TICKET = TicketType.create("orbit_measurement", String::compareTo);
    private enum Mode { FREE, SLEEP, POINT, ANALYTIC }

    private record Trial(String name, Mode mode, Vector3d centre, Vector3d start, Vector3d velocity, Vector3d omega,
                         double mu, double duration) {}

    static void freeFlight(GameTestHelper helper) {
        List<Trial> trials = new ArrayList<>();
        for (int speed : new int[]{50, 150, 200, 250}) {
            for (int heading = 0; heading < 3; heading++) {
                Vector3d direction = switch (heading) {
                    case 0 -> new Vector3d(1, 0, 0);
                    case 1 -> new Vector3d(-1, 0, 1);
                    default -> new Vector3d(0, 0, -1);
                };
                trials.add(new Trial("free-" + speed + "-" + heading, Mode.FREE, new Vector3d(),
                        new Vector3d(4096, 10 + trials.size() * 12, 4096), direction.normalize(speed),
                        new Vector3d(0, heading == 2 ? 0.4 : 0, 0), 0, 10));
            }
        }
        run(helper, trials);
    }

    static void sleep(GameTestHelper helper) {
        List<Trial> trials = new ArrayList<>();
        for (double speed : new double[]{0, 0.001, 0.01, 0.1, 1}) {
            trials.add(new Trial("sleep-" + speed, Mode.SLEEP, new Vector3d(),
                    new Vector3d(-4096, 16 + trials.size() * 12, 4096), new Vector3d(speed, 0, 0),
                    new Vector3d(), 0, 31));
        }
        run(helper, trials);
    }

    static void orbits(GameTestHelper helper, boolean analytic) {
        List<Trial> trials = new ArrayList<>();
        for (int offset : new int[]{0, 130000}) {
            for (int speed : new int[]{50, 150, 200}) {
                Vector3d centre = new Vector3d(offset, 0, -offset);
                double radius = speed * PERIOD / (2 * Math.PI);
                Mode mode = analytic ? Mode.ANALYTIC : Mode.POINT;
                trials.add(new Trial(mode.name().toLowerCase(Locale.ROOT) + "-" + speed + "-" + offset,
                        mode, centre, new Vector3d(centre).add(radius, 0, 0), new Vector3d(0, 0, speed),
                        new Vector3d(), radius * speed * speed, PERIOD * PERIODS));
            }
        }
        run(helper, trials);
    }

    private static void run(GameTestHelper helper, List<Trial> trials) {
        ServerLevel space = CelestialTravel.space(helper.getLevel()).orElseThrow();
        var pipeline = ((IShipObjectWorldServerProvider) space.getServer()).getVsPipeline();
        helper.assertTrue(pipeline != null && !pipeline.isUsingDummyPhysics(), "VS is using dummy physics");
        List<Probe> probes = new ArrayList<>();
        for (Trial trial : trials) probes.add(new Probe(space, trial));
        class Driver implements Runnable {
            String failure;
            boolean stalled;

            public void run() {
                for (Probe probe : probes) {
                    probe.gameTick = space.getGameTime();
                    if (probe.ready && !probe.seeded) probe.seed();
                    if (probe.error != null) failure = probe.error;
                }
                if (!stalled && trials.get(0).mode == Mode.SLEEP && probes.get(0).elapsed > 2) {
                    stalled = true;
                    for (Probe p : probes) p.stallTick = space.getGameTime();
                    long end = System.nanoTime() + 200_000_000L;
                    for (long left; (left = end - System.nanoTime()) > 0;) LockSupport.parkNanos(left);
                }
                if (helper.getTick() >= 29990) failure = "measurement timeout: " + probes.stream().filter(p -> !p.done)
                        .map(p -> p.trial.name + " warm=" + p.warm + " elapsed=" + p.elapsed).toList();
                if (failure == null && probes.stream().anyMatch(p -> !p.done)) {
                    helper.fail("measuring");
                }
                for (Probe p : probes) {
                    p.close();
                    if (p.trial.mode == Mode.FREE && p.positionError > 0.5)
                        failure = p.trial.name + " free-flight position error " + p.positionError;
                    if (p.held > 0) failure = p.trial.name + ": " + p.held + " frozen physics steps";
                    if (p.trial.mu > 0 && !p.moved) failure = p.trial.name + ": physics body never moved";
                    if (p.trial.mode == Mode.FREE && p.maxVelocityError > p.trial.velocity.length() * 1e-4)
                        failure = p.trial.name + " velocity error " + p.maxVelocityError + " exceeds 0.01% of seed";
                }

            }
        }
        Driver driver = new Driver();
        helper.startSequence().thenWaitUntil(driver).thenExecute(() -> {
            if (driver.failure != null) helper.fail(driver.failure);
        }).thenSucceed();
    }

    private static final class Probe {
        final ServerLevel level;
        final Trial trial;
        final String dimension;
        final ServerShip ship;
        final Set<ChunkPos> yard = new HashSet<>();
        final Set<ChunkPos> terrain = new HashSet<>();
        final RegisteredListener listener;
        final BufferedWriter csv;
        volatile long gameTick, stallTick = -1;
        volatile boolean ready, seeded, done;
        volatile String error;
        volatile double warm, elapsed;
        boolean started, pulsed;
        double maxVelocityError, positionError;
        boolean moved;
        Vector3d last;
        int held;

        Probe(ServerLevel level, Trial trial) {
            this.level = level;
            this.trial = trial;
            dimension = VSGameUtilsKt.getDimensionId(level);
            Vector3d staging = new Vector3d(trial.start).add(0, 64, 0);
            BlockPos a = BlockPos.containing(staging.x, staging.y, staging.z);
            loadCourse();
            level.getChunkAt(a);
            List<BlockPos> blocks = List.of(a, a.east(), a.above(), a.south());
            for (BlockPos block : blocks) level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
            ship = ShipAssembler.INSTANCE.assembleToShip(level, blocks, true, 1.0, false);
            ship.getActiveChunksSet().forEach((x, z) -> yard.add(new ChunkPos(x, z)));
            for (ChunkPos chunk : yard) level.getChunkSource().addRegionTicket(TICKET, chunk, 2, trial.name);
            try {
                Path dir = Path.of(System.getProperty("genesis.orbitMeasurements", "../build/orbit-measurements"));
                Files.createDirectories(dir);
                csv = Files.newBufferedWriter(dir.resolve(trial.name + ".csv"));
                csv.write("t,dt,gameTick,nanos,stallTick,x,y,z,vx,vy,vz,wx,wy,wz,sleeping,fx,fy,fz,mass,energy,hx,hy,hz,radius,fallback\n");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            listener = VSGameUtilsKt.getVsCore().getPhysTickEvent().on(this::tick);
        }

        void loadCourse() {
            double radius = trial.start.distance(trial.centre);
            if (trial.mu > 0) {
                for (double angle = 0; angle < 2 * Math.PI; angle += 4 / radius) {
                    for (double scale = 0.95; scale <= 1.36; scale += 8 / radius) {
                        cover(trial.centre.x + radius * scale * Math.cos(angle),
                                trial.centre.z + radius * scale * Math.sin(angle));
                    }
                }
            } else {
                int steps = 1 + (int) (trial.duration * trial.velocity.length() / 8);
                for (int i = 0; i <= steps; i++) {
                    double t = trial.duration * i / steps;
                    cover(trial.start.x + t * trial.velocity.x, trial.start.z + t * trial.velocity.z);
                }
            }
            for (ChunkPos chunk : terrain) level.getChunkSource().addRegionTicket(TICKET, chunk, 2, trial.name);
        }

        void cover(double x, double z) {
            ChunkPos at = new ChunkPos(BlockPos.containing(x, 0, z));
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) terrain.add(new ChunkPos(at.x + dx, at.z + dz));
            }
        }

        void seed() {
            seeded = true;
            VSGameUtilsKt.getShipObjectWorld(level).teleportShip(ship, VSGameUtilsKt.getVsCore().newShipTeleportData(
                    trial.start, ship.getTransform().getShipToWorldRotation(), trial.velocity, trial.omega,
                    dimension, null, null));
        }

        synchronized void tick(PhysTickEvent event) {
            if (done || error != null || !dimension.equals(event.getWorld().getDimension())) return;
            try {
                PhysShip body = event.getWorld().getShipById(ship.getId());
                if (body == null) {
                    if (started) error = trial.name + ": lost physics body";
                    return;
                }
                double dt = event.getDelta();
                if (!(dt > 0 && Double.isFinite(dt))) throw new IllegalStateException("invalid dt " + dt);
                if (!seeded) {
                    warm += dt;
                    ready = warm >= 6;
                    return;
                }
                var state = body.getKinematics();
                Vector3dc p = state.getPosition(), v = state.getVelocity(), w = state.getAngularVelocity();
                if (!started && p.distance(trial.start) > 8) return;
                started = true;
                if (body.isStatic() || body.getLiquidOverlap() > 0 || !p.isFinite() || !v.isFinite() || !w.isFinite())
                    throw new IllegalStateException("invalid or non-vacuum dynamic body");
                Vector3d r = p.sub(trial.centre, new Vector3d());
                Vector3d f = new Vector3d();
                boolean fallback = false;
                if (trial.mu > 0 && elapsed + 1e-9 < trial.duration) {
                    if (trial.mode == Mode.ANALYTIC && KeplerPropagator.propagate(trial.mu, new StateVector(r, v), dt)
                            instanceof PropagationResult.Success step) {
                        step.state().velocity().sub(v, f).mul(body.getMass() / dt);
                    } else {
                        fallback = trial.mode == Mode.ANALYTIC;
                        f.set(r).mul(-body.getMass() * trial.mu / Math.pow(r.length(), 3));
                    }
                } else if (trial.mode == Mode.SLEEP && elapsed + 1e-9 >= 30 && !pulsed) {
                    f.x = body.getMass() / dt;
                    pulsed = true;
                }
                if (f.lengthSquared() > 0) body.applyWorldForce(f, p);
                Vector3d h = r.cross(v, new Vector3d());
                double energy = v.lengthSquared() / 2 - (trial.mu == 0 ? 0 : trial.mu / r.length());
                csv.write(elapsed + "," + dt + "," + gameTick + "," + System.nanoTime() + "," + stallTick + vector(p)
                        + vector(v) + vector(w) + "," + body.isSleeping() + vector(f) + "," + body.getMass() + ","
                        + energy + vector(h) + "," + r.length() + "," + fallback + "\n");
                if (last != null && last.equals(p) && v.length() > 1) held++;
                last = new Vector3d(p);
                if (p.distance(trial.start) > 1) moved = true;
                if (trial.mode == Mode.FREE) positionError = Math.max(positionError,
                        new Vector3d(trial.start).fma(elapsed, trial.velocity).distance(p));
                maxVelocityError = Math.max(maxVelocityError, v.distance(trial.velocity));
                if (elapsed + 1e-9 >= trial.duration) done = true;
                else elapsed += dt;
            } catch (RuntimeException | IOException e) {
                error = trial.name + ": " + e;
            }
        }

        private static String vector(Vector3dc v) {
            return "," + v.x() + "," + v.y() + "," + v.z();
        }

        synchronized void close() {
            done = true;
            listener.unregister();
            for (ChunkPos chunk : terrain) level.getChunkSource().removeRegionTicket(TICKET, chunk, 2, trial.name);
            for (ChunkPos chunk : yard) level.getChunkSource().removeRegionTicket(TICKET, chunk, 2, trial.name);
            ShipAssembler.INSTANCE.deleteShip(level, ship, true, false);
            try {
                csv.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
