package shipwrights.genesis.compat.vs;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.GameRules;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.orbit.CelestialMotion;
import shipwrights.genesis.space.orbit.ClockedMotion;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.OrbitalFrame;
import shipwrights.genesis.space.orbit.OrbitalClock;
import shipwrights.genesis.space.orbit.PatchedConicPropagator;
import shipwrights.genesis.space.orbit.StateVector;

import java.io.BufferedWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.LockSupport;

final class DynamicsTrial {
    private static final double TRACKING_POSITION_TARGET = 0.5;
    private static final String STAR = "genesis_orbit_test:star";
    private static final String PLANET = "genesis_orbit_test:planet";
    private static final String FIXED = "genesis_orbit_test:primary";
    private final ServerLevel level;
    private final String name;
    private final boolean cycling;
    private final CelestialOrbitalSnapshot snapshot;
    private CelestialMotion motion;
    private String frame;
    private Epoch start;
    private StateVector initial;
    private Vector3dc previousVelocity;
    private long frozenDay;
    private volatile int requested, observed;
    private final List<BlockPos> obstacles = new ArrayList<>();
    private volatile StateVector latestRaw;
    private volatile boolean stalling;
    private int stalledSteps;
    private StateVector lagOracle;
    private boolean sawHandoff, sawRejection, sawReseed;
    private int transitions;
    private String lastFrame;
    private StateVector independentOrbit;
    private Epoch expectedClockEnd;
    private long firstSequence;
    private final ArrayDeque<StateVector> rawHistory = new ArrayDeque<>();
    private StateVector lastRaw;
    private int aligned, heldClock;
    private boolean resumedClock, sawOriginal;
    private long lastSequence = -1;
    private double landingError;
    private double speedError, referenceError;
    private Vector3dc previousOracleVelocity;
    private double expectedKick, impulseError, impulseAllowance;

    DynamicsTrial(ServerLevel level, String name) {
        this.level = level;
        this.name = name;
        snapshot = OrbitalMode.snapshot().orElseThrow();
        cycling = level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
    }

    StateVector seed() {
        boolean fixed = name.equals("daylightFrozen") || name.equals("timeJumps") || name.equals("blockedJump");
        if (fixed) level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, level.getServer());
        frozenDay = level.dayTime();
        Epoch t = Epoch.ofTicks(frozenDay);
        motion = snapshot.physicsMotion(t, !fixed);
        frame = name.equals("timeJumps") || name.equals("blockedJump") ? FIXED : PLANET;
        double radius = switch (name) {
            case "planetEntry" -> 50;
            case "planetExit" -> 33;
            case "timeJumps", "blockedJump" -> 64;
            default -> 16;
        };
        Vector3d velocity = switch (name) {
            case "planetEntry" -> new Vector3d(-32, 0, 0);
            case "planetExit" -> new Vector3d(32, 0, 0);
            default -> new Vector3d(0, 0, Math.sqrt(snapshot.system().body(frame).mu() / radius));
        };
        return OrbitalFrame.global(new StateVector(new Vector3d(radius, 0, 0), velocity), Optional.of(frame), motion, t);
    }

    void gameTick(double elapsed) {
        if (name.equals("blockedJump") && requested == 0 && elapsed > 1 && latestRaw != null) {
            var source = OrbitalFrame.relative(latestRaw, Optional.of(FIXED), motion, Epoch.ofTicks(frozenDay));
            var dest = OrbitalFrame.global(integrate(source, 160000, 4), Optional.of(FIXED), motion, Epoch.ofTicks(frozenDay)).position();
            BlockPos c = BlockPos.containing(dest.x(), dest.y(), dest.z());
            for (var cell : BlockPos.betweenClosed(c.offset(-6, -1, -6), c.offset(6, 1, 6))) {
                if (level.isEmptyBlock(cell)) {
                    level.setBlockAndUpdate(cell, Blocks.STONE.defaultBlockState());
                    obstacles.add(cell.immutable());
                }
            }
            requested++;
            level.getServer().overworld().setDayTime(frozenDay + 80);
        }
        if (name.equals("timeJumps") && requested == observed && requested < 2 && elapsed >= requested + 1) {
            long day = level.dayTime();
            requested++;
            level.getServer().overworld().setDayTime(day + (requested == 1 ? 20 : -40));
        }
        if (name.equals("laggedClock") && elapsed > 1 && requested == 0) {
            requested++;
            stalling = true;
            long end = System.nanoTime() + 350_000_000L;
            for (long left; (left = end - System.nanoTime()) > 0;) LockSupport.parkNanos(left);
            stalling = false;
        }
    }

    String observe(long id, Vector3dc p, Vector3dc v, double elapsed, double dt, boolean last, BufferedWriter csv) throws IOException {
        var sample = VsCompat.gravityService.sample(id);
        var raw = new StateVector(p, v);
        StateVector matched = sample == null ? null : raw.equals(sample.actual()) ? raw : sample.actual().equals(lastRaw) ? lastRaw : null;
        rawHistory.addLast(raw);
        if (rawHistory.size() > 128) rawHistory.removeFirst();
        lastRaw = raw;
        if (sample == null || matched == null || sample.sequence() == lastSequence || initial == null &&
                (name.equals("daylightFrozen") || name.equals("timeJumps") || name.equals("blockedJump")) && sample.cycling()) {
            csv.write("NaN,0,false,unaligned,NaN,NaN,NaN,NaN,false,NaN,false,NaN,NaN,NaN,NaN,NaN,NaN,NaN,");
            if (last) return "No aligned final observation";
            if (initial == null || (name.equals("timeJumps") || name.equals("blockedJump")) && requested > observed) return null;
            return "Missing or unaligned production sample";
        }
        lastSequence = sample.sequence();
        aligned++;
        p = matched.position();
        v = matched.velocity();
        latestRaw = matched;

        if (initial == null) {
            firstSequence = sample.sequence();
            start = sample.start();
            if (name.equals("planetEntry")) frame = STAR;
            initial = OrbitalFrame.relative(new StateVector(p, v), Optional.of(frame), motion, start);
        }
        double integrated = (sample.sequence() - firstSequence) * dt;
        double lead = sample.start().since(Epoch.ofTicks(sample.day()));
        double dv = previousVelocity == null ? 0 : previousVelocity.distance(v);
        var observedKick = previousVelocity == null ? new Vector3d() : v.sub(previousVelocity, new Vector3d());
        previousVelocity = new Vector3d(v);
        if (stalling) stalledSteps++;
        double error;
        if (name.equals("blockedJump")) {
            var rejection = VsCompat.gravityService.rejection(id);
            if (rejection != null && !sawRejection && sample.sequence() > rejection.sequence()) {
                if (!rejection.reason().equals("Destination hull obstructed or unloaded")) return "Wrong rejection: " + rejection.reason();
                double span = (sample.sequence() - rejection.sequence()) * dt;
                var unwarped = rejection.actual().position().fma(span, rejection.actual().velocity(), new Vector3d());
                double g = 160000 / Math.pow(64 - 1, 2);
                if (unwarped.distance(p) > g * span * (span + dt) + 1e-5) return "Rejected jump changed position";
                sawRejection = true;
                sawReseed = sample.rebased() && sample.reference() != null;
            }
            if (sample.landingSource() >= 0) return "Obstructed jump was accepted";
            if (requested > 0 && sample.day() == frozenDay + 80) observed++;
            error = dv;
            if (dv > 2) return "Unexpected discontinuity during rejected jump";
        } else if (name.equals("timeJumps")) {
            if (sample.landingSource() >= 0) {
                StateVector source = sample.landingSeed();
                if (source == null || !rawHistory.contains(source) || sample.jumpDelta() != (observed == 0 ? 1 : -2)) return "Lost jump source or wrong signed time delta";
                var relative = OrbitalFrame.relative(source, Optional.of(FIXED), motion, start);
                var landing = integrate(relative, snapshot.system().body(FIXED).mu(), sample.jumpDelta());
                var expected = OrbitalFrame.global(landing, Optional.of(FIXED), motion, start);
                landingError = expected.position().distance(p);
                speedError = expected.velocity().distance(v);
                double posBound = 32 * Math.ulp(p.length()) + 1e-8;
                double velBound = 2 * Math.sqrt(3) * Math.ulp((float) v.length()) + 1e-8;
                if (landingError > posBound || speedError > velBound) return "Jump landing position/velocity error " + landingError + "/" + speedError;
                observed++;
            }
            error = landingError;
        } else if (name.equals("laggedClock")) {
            var clocked = new ClockedMotion(motion, sample.start(), sample.rate());
            if (lagOracle == null) {
                lagOracle = new StateVector(p, v);
            }
            error = p.distance(lagOracle.position());
            speedError = v.distance(lagOracle.velocity());
            if (previousOracleVelocity != null) {
                var oracleKick = lagOracle.velocity().sub(previousOracleVelocity, new Vector3d());
                expectedKick = oracleKick.length();
                impulseError = observedKick.distance(oracleKick);
                impulseAllowance = 8 * dt + 2 * Math.sqrt(3) * 12 * Math.ulp((float) Math.max(v.length(), lagOracle.velocity().length()));
            }
            previousOracleVelocity = lagOracle.velocity();
            if (!PLANET.equals(sample.primary())) return "Lag fixture lost moving primary";
            var centre = clocked.position(PLANET, sample.start());
            var frameVelocity = clocked.velocity(PLANET, sample.start());
            var rel = new StateVector(lagOracle.position().sub(centre, new Vector3d()), lagOracle.velocity().sub(frameVelocity, new Vector3d()));
            var independent = integrate(rel, 6400, dt);
            lagOracle = new StateVector(independent.position().add(clocked.position(PLANET, sample.start().plus(dt)), new Vector3d()),
                    independent.velocity().add(clocked.velocity(PLANET, sample.start().plus(dt)), new Vector3d()));
        } else if (name.equals("movingPlanet") || name.equals("daylightFrozen")) {
            boolean frozen = name.equals("daylightFrozen");
            if (frozen && sample.rate() != 0) return "Nonzero frozen clock rate";
            Epoch base = Epoch.ofTicks(sample.day());
            if (!frozen && expectedClockEnd != null) {
                double offset = Math.max(-OrbitalClock.MAX_LAG, Math.min(OrbitalClock.MAX_LEAD, expectedClockEnd.since(base)));
                var expectedStart = base.plus(offset);
                double span = Math.min(dt, OrbitalClock.MAX_LEAD - offset);
                if (Math.abs(sample.start().since(expectedStart)) > 16 * Math.ulp(dt)
                        || Math.abs(sample.rate() - span / dt) > 16 * Math.ulp(1.0)) return "Incorrect bounded clock progress";
                expectedClockEnd = expectedStart.plus(span);
            } else expectedClockEnd = sample.start().plus(sample.rate() * dt);
            if (independentOrbit == null) independentOrbit = new StateVector(p, v);
            error = independentOrbit.position().distance(p);
            speedError = independentOrbit.velocity().distance(v);
            double phase = (frozen ? Epoch.ofTicks(frozenDay) : sample.start()).approximate() / 16;
            double rate = frozen ? 0 : sample.rate();
            var relative = new StateVector(independentOrbit.position().sub(centre(phase), new Vector3d()),
                    independentOrbit.velocity().sub(centreVelocity(phase, rate), new Vector3d()));
            var advanced = integrate(relative, 6400, dt);
            double nextPhase = phase + rate * dt / 16;
            independentOrbit = new StateVector(advanced.position().add(centre(nextPhase), new Vector3d()),
                    advanced.velocity().add(centreVelocity(nextPhase, rate), new Vector3d()));
        } else {
            var arc = PatchedConicPropagator.advance(snapshot.system(), motion, Optional.of(frame), initial, start, start.plus(integrated), 4096);
            if (arc.status() != PatchedConicPropagator.Status.COMPLETE) throw new IllegalStateException("Trial oracle: " + arc.status());
            var expected = OrbitalFrame.global(arc.state(), arc.primary(), motion, start.plus(integrated));
            error = expected.position().distance(p);
            speedError = expected.velocity().distance(v);
            var following = PatchedConicPropagator.advance(snapshot.system(), motion, arc.primary(), arc.state(), start.plus(integrated), start.plus(integrated + dt), 4096);
            referenceError = sample.reference() == null ? Double.NaN : OrbitalFrame.global(following.state(), following.primary(), motion, start.plus(integrated + dt)).position().distance(sample.reference().position());
            if (lastFrame == null && !frame.equals(sample.primary())) return "Wrong initial primary";
            if (lastFrame != null && !lastFrame.equals(sample.primary())) {
                String target = name.equals("planetEntry") ? PLANET : STAR;
                if (++transitions != 1 || !target.equals(sample.primary())) return "Unexpected SOI transition to " + sample.primary();
            }
            lastFrame = sample.primary();
            if (frame.equals(sample.primary())) sawOriginal = true;
            else if (sawOriginal && (name.equals("planetEntry") || name.equals("planetExit"))) {
                if (!sawHandoff) {
                    double separation = p.distance(motion.position(PLANET, sample.start()));
                    double crossing = name.equals("planetEntry") ? 42 : 42 * 1.001;
                    if (Math.abs(separation - crossing) > (v.length() + 8) * dt + 0.02) return "Handoff outside crossing interval";
                    double gravityLimit = 6400 / Math.pow(crossing - (v.length() + 8) * dt, 2) + 0.5;
                    if (dv > (gravityLimit + 8) * dt + 1e-4) return "Discontinuous velocity at SOI handoff";
                }
                sawHandoff = true;
            }
        }
        csv.write(sample.start().approximate() + "," + sample.day() + "," + sample.cycling() + "," + sample.primary() + "," + error + "," + lead + "," + dv + "," + speedError + "," + stalling + "," + sample.rate() + "," + sample.rebased() + "," + referenceError + "," + sample.residual().x() + "," + sample.residual().y() + "," + sample.residual().z() + "," + expectedKick + "," + impulseError + "," + impulseAllowance + ",");
        if (lead < -OrbitalClock.MAX_LAG - 1e-8 || lead > OrbitalClock.MAX_LEAD + 1e-8) return "Out of bounds celestial lead " + lead;
        if (name.equals("daylightFrozen") && (sample.day() != frozenDay || sample.cycling())) return "Celestial clock not frozen";
        if (name.equals("laggedClock")) {
            if (stalling && sample.rate() < 1e-10) heldClock++;
            if (!stalling && heldClock > 0 && sample.rate() > 0.99) resumedClock = true;
            if (error > TRACKING_POSITION_TARGET) return "Lag path error " + error;
            if (stalling && !PLANET.equals(sample.primary())) return "Stalled outside moving primary";
            if (impulseError > impulseAllowance) return "Unexplained velocity change " + impulseError + ", allowed " + impulseAllowance;
            if (last && (requested == 0 || stalledSteps == 0 || heldClock == 0 || !resumedClock)) return "No physics samples during induced stall";
        } else if (name.equals("timeJumps")) {
            if (last && observed != 2) return "Jump landings observed=" + observed + ", final error=" + error;
        } else if (!name.equals("blockedJump") && error > TRACKING_POSITION_TARGET) return name + ": orbital phase error " + error;
        if ((name.equals("planetExit") || name.equals("planetEntry")) && speedError > dt * (8 + 6400 / (30.0 * 30.0) + 0.5)) return "Handoff velocity error " + speedError;
        if (last && (name.equals("planetExit") || name.equals("planetEntry")) && !sawHandoff) return "Missing SOI handoff";
        return null;
    }

    String completionError() {
        if (name.equals("blockedJump") && (observed < 2 || !sawRejection || !sawReseed)) return "Rejection or resumption not observed";
        if (aligned < 2) return "No aligned test interval";
        if (name.equals("timeJumps") && (requested != 2 || observed != 2)) return "Missing signed jump observations";
        if ((name.equals("planetEntry") || name.equals("planetExit")) && (!sawHandoff || transitions != 1)) return "No handoff observed";
        if (name.equals("laggedClock") && (heldClock == 0 || !resumedClock)) return "No clock hold/resume observed";
        return null;
    }

    private static Vector3d centre(double phase) {
        return new Vector3d(4000000 + 128 * Math.cos(phase), 0, 128 * Math.sin(phase));
    }

    private static Vector3d centreVelocity(double phase, double rate) {
        return new Vector3d(-8 * Math.sin(phase) * rate, 0, 8 * Math.cos(phase) * rate);
    }

    private static Vector3d accel(Vector3dc r, double mu) {
        return new Vector3d(r).mul(-mu / Math.pow(r.length(), 3));
    }

    private static StateVector integrate(StateVector state, double mu, double dt) {
        int n = 512;
        double h = dt / n;
        var p = new Vector3d(state.position());
        var v = new Vector3d(state.velocity());
        for (int i = 0; i < n; i++) {
            var a1 = accel(p, mu);
            var v2 = new Vector3d(v).fma(h / 2, a1);
            var a2 = accel(new Vector3d(p).fma(h / 2, v), mu);
            var v3 = new Vector3d(v).fma(h / 2, a2);
            var a3 = accel(new Vector3d(p).fma(h / 2, v2), mu);
            var v4 = new Vector3d(v).fma(h, a3);
            var a4 = accel(new Vector3d(p).fma(h, v3), mu);
            p.fma(h / 6, v).fma(h / 3, v2).fma(h / 3, v3).fma(h / 6, v4);
            v.fma(h / 6, a1).fma(h / 3, a2).fma(h / 3, a3).fma(h / 6, a4);
        }
        return new StateVector(p, v);
    }

    void close() {
        for (var pos : obstacles) level.removeBlock(pos, false);
        if (!level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT) && cycling)
            level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(true, level.getServer());
    }
}
