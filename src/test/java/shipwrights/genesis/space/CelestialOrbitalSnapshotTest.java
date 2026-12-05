package shipwrights.genesis.space;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.MinecraftBootstrap;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.OrbitJump;
import shipwrights.genesis.space.orbit.NavigationView;
import shipwrights.genesis.space.orbit.PatchedConicPropagator;
import shipwrights.genesis.space.orbit.StateVector;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CelestialOrbitalSnapshotTest {
    private static final ResourceLocation STAR = GenesisMod.id("star");
    private static final ResourceLocation PLANET = GenesisMod.id("planet");
    private static final ResourceLocation MOON = GenesisMod.id("moon");
    private static final ResourceLocation OTHER = GenesisMod.id("other");
    private static final Epoch ZERO = Epoch.at(0);
    private MappedRegistry<Celestial> registry;

    @BeforeAll
    static void bootstrapMinecraft() {
        MinecraftBootstrap.bootstrap();
    }

    @BeforeEach
    void setUp() {
        registry = new MappedRegistry<>(Celestial.REGISTRY_KEY, Lifecycle.stable());
    }

    @Test
    void circularMotionResolvesPartialTicksAcrossTheLongClock() {
        fixed(STAR);
        register(PLANET, new OrbitingTransformProvider(STAR, 2048, 16, 0, 0, 0, 0, 0,
                OrbitingTransformProvider.Rotation.TIDALLY_LOCKED));
        var snapshot = build(500);
        for (long tick : new long[]{-2_000_000_000_000L, 2_000_000_000_000L, Long.MIN_VALUE, Long.MAX_VALUE}) {
            for (double partial : new double[]{0, 2e-7, 0.75}) {
                Epoch time = Epoch.ofTicks(tick).plus(partial / 20);
                double angle = 2 * Math.PI * ((tick % 16) + partial) / 16;
                double rate = 40 * Math.PI / 16;
                Vector3d position = new Vector3d(Math.cos(angle), 0, Math.sin(angle)).mul(2048);
                Vector3d velocity = new Vector3d(-Math.sin(angle), 0, Math.cos(angle)).mul(2048 * rate);
                assertEquals(0, snapshot.position(PLANET.toString(), time).distance(position), 2e-9);
                assertEquals(0, snapshot.velocity(PLANET.toString(), time).distance(velocity), 2e-8);
            }
        }
    }

    @Test
    void customPhysicsMotionNeverReentersProviderAfterPublication() {
        boolean[] published = {false};
        register(STAR, new Drifting(Optional.empty(), OptionalDouble.of(20), OptionalDouble.of(0)) {
            @Override
            public Vector3d getPosition(Registry<Celestial> registry, Time t) {
                assertFalse(published[0]);
                return new Vector3d(super.getPosition(registry, t));
            }
            @Override
            public Vector3d getVelocity(Registry<Celestial> registry, Time t) {
                assertFalse(published[0]);
                return new Vector3d(super.getVelocity(registry, t));
            }
        });
        var snapshot = build(20);
        var ephemeris = snapshot.physicsMotion(Epoch.at(4), true);
        var frozen = snapshot.physicsMotion(Epoch.at(4), false);
        published[0] = true;
        for (double t : new double[]{3.9, 3.98, 4, 4.025, 4.05}) {
            assertEquals(8 * t, ephemeris.position(STAR.toString(), t).x(), 1e-6);
            assertEquals(8, ephemeris.velocity(STAR.toString(), t).x(), 1e-5);
            assertTrue(ephemeris.relativeSpeedBound(STAR.toString(), Optional.empty(), Epoch.at(3.9), Epoch.at(4.05)) >= 8);
            assertEquals(32, frozen.position(STAR.toString(), t).x(), 1e-6);
            assertEquals(0, frozen.velocity(STAR.toString(), t).length());
        }
    }

    @Test
    void failedCustomPublicationPrunesOnlyItsSubtreeAndRetriesAtSameFrozenEpoch() {
        boolean[] fail = {false};
        fixed(STAR);
        register(OTHER, new Drifting(Optional.empty(), OptionalDouble.of(20), OptionalDouble.of(0)) {
            @Override public Vector3dc getPosition(Registry<Celestial> r, Time t) {
                if (fail[0]) throw new IllegalStateException("transient provider");
                return super.getPosition(r, t);
            }
        });
        register(MOON, orbit(OTHER, 50, 500, 0, 0));
        var model = build(20);
        for (boolean cycling : new boolean[]{false, true}) {
            fail[0] = true;
            var failed = model.physicsMotion(ZERO, cycling);
            assertNotNull(failed.system().body(STAR.toString()));
            assertNull(failed.system().body(OTHER.toString()));
            assertNull(failed.system().body(MOON.toString()));
            fail[0] = false;
            assertNotNull(model.physicsMotion(ZERO, cycling).system().body(MOON.toString()));
        }
    }

    @Test
    void distantCustomMotionIsNotQueriedMidArcButMissingPublicationRejectsTheJump() {
        boolean[] fail = {false};
        fixed(STAR);
        register(OTHER, new Drifting(Optional.empty(), OptionalDouble.of(1), OptionalDouble.of(0)) {
            @Override public Vector3dc getPosition(Registry<Celestial> registry, Time t) {
                if (fail[0] && t.simple() < 17) throw new IllegalStateException("Unavailable mid-arc");
                return new Vector3d(1000000, 0, 0);
            }
            @Override public Vector3dc getVelocity(Registry<Celestial> registry, Time t) { return new Vector3d(); }
        });
        var model = build(20);
        fail[0] = true;
        Epoch end = Epoch.at(1);
        var frame = Optional.of(STAR.toString());
        var ship = new StateVector(new Vector3d(100, 0, 0), new Vector3d(0, 0, 2));
        var destinations = model.reachableDuringJump(model.physicsMotion(end, true), ship, frame, ZERO, end, end);
        assertNull(destinations.body(OTHER.toString()));
        assertDoesNotThrow(() -> OrbitJump.landing(destinations, model, frame, ship, ZERO, end));
        assertThrows(ArithmeticException.class, () -> model.reachableDuringJump(model.physicsMotion(ZERO, false), ship, frame, ZERO, end, ZERO));
    }

    @Test
    void discreditedRemoteProviderCannotBePrunedFromAJump() {
        fixed(STAR);
        register(OTHER, new Drifting(Optional.empty(), OptionalDouble.of(1), OptionalDouble.of(0)) {
            @Override public Vector3dc getPosition(Registry<Celestial> registry, Time time) { return new Vector3d(1e6, 0, 0); }
            @Override public Vector3dc getVelocity(Registry<Celestial> registry, Time time) { return new Vector3d(time.ticks() == 10 ? 8 : 0, 0, 0); }
        });
        var model = build(1);
        assertEquals(Double.POSITIVE_INFINITY, model.relativeSpeedBound(OTHER.toString(), Optional.empty(), ZERO, Epoch.at(1)));
        var captured = model.physicsMotion(Epoch.at(2), true);
        var system = model.reachableDuringJump(captured, new StateVector(new Vector3d(100, 0, 0), new Vector3d()),
                Optional.of(STAR.toString()), ZERO, Epoch.at(2), Epoch.at(2));
        assertNotNull(system.body(OTHER.toString()));
    }

    @Test
    void capturesStaticCoordinatesAndReturnsFreshVectors() {
        Vector3d shared = new Vector3d(3, 4, 5);
        register(STAR, new StaticTransformProvider(shared, new Vector3d()));
        var snapshot = build(500);
        shared.zero();
        ((Vector3d) snapshot.position(STAR.toString(), ZERO)).zero();
        assertEquals(new Vector3d(3, 4, 5), snapshot.position(STAR.toString(), ZERO));
    }

    @Test
    void overlappingStationaryRootsRejectGravityForBoth() {
        fixed(STAR);
        register(OTHER, new StaticTransformProvider(new Vector3d(1900, 0, 0), new Vector3d()));
        var snapshot = build(500);
        assertTrue(snapshot.stationaryRootAt(new Vector3d()).isEmpty());
        assertTrue(snapshot.stationaryRootAt(new Vector3d(1900, 0, 0)).isEmpty());
        assertTrue(snapshot.warnings().stream().anyMatch(s -> s.contains("stationary ship gravity disabled")));
    }

    @Test
    void stationaryGravityStopsAtTheRootBoundary() {
        fixed(STAR);
        register(PLANET, orbit(STAR, 430, 1680, 0, 0));
        var snapshot = build(500);
        assertEquals(STAR.toString(), snapshot.stationaryRootAt(new Vector3d(1000, 0, 0)).orElseThrow().id());
        assertTrue(snapshot.stationaryRootAt(new Vector3d(Math.nextUp(1000.0), 0, 0)).isEmpty());
    }

    @Test
    void relativeBoundsCancelSharedAncestorsAndCoverDenseSamples() {
        fixed(STAR);
        var planet = orbit(STAR, 430, 1680, 0.73, 67);
        var moon = orbit(PLANET, 95, -480, 0.62, -24);
        var other = orbit(PLANET, 290, 910, 0.25, 110);
        register(PLANET, planet);
        register(MOON, moon);
        register(OTHER, other);
        var snapshot = build(500);
        for (ResourceLocation frame : new ResourceLocation[]{null, STAR, PLANET, MOON, OTHER}) {
            Optional<String> primary = Optional.ofNullable(frame).map(ResourceLocation::toString);
            Epoch start = Epoch.at(-60), end = Epoch.at(60);
            double speed = snapshot.relativeSpeedBound(MOON.toString(), primary, start, end);
            double acceleration = snapshot.relativeAccelerationBound(MOON.toString(), primary, start, end);
            double expectedV = moon.localSpeedBound(moon.period()), expectedA = moon.localAccelerationBound(moon.period());
            if (frame == null || frame.equals(STAR)) {
                expectedV += planet.localSpeedBound(planet.period());
                expectedA += planet.localAccelerationBound(planet.period());
            } else if (frame.equals(OTHER)) {
                expectedV += other.localSpeedBound(other.period());
                expectedA += other.localAccelerationBound(other.period());
            } else if (frame.equals(MOON)) {
                expectedV = expectedA = 0;
            }
            assertEquals(expectedV, speed, 1e-10);
            assertEquals(expectedA, acceleration, 1e-10);
            for (int tick = -1200; tick <= 1200; tick++) {
                var epoch = Epoch.ofTicks(tick);
                Vector3d v = new Vector3d(snapshot.velocity(MOON.toString(), epoch));
                Vector3d a = new Vector3d(moon.getAcceleration(registry, tick, 0));
                if (frame != null) {
                    v.sub(snapshot.velocity(frame.toString(), epoch));
                    a.sub(registry.get(frame).transformProvider().getAcceleration(registry, tick, 0));
                }
                assertTrue(v.length() <= speed);
                assertTrue(a.length() <= acceleration);
            }
        }
    }

    @Test
    void customBoundsAreInertialDespiteDeclaredHierarchy() {
        fixed(STAR);
        var planet = orbit(STAR, 200, 400, 0.5, 30);
        register(PLANET, planet);
        register(OTHER, new Drifting(Optional.of(PLANET), OptionalDouble.of(9), OptionalDouble.of(2)));
        var moon = orbit(OTHER, 10, 80, 0, 0);
        register(MOON, moon);
        var snapshot = build(5);
        assertEquals(new Vector3d(8, 0, 0), snapshot.position(OTHER.toString(), Epoch.at(1)));
        assertEquals(9, speed(snapshot, OTHER, null));
        assertEquals(9 + planet.localSpeedBound(400), speed(snapshot, OTHER, PLANET), 1e-10);
        assertEquals(moon.localSpeedBound(80), speed(snapshot, MOON, OTHER), 1e-10);
        assertEquals(moon.localSpeedBound(80) + 9, speed(snapshot, MOON, STAR), 1e-10);
        assertEquals(2, snapshot.relativeAccelerationBound(OTHER.toString(), Optional.empty(), ZERO, Epoch.at(1)));
    }

    @Test
    void fallbackUsesTheAssumedCeilingRatherThanMeasuredSpeed() {
        register(OTHER, new Drifting(Optional.empty(), OptionalDouble.empty(), OptionalDouble.empty()));
        var snapshot = build(300);
        assertEquals(300, speed(snapshot, OTHER, null));
        assertEquals(Double.POSITIVE_INFINITY, snapshot.relativeAccelerationBound(OTHER.toString(), Optional.empty(), ZERO, Epoch.at(1)));
        assertTrue(snapshot.warnings().stream().anyMatch(w -> w.contains(OTHER.toString()) && w.contains("sampled")));
        var underBounded = build(4);
        assertEquals(Double.POSITIVE_INFINITY, speed(underBounded, OTHER, null));
        assertTrue(underBounded.warnings().stream().anyMatch(w -> w.contains("violates")));
    }

    @Test
    void observationsOutsideTheLoadSamplesInvalidateTheCertificate() {
        register(OTHER, new Drifting(Optional.empty(), OptionalDouble.empty(), OptionalDouble.empty()) {
            @Override
            public Vector3dc getVelocity(Registry<Celestial> registry, Time time) {
                return new Vector3d(time.ticks() == 200 ? 50 : 8, 0, 0);
            }
        });
        for (boolean direct : new boolean[]{true, false}) {
            var snapshot = build(9);
            assertEquals(9, speed(snapshot, OTHER, null));
            if (direct) snapshot.velocity(OTHER.toString(), Epoch.at(10));
            else assertEquals(Double.POSITIVE_INFINITY, snapshot.relativeSpeedBound(OTHER.toString(), Optional.empty(), Epoch.at(9), Epoch.at(11)));
            assertEquals(Double.POSITIVE_INFINITY, speed(snapshot, OTHER, null));
        }
    }

    @Test
    void invalidAndCyclicBranchesDoNotAffectIndependentMotion() {
        fixed(STAR);
        register(OTHER, orbit(GenesisMod.id("missing"), 100, 1000, 0, 0));
        register(PLANET, orbit(MOON, 100, 1000, 0, 0));
        register(MOON, new Drifting(Optional.of(PLANET), OptionalDouble.of(10), OptionalDouble.of(0)));
        ResourceLocation invalid = GenesisMod.id("invalid"), descendant = GenesisMod.id("descendant");
        register(invalid, new StaticTransformProvider(new Vector3d(Double.NaN), new Vector3d()));
        register(descendant, orbit(invalid, 100, 1000, 0, 0));
        var snapshot = build(500);
        assertUnrelatedFlightCompletes(snapshot);
        assertEquals(new Vector3d(), snapshot.position(STAR.toString(), ZERO));
        for (var id : new ResourceLocation[]{OTHER, PLANET, MOON, invalid, descendant}) {
            assertNull(snapshot.system().body(id.toString()));
            assertTrue(snapshot.warnings().stream().anyMatch(w -> w.contains(id.toString())));
            assertFalse(snapshot.position(id.toString(), ZERO).isFinite());
            assertEquals(Double.POSITIVE_INFINITY, speed(snapshot, id, STAR));
        }
    }

    @Test
    void throwingCustomHooksDisableOnlyTheirBranches() {
        fixed(STAR);
        for (String hook : new String[]{"parent", "speed", "acceleration"}) {
            register(GenesisMod.id(hook), new Drifting(Optional.empty(), OptionalDouble.of(10), OptionalDouble.of(0)) {
                public Optional<ResourceLocation> parent() {
                    if (hook.equals("parent")) throw new IllegalStateException("bad parent");
                    return super.parent();
                }
                public OptionalDouble speedBound(Registry<Celestial> registry) {
                    if (hook.equals("speed")) throw new IllegalStateException("bad speed");
                    return super.speedBound(registry);
                }
                public OptionalDouble accelerationBound(Registry<Celestial> registry) {
                    if (hook.equals("acceleration")) throw new IllegalStateException("bad acceleration");
                    return super.accelerationBound(registry);
                }
            });
        }
        var snapshot = build(10);
        assertUnrelatedFlightCompletes(snapshot);
        for (String hook : new String[]{"parent", "speed", "acceleration"}) {
            String id = GenesisMod.id(hook).toString();
            assertNull(snapshot.system().body(id));
            assertTrue(snapshot.warnings().stream().anyMatch(w -> w.contains(id) && w.contains("bad " + hook)));
        }
    }

    @Test
    void onlyExplicitPositiveSpheresEnableAParentlessCustomRoot() {
        for (Optional<Double> soi : List.of(Optional.of(1000.0), Optional.of(Double.POSITIVE_INFINITY), Optional.<Double>empty())) {
            setUp();
            var drift = new Drifting(Optional.empty(), OptionalDouble.of(10), OptionalDouble.of(0));
            registry.register(ResourceKey.create(Celestial.REGISTRY_KEY, OTHER), new Celestial(false, false, 10, 0, 1, 1, soi, drift), Lifecycle.stable());
            var snapshot = build(500);
            assertEquals(soi.map(radius -> OTHER.toString()), snapshot.system().primaryAt(new Vector3d(20, 0, 0), ZERO, snapshot, Optional.empty()));
        }
    }

    private static void assertUnrelatedFlightCompletes(CelestialOrbitalSnapshot snapshot) {
        var initial = new StateVector(new Vector3d(120, 0, 0), new Vector3d(0, 0, 2));
        var result = PatchedConicPropagator.advance(snapshot.system(), snapshot, Optional.of(STAR.toString()), initial, 0, 1, 100);
        assertEquals(PatchedConicPropagator.Status.COMPLETE, result.status(), result::diagnostic);
    }

    @Test
    void systemViewMapsTheMoonAfterAddingItsParentPosition() {
        fixed(STAR);
        register(PLANET, orbit(STAR, 120000, 4600000, 0, 0));
        register(MOON, orbit(PLANET, 6000, 184329, 0, 0));
        var model=build(500);
        var view=new NavigationView(NavigationView.Zoom.SYSTEM, Optional.of(STAR.toString()),
                new StateVector(new Vector3d(),new Vector3d()), 262144,1.5);
        for(int ticks=0;ticks<4600000;ticks+=31337) {
            var t=Epoch.ofTicks(ticks);
            var planet=model.position(PLANET.toString(),t);
            var moon=model.position(MOON.toString(),t);
            assertEquals(6000,planet.distance(moon),1e-7);
            var a=view.position(planet,model,t); var b=view.position(moon,model,t);
            assertTrue(a.dot(b)>0 && a.distance(b)<.06*a.length());
        }
    }

    private CelestialOrbitalSnapshot build(double fallback) {
        return CelestialOrbitalSnapshot.build(registry, Set.of(), false, fallback);
    }

    private static double speed(CelestialOrbitalSnapshot snapshot, ResourceLocation id, ResourceLocation frame) {
        return snapshot.relativeSpeedBound(id.toString(), Optional.ofNullable(frame).map(ResourceLocation::toString), ZERO, Epoch.at(1));
    }

    private void register(ResourceLocation id, Celestial.TransformProvider provider) {
        var body = new Celestial(false, false, 10, 0, 1, 1, Optional.of(1000.0), provider);
        registry.register(ResourceKey.create(Celestial.REGISTRY_KEY, id), body, Lifecycle.stable());
    }

    private void fixed(ResourceLocation id) {
        register(id, new StaticTransformProvider(new Vector3d(), new Vector3d()));
    }

    private static OrbitingTransformProvider orbit(ResourceLocation parent, double axis, double period, double eccentricity, double inclination) {
        return new OrbitingTransformProvider(parent, axis, period, eccentricity, inclination, 35, 70, 0,
                OrbitingTransformProvider.Rotation.TIDALLY_LOCKED);
    }

    private static class Drifting implements Celestial.TransformProvider {
        private final Optional<ResourceLocation> parent;
        private final OptionalDouble speed;
        private final OptionalDouble acceleration;

        Drifting(Optional<ResourceLocation> parent, OptionalDouble speed, OptionalDouble acceleration) {
            this.parent = parent;
            this.speed = speed;
            this.acceleration = acceleration;
        }

        public Vector3dc getPosition(Registry<Celestial> registry, Time time) { return new Vector3d(time.simple() * 0.4, 0, 0); }
        public Vector3dc getVelocity(Registry<Celestial> registry, Time time) { return new Vector3d(8, 0, 0); }
        public Quaterniondc getRotation(Registry<Celestial> registry, Time time) { return new Quaterniond(); }
        public Optional<ResourceLocation> parent() { return parent; }
        public OptionalDouble speedBound(Registry<Celestial> registry) { return speed; }
        public OptionalDouble accelerationBound(Registry<Celestial> registry) { return acceleration; }
        public ResourceLocation getType() { return GenesisMod.id("test_drift"); }
    }
}
