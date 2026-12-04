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
import org.valkyrienskies.core.internal.ships.VsiPhysShip;
import org.valkyrienskies.mod.common.IShipObjectWorldServerProvider;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.assembly.ShipAssembler;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.orbit.ActiveOrbit;
import shipwrights.genesis.space.orbit.CelestialMotion;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.OrbitalSystem;
import shipwrights.genesis.space.orbit.OrbitalElements;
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
import java.util.OptionalDouble;
import java.util.HashSet;
import java.util.Set;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

final class OrbitMeasurementTestCases {
    private static final double PERIOD = 8;
    private static final int PERIODS = 4;
    private static final int LOAD_OBSERVATIONS = 100;
    private static final int SEED_OBSERVATIONS = 120;
    private static final TicketType<String> TICKET = TicketType.create("orbit_measurement", String::compareTo);
    private enum Mode { FREE, SLEEP, POINT, ANALYTIC, LIVE, DYNAMICS, REFERENCE, BURN, CAP, SURFACE, PRECISION }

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

    static void live(GameTestHelper helper) {
        var snapshot = OrbitalMode.snapshot().orElseThrow(() -> new IllegalStateException("Orbital mode not registered"));
        var primary = snapshot.system().body("genesis_orbit_test:primary");
        Vector3d centre = new Vector3d(snapshot.fixedCentre(primary));
        run(helper, List.of(new Trial("live", Mode.LIVE, centre, new Vector3d(centre).add(64, 0, 0),
                new Vector3d(0, 0, 50), new Vector3d(), primary.mu(), 2 * 2 * Math.PI * 64 / 50)));
    }

    static void dynamics(GameTestHelper helper, String name, double duration) {
        Vector3d centre = new Vector3d((name.equals("timeJumps") || name.equals("blockedJump")) ? 2000000 : 4000000, 0, 0);
        run(helper, List.of(new Trial(name, Mode.DYNAMICS, centre, new Vector3d(centre).add(100, 0, 0),
                new Vector3d(), new Vector3d(), 0, duration)));
    }

    static void isolated(GameTestHelper helper, String kind) {
        Mode mode = Mode.valueOf(kind);
        run(helper, List.of(new Trial("isolated-" + kind, mode, new Vector3d(), new Vector3d(1000, 0, 0),
                new Vector3d(0, 0, 50), new Vector3d(), mode == Mode.FREE ? 0 : 2500000, 64)));
    }

    static void references(GameTestHelper helper) {
        List<Trial> trials = new ArrayList<>();
        for (int offset : new int[]{0, 130000}) {
            for (int speed : new int[]{50, 150, 200}) {
                Vector3d centre = new Vector3d(offset, (trials.size() % 3) * 16, -offset);
                trials.add(new Trial("reference-" + speed + "-" + offset, Mode.REFERENCE, centre,
                        new Vector3d(centre).add(1000, 0, 0), new Vector3d(0, 0, speed), new Vector3d(),
                        1000.0 * speed * speed, 10 * 2 * Math.PI * 1000 / speed));
            }
        }
        Vector3d centre = new Vector3d(0, 48, 0);
        trials.add(new Trial("burn-200-0", Mode.BURN, centre, new Vector3d(centre).add(1000, 0, 0),
                new Vector3d(0, 0, 200), new Vector3d(), 40000000, 6 * 2 * Math.PI * 1000 / 200));
        addSafetyTrials(trials);
        for (int offset : new int[]{130000, 4000000, 16777210, 16777222, 29999000, -29999000}) {
            var start = new Vector3d(offset, 70, 8000);
            trials.add(new Trial("precision-" + offset, Mode.PRECISION, new Vector3d(start).sub(0, 1000, 0), start,
                    new Vector3d(0, 0, 20), new Vector3d(), 1e-5, 4));
        }
        run(helper, trials);
    }

    static void safety(GameTestHelper helper) {
        List<Trial> trials = new ArrayList<>();
        addSafetyTrials(trials);
        run(helper, trials);
    }

    private static void addSafetyTrials(List<Trial> trials) {
        for (Mode mode : List.of(Mode.CAP, Mode.SURFACE)) {
            Vector3d origin = new Vector3d(4096, mode == Mode.CAP ? 96 : 128, -4096);
            trials.add(new Trial(mode.name().toLowerCase(Locale.ROOT), mode, origin, new Vector3d(origin).add(1000, 0, 0),
                    new Vector3d(mode == Mode.CAP ? -399.9 : -10, 0, 0), new Vector3d(), 40000000, mode == Mode.CAP ? 0.4 : 4));
        }
        trials.add(new Trial("cap-diagonal", Mode.CAP, new Vector3d(4096, 72, -4096), new Vector3d(5096, 72, -4096),
                new Vector3d(-4, 0, 3).normalize(399.9), new Vector3d(), 40000000, 0.4));
        for (int phase = 0; phase < 8; phase++) {
            Vector3d origin = new Vector3d(4096, -24 + 12 * phase, -4096);
            double speed = 400;
            trials.add(new Trial("surface-phase-" + phase, Mode.SURFACE, origin,
                    new Vector3d(origin).add(1000 + phase * speed / 480, 0, 0), new Vector3d(-speed, 0, 0),
                    new Vector3d(), 40000000, 4));
        }
        for (boolean inside : List.of(false, true)) {
            Vector3d origin = new Vector3d(-4096, inside ? 84 : 96, -4096);
            trials.add(new Trial(inside ? "surface-inside" : "surface-close", Mode.SURFACE, origin,
                    new Vector3d(origin).add(inside ? 978 : 982, 0, 0), new Vector3d(inside ? 0 : -400, 0, 0),
                    new Vector3d(), 40000000, 4));
        }
        for (int x : new int[]{10000000, 29999000}) {
            var centre = new Vector3d(x - 978, 48, -4096);
            trials.add(new Trial("surface-inside-" + x, Mode.SURFACE, centre, new Vector3d(x, 48, -4096),
                    new Vector3d(), new Vector3d(), 40000000, 4));
        }
    }

    private static void run(GameTestHelper helper, List<Trial> trials) {
        ServerLevel space = CelestialTravel.space(helper.getLevel()).orElseThrow();
        var pipeline = ((IShipObjectWorldServerProvider) space.getServer()).getVsPipeline();
        helper.assertTrue(pipeline != null && !pipeline.isUsingDummyPhysics(), "VS is using dummy physics");
        List<Probe> probes = new ArrayList<>();

        class Driver implements Runnable {
            String failure;
            boolean stalled;
            long nextGameTick;

            public void run() {
                if (trials.get(0).mode == Mode.LIVE || trials.get(0).mode == Mode.DYNAMICS) {
                    long now = System.nanoTime();
                    for (long left; (left = nextGameTick - System.nanoTime()) > 0;) LockSupport.parkNanos(left);
                    nextGameTick = Math.max(now, nextGameTick) + 1_000_000_000L / 20;
                }
                if (probes.size() < trials.size() && (probes.isEmpty() || probes.get(probes.size() - 1).warm > 0))
                    probes.add(new Probe(space, trials.get(probes.size())));
                for (Probe probe : probes) {
                    probe.gameTick = space.getGameTime();
                    if (space.getGameTime() % 10 == 0) probe.sampleLoad();
                    if (probe.ready && !probe.seeded) probe.seed();
                    if (probe.dynamics != null && probe.started && !probe.done) probe.dynamics.gameTick(probe.elapsed);
                    if (failure == null && probe.error != null) failure = probe.error;
                }
                if (!stalled && trials.get(0).mode == Mode.SLEEP && probes.get(0).elapsed > 2) {
                    stalled = true;
                    for (Probe p : probes) p.stallTick = space.getGameTime();
                    long end = System.nanoTime() + 200_000_000L;
                    for (long left; (left = end - System.nanoTime()) > 0;) LockSupport.parkNanos(left);
                }
                if (failure == null && helper.getTick() >= (trials.get(0).mode == Mode.REFERENCE ? 1999990 : 29990)) failure = "measurement timeout: " + probes.stream().filter(p -> !p.done)
                        .map(p -> p.trial.name + " warm=" + p.warm + " elapsed=" + p.elapsed).toList();
                boolean setupFailed = probes.stream().anyMatch(p -> p.error != null && !p.started);
                if (!setupFailed && helper.getTick() < (trials.get(0).mode == Mode.REFERENCE ? 1999990 : 29990)
                        && (probes.size() < trials.size() || probes.stream().anyMatch(p -> !p.done && p.error == null))) {
                    helper.fail("measuring");
                }
                for (Probe p : probes) {
                    if (failure == null && p.dynamics != null) failure = p.dynamics.completionError();
                    p.close();
                    if (failure == null && p.trial.mode == Mode.FREE && p.positionError > 0.5)
                        failure = p.trial.name + " free-flight position error " + p.positionError;
                    if (failure == null && p.held > 0) failure = p.trial.name + ": " + p.held + " frozen physics steps";
                    if (failure == null && p.trial.mu > 0 && !p.moved) failure = p.trial.name + ": physics body never moved";
                    if (failure == null && p.trial.mode == Mode.FREE && p.maxVelocityError > p.trial.velocity.length() * 1e-4)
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
        final DynamicsTrial dynamics;
        Vector3dc seedPosition, seedVelocity;
        volatile String error;
        int missingLoads, missingSeed;
        volatile String load = ",false,false,false,0,0,false";

        void sampleLoad() {
            var world = VSGameUtilsKt.getShipObjectWorld(level);
            boolean loaded = world.getLoadedShips().getById(ship.getId()) != null;
            double mass = ship.getInertiaData().getMass();
            if (warm == 0 && ++missingLoads == LOAD_OBSERVATIONS && error == null)
                error = trial.name + ": no dynamic physics body for ship " + ship.getId() + ", loaded=" + loaded + ", mass=" + mass + ", yard=" + yard;
            var pos = ship.getTransform().getPositionInWorld();
            var chunk = new ChunkPos(BlockPos.containing(pos.x(), pos.y(), pos.z()));
            var chunks = level.getChunkSource();
            load = "," + loaded + "," + chunks.hasChunk(chunk.x, chunk.z)
                    + "," + terrain.contains(chunk) + "," + chunk.x + "," + chunk.z + ","
                    + yard.stream().allMatch(c -> chunks.hasChunk(c.x, c.z));
        }
        volatile double warm, elapsed;
        volatile boolean started;
        boolean pulsed;
        double maxVelocityError, positionError;
        boolean moved;
        Vector3d last;
        int held;
        int precisionSteps;
        Vector3dc precisionPrediction;
        double burnBase, accumulatedBurn;
        final ShipGravityStep integrator = ShipGravityStep.configured();
        final OrbitalSystem system;
        final CelestialMotion fixed;
        final ActiveOrbit orbit = new ActiveOrbit("fixture");
        StateVector analyticSeed;
        double analyticEpoch, maxReferenceError, maxAnalyticError, peak, burnVelocityError;
        boolean postBurn;
        Vector3dc expectedBurnVelocity;

        boolean controlled() { return trial.mode.ordinal() >= Mode.REFERENCE.ordinal(); }

        Probe(ServerLevel level, Trial trial) {
            this.level = level;
            this.trial = trial;
            system = controlled() ? OrbitalSystem.builder().root("fixture", trial.mu, trial.mode == Mode.SURFACE ? 980 : 1,
                    OptionalDouble.of(Double.POSITIVE_INFINITY)).build() : null;
            fixed = CelestialMotion.stationary(trial.centre);
            dimension = VSGameUtilsKt.getDimensionId(level);
            dynamics = trial.mode == Mode.DYNAMICS ? new DynamicsTrial(level, trial.name) : null;
            seedPosition = trial.start;
            seedVelocity = trial.velocity;
            Vector3d staging = new Vector3d(trial.start).add(0, 64, 0);
            BlockPos a = BlockPos.containing(staging.x, staging.y, staging.z);
            loadCourse();
            level.getChunkAt(a);
            List<BlockPos> blocks = List.of(a, a.east(), a.above(), a.south());
            for (BlockPos block : blocks) {
                level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
                if (!level.getBlockState(block).is(Blocks.STONE)) throw new IllegalStateException("Missing fixture stone at " + block);
            }
            ship = ShipAssembler.INSTANCE.assembleToShip(level, blocks, true, 1.0, false);
            ship.getActiveChunksSet().forEach((x, z) -> yard.add(new ChunkPos(x, z)));
            for (ChunkPos chunk : yard) level.getChunkSource().addRegionTicket(TICKET, chunk, 2, trial.name);
            try {
                Path dir = Path.of(System.getProperty("genesis.orbitMeasurements", "../build/orbit-measurements"));
                Files.createDirectories(dir);
                csv = Files.newBufferedWriter(dir.resolve(trial.name + ".csv"));
                if (dynamics != null) csv.write("epoch,day,cycling,primary,expectedPositionError,clockLead,velocityChange,velocityError,stalling,rate,rebased,modelError,residualX,residualY,residualZ,expectedKick,impulseError,impulseAllowance,");
                csv.write("t,dt,gameTick,nanos,stallTick,x,y,z,vx,vy,vz,wx,wy,wz,sleeping,fx,fy,fz,mass,energy,hx,hy,hz,radius,fallback,referenceError,analyticError,a,e,burnVelocityError,vsLoaded,terrainLoaded,ticketed,gameChunkX,gameChunkZ,yardLoaded,kinematicTarget,heldSteps\n");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            listener = VSGameUtilsKt.getVsCore().getPhysTickEvent().on(this::tick);
        }

        void loadCourse() {
            double radius = trial.start.distance(trial.centre);
            if (trial.mode == Mode.PRECISION) {
                for (double z = 0; z <= trial.duration * 20; z += 8) cover(trial.start.x, trial.start.z + z);
            } else if (dynamics != null) {
                for (int x = -224; x <= 224; x += 16) for (int z = -224; z <= 224; z += 16)
                    cover(trial.centre.x + x, trial.centre.z + z);
            } else if ((trial.name.startsWith("isolated-") && trial.mode != Mode.FREE) || controlled()) {
                if (trial.mode == Mode.CAP || trial.mode == Mode.SURFACE) {
                    for (int x = 800; x <= 1000; x += 8) {
                        for (int z = 0; z <= (trial.velocity.z != 0 ? 104 : 0); z += 8) cover(trial.centre.x + x, trial.centre.z + z);
                    }
                } else {
                    for (double angle = 0; angle < 2 * Math.PI; angle += 0.008) {
                        for (int r = 1000; r <= (trial.mode == Mode.BURN ? 1048 : 1000); r += 8)
                            cover(trial.centre.x + r * Math.cos(angle), trial.centre.z + r * Math.sin(angle));
                    }
                }
            } else if (trial.mu > 0) {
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
            for (ChunkPos chunk : terrain) {
                level.getChunkSource().addRegionTicket(TICKET, chunk, 2, trial.name);
                level.getChunk(chunk.x, chunk.z);
            }
        }

        void cover(double x, double z) {
            ChunkPos at = new ChunkPos(BlockPos.containing(x, 0, z));
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) terrain.add(new ChunkPos(at.x + dx, at.z + dz));
            }
        }

        void seed() {
            if (dynamics != null) {
                StateVector seed = dynamics.seed();
                seedPosition = seed.position();
                seedVelocity = seed.velocity();
            }
            seeded = true;
            VSGameUtilsKt.getShipObjectWorld(level).teleportShip(ship, VSGameUtilsKt.getVsCore().newShipTeleportData(
                    seedPosition, ship.getTransform().getShipToWorldRotation(), seedVelocity, trial.omega,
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
                    if (!(body.getMass() > 0)) {
                        error = trial.name + ": invalid physics mass " + body.getMass() + " for ship " + ship.getId();
                        return;
                    }
                    warm += dt;
                    ready = warm >= 15;
                    return;
                }
                var state = body.getKinematics();
                Vector3dc p = state.getPosition(), v = state.getVelocity(), w = state.getAngularVelocity();
                if (!started && (p.distance(seedPosition) > 8 || v.distance(seedVelocity) > 0.001
                        || body instanceof VsiPhysShip phys && phys.getKinematicTarget() != null)) {
                    if (++missingSeed >= SEED_OBSERVATIONS)
                        error = trial.name + ": teleport seed not observed for ship " + ship.getId() + ", position=" + p + ", velocity=" + v;
                    return;
                }
                started = true;
                if (body.isStatic() || body.getLiquidOverlap() > 0 || !p.isFinite() || !v.isFinite() || !w.isFinite())
                    throw new IllegalStateException("invalid or non-vacuum dynamic body");
                Vector3d r = p.sub(trial.centre, new Vector3d());
                Vector3d f = new Vector3d();
                boolean fallback = false;
                StateVector actual = new StateVector(r, v);
                double refError = Double.NaN, analyticError = 0, axis = 0, eccentricity = 0;
                if (dynamics != null) {
                    error = dynamics.observe(ship.getId(), p, v, elapsed, dt, elapsed + 1e-9 >= trial.duration, csv);
                } else if (trial.mode == Mode.LIVE) {
                    double phase = elapsed * 50 / 64;
                    analyticError = r.distance(64 * Math.cos(phase), 0, 64 * Math.sin(phase));
                    if (analyticError > 0.5) error = "Production gravity phase error " + analyticError;
                } else if (trial.mode == Mode.PRECISION) {
                    double q = Math.ulp(p.x()) * integrator.substeps() / dt;
                    if (precisionSteps < 128) {
                        if (precisionPrediction != null) {
                            analyticError = Math.abs(v.x() - precisionPrediction.x());
                            if (analyticError > 1e-8 + 12 * Math.ulp((float) Math.abs(v.x()))) error = trial.name + ": native prediction error " + analyticError;
                        }
                        double[] fractions = {0, 0.25, 0.49, 0.51, 1, 2, -0.49, -0.51};
                        f.x = fractions[(precisionSteps / 4) % fractions.length] * q * integrator.substeps() * body.getMass() / dt;
                        precisionPrediction = integrator.predict(p, v, f, dt, body.getMass());
                        body.applyWorldForce(f, p);
                    } else {
                        if (precisionSteps == 128) burnBase = v.x();
                        if (precisionSteps > 128) accumulatedBurn += v.x() - precisionPrediction.x();
                        f.set(integrator.applyPatched(orbit, body, new StateVector(p, v), system, fixed, Epoch.at(elapsed), 400, dt));
                        precisionPrediction = integrator.predict(p, v, f, dt, body.getMass());
                        body.applyWorldForce(new Vector3d(body.getMass() * 0.0073, 0, 0), p);
                        burnVelocityError = Math.abs(orbit.reference().velocity().x() - burnBase - accumulatedBurn);
                        if (elapsed + 1e-9 >= trial.duration && (accumulatedBurn < 0.01 || burnVelocityError > 0.0003))
                            error = trial.name + ": weak burn=" + accumulatedBurn + " reference error=" + burnVelocityError;
                    }
                    precisionSteps++;
                } else if (controlled()) {
                    if (analyticSeed == null) analyticSeed = new StateVector(trial.start.sub(trial.centre, new Vector3d()), trial.velocity);
                    boolean coast = trial.mode == Mode.REFERENCE || trial.mode == Mode.BURN;
                    if (coast) {
                        if (trial.mode == Mode.REFERENCE) {
                            double phase = elapsed * trial.velocity.length() / 1000;
                            analyticError = r.distance(1000 * Math.cos(phase), 0, 1000 * Math.sin(phase));
                        } else analyticError = r.distance(advance(analyticSeed, elapsed - analyticEpoch).position());
                        if (orbit.reference() != null) refError = orbit.reference().position().distance(r);
                        var elements = OrbitalElements.of(trial.mu, actual);
                        axis = elements.semiMajorAxis();
                        eccentricity = elements.eccentricity();
                        maxAnalyticError = Math.max(maxAnalyticError, analyticError);
                        if (Double.isFinite(refError)) maxReferenceError = Math.max(maxReferenceError, refError);
                        peak = Math.max(peak, v.length());
                        if (elapsed + 1e-9 >= trial.duration) {
                            if (maxAnalyticError > 0.5 || maxReferenceError > 0.5 || burnVelocityError > 0.02)
                                error = trial.name + ": analytic=" + maxAnalyticError + " reference=" + maxReferenceError + " burn=" + burnVelocityError;
                            if (trial.mode == Mode.REFERENCE && (Math.abs(axis / 1000 - 1) > 1e-3 || eccentricity > 1e-3
                                    || Math.abs(peak / trial.velocity.length() - 1) > 1e-3)) error = trial.name + ": elements or peak speed";
                        }
                    } else if (trial.mode == Mode.CAP && (v.length() > 400 || elapsed > 0.1 && v.length() < 400 - capIncrement(p.x(), dt))) {
                        error = trial.name + ": speed " + v.length();
                    } else if (trial.mode == Mode.SURFACE && (r.length() < (trial.name.equals("surface-close")
                            ? trial.start.distance(trial.centre) + dt * (1 - (integrator.substeps() + 1.0) / (2 * integrator.substeps())) * trial.velocity.x
                            : Math.min(980, trial.start.distance(trial.centre))) - 1e-5
                            || v.x() > 2 + Math.ulp(2f) + integrator.substeps() * Math.ulp(p.x()) / dt || trial.name.equals("surface-close") && elapsed == dt && Math.abs(v.x()) > 1e-6
                            || elapsed > 3 && (r.length() < 980 || r.length() > 981 || v.length() > 0.001))) {
                        error = trial.name + ": radius " + r.length() + " speed " + v.length();
                    }
                    f.set(integrator.applyPatched(orbit, body, new StateVector(p, v), system, fixed, Epoch.at(elapsed), 400, dt));
                    fallback = orbit.fallback();
                    if (postBurn && !pulsed) {
                        pulsed = true;
                        burnVelocityError = v.distance(expectedBurnVelocity);
                        analyticSeed = actual;
                        analyticEpoch = elapsed;
                    }
                    if (trial.mode == Mode.BURN && !postBurn && elapsed >= 32) {
                        Vector3d burn = v.normalize(2, new Vector3d());
                        body.applyWorldForce(burn.mul(body.getMass() / dt, new Vector3d()), p);
                        expectedBurnVelocity = v.add(f.mul(dt / body.getMass(), new Vector3d()), new Vector3d()).add(burn);
                        postBurn = true;
                    }
                } else if (trial.mu > 0 && elapsed + 1e-9 < trial.duration) {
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
                if (!controlled() && f.lengthSquared() > 0) body.applyWorldForce(f, p);
                Vector3d h = r.cross(v, new Vector3d());
                double energy = v.lengthSquared() / 2 - (trial.mu == 0 ? 0 : trial.mu / r.length());
                csv.write(elapsed + "," + dt + "," + gameTick + "," + System.nanoTime() + "," + stallTick + vector(p)
                        + vector(v) + vector(w) + "," + body.isSleeping() + vector(f) + "," + body.getMass() + ","
                        + energy + vector(h) + "," + r.length() + "," + fallback + "," + refError + "," + analyticError + "," + axis + "," + eccentricity + "," + burnVelocityError + load + "," + (body instanceof VsiPhysShip phys && phys.getKinematicTarget() != null) + "," + held + "\n");
                if (elapsed + 1e-9 >= trial.duration || error != null) csv.flush();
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

        private double capIncrement(double x, double dt) {
            int n = integrator.substeps();
            return integrator.floatVelocity() ? n * Math.ulp(400.0f) : n * Math.ulp(x) / (dt / n);
        }

        private StateVector advance(StateVector seed, double delta) {
            return ((PropagationResult.Success) KeplerPropagator.propagate(trial.mu, seed, delta)).state();
        }

        private static String vector(Vector3dc v) {
            return "," + v.x() + "," + v.y() + "," + v.z();
        }

        synchronized void close() {
            done = true;
            if (dynamics != null) dynamics.close();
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
