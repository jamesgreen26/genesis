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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.MinecraftBootstrap;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrbitalTransformProviderTest {
    private static final ResourceLocation STAR = GenesisMod.id("star");
    private static final ResourceLocation PLANET = GenesisMod.id("planet");
    private static final Vector3dc CENTER = new Vector3d(11, -2, 17);
    private final StaticTransformProvider star = new StaticTransformProvider(CENTER, new Vector3d());
    private MappedRegistry<Celestial> registry;

    @BeforeAll
    static void bootstrapMinecraft() {
        MinecraftBootstrap.bootstrap();
    }

    @BeforeEach
    void setUp() {
        registry = new MappedRegistry<>(Celestial.REGISTRY_KEY, Lifecycle.stable());
        register(STAR, 2, star);
    }

    @AfterEach
    void clearMode() {
        OrbitalMode.clearServerMode();
    }

    @Test
    void periodPreservesSignAndFallsBackForZeroParentGravity() {
        OrbitingTransformProvider planet = orbit(STAR, 350, -1423);
        register(PLANET, 0, planet);
        OrbitingTransformProvider moon = orbit(PLANET, 13, 270);
        assertEquals(-1423, planet.effectivePeriod(registry));
        OrbitalMode.setServerMode(registry, true);
        assertEquals(-40 * Math.PI * Math.sqrt(Math.pow(350, 3) / 2000), planet.effectivePeriod(registry), 1e-10);
        assertEquals(270, moon.effectivePeriod(registry));
        assertEquals(Optional.of(PLANET), moon.parent());
    }

    @Test
    void analyticDerivativesFollowNestedEccentricInclinedRetrogradeOrbits() {
        OrbitingTransformProvider planet = orbit(STAR, 350, -1423);
        register(PLANET, 0.03, planet);
        OrbitingTransformProvider moon = orbit(PLANET, 13, 270);
        OrbitalMode.setServerMode(registry, true);
        for (OrbitingTransformProvider body : new OrbitingTransformProvider[]{planet, moon}) {
            double period = Math.abs(body.effectivePeriod(registry));
            for (int i = 0; i < 40; i++) {
                long ticks = (long) (period * i / 40);
                double h = 0.03125;
                double dt = h / 20;
                Vector3dc before = body.getPosition(registry, ticks, 0.5 - h);
                Vector3dc after = body.getPosition(registry, ticks, 0.5 + h);
                Vector3dc center = body.getPosition(registry, ticks, 0.5);
                Vector3dc velocity = new Vector3d(after).sub(before).div(2 * dt);
                Vector3dc acceleration = new Vector3d(after).sub(center).sub(new Vector3d(center).sub(before)).div(dt * dt);
                Vector3dc analyticVelocity = body.getVelocity(registry, ticks, 0.5);
                Vector3dc analyticAcceleration = body.getAcceleration(registry, ticks, 0.5);
                assertEquals(0, analyticVelocity.distance(velocity), 2e-5);
                assertEquals(0, analyticAcceleration.distance(acceleration), 2e-5);
                assertTrue(analyticVelocity.length() <= body.speedBound(registry).orElseThrow());
                assertTrue(analyticAcceleration.length() <= body.accelerationBound(registry).orElseThrow());

                Vector3d marker = body.getRotation(registry, new Time(ticks, 0.5f)).transform(new Vector3d(1, 0, 0));
                Vector3d expected = body.getAngularVelocity(registry, new Time(ticks, 0.5f)).cross(marker, new Vector3d());
                Vector3d markerAfter = body.getRotation(registry, new Time(ticks, (float) (0.5 + h))).transform(new Vector3d(1, 0, 0));
                Vector3d markerBefore = body.getRotation(registry, new Time(ticks, (float) (0.5 - h))).transform(new Vector3d(1, 0, 0));
                assertEquals(0, markerAfter.sub(markerBefore).div(2 * dt).distance(expected), 1e-7);
            }
        }
    }

    @Test
    void analyticLocalBoundsAreAttainedAtPeriapsis() {
        OrbitingTransformProvider body = new OrbitingTransformProvider(STAR, 350, -1423, 0.8, 49, 17, -13, 0,
                OrbitingTransformProvider.Rotation.TIDALLY_LOCKED);
        double rate = 40 * Math.PI / 1423;
        assertEquals(350 * rate * 3, body.speedBound(registry).orElseThrow(), 1e-12);
        assertEquals(350 * rate * rate * 25, body.accelerationBound(registry).orElseThrow(), 1e-12);
        assertEquals(body.speedBound(registry).orElseThrow(), body.getVelocity(registry, 0, 0).length(), 1e-12);
        assertEquals(body.accelerationBound(registry).orElseThrow(), body.getAcceleration(registry, 0, 0).length(), 1e-12);
        assertEquals(0, star.getAngularVelocity(registry, new Time(2, 0)).length());
    }

    @Test
    void nearParabolicDisplacementStaysWithinCertifiedSpeed() {
        double period = 1423;
        OrbitingTransformProvider body = new OrbitingTransformProvider(STAR, 350, period, Math.nextDown(1.0), 0, 0, 0, 0,
                OrbitingTransformProvider.Rotation.TIDALLY_LOCKED);
        for (double mean : new double[]{1e-25, 1e-28, -1e-25}) {
            double ticks = mean * period / (2 * Math.PI);
            Vector3dc periapsis = body.localPosition(0, 0, period);
            Vector3dc nearby = body.localPosition(0, ticks, period);
            assertTrue(nearby.distance(periapsis) <= body.localSpeedBound(period) * Math.abs(ticks) / 20);
            assertTrue(Math.signum(nearby.z()) == Math.signum(mean));
        }
    }

    @Test
    void nearParabolicStartAngleIsTrueAnomaly() {
        OrbitingTransformProvider body = new OrbitingTransformProvider(STAR, 350, 1423, Math.nextDown(1.0), 0, 0, 0, 1,
                OrbitingTransformProvider.Rotation.TIDALLY_LOCKED);
        Vector3dc start = body.localPosition(0, 0, body.period());
        assertEquals(Math.toRadians(1), Math.atan2(start.z(), start.x()), 1e-14);
    }

    @Test
    void boundsRoundOutwardEvenNearParabolicPeriapsis() {
        for (double e : new double[]{1 - 1e-9, Math.nextDown(1.0)}) {
            OrbitingTransformProvider body = new OrbitingTransformProvider(STAR, 350, -1423, e, 49, 17, -13, 0,
                    OrbitingTransformProvider.Rotation.TIDALLY_LOCKED);
            assertTrue(body.getVelocity(registry, 0, 0).length() <= body.localSpeedBound(-1423));
            assertTrue(body.getAcceleration(registry, 0, 0).length() <= body.localAccelerationBound(-1423));
        }
    }

    @Test
    void legacyTimeAndPreciseEvaluationKeepSeparatePhasePaths() {
        double period = -1024.5;
        OrbitingTransformProvider body = new OrbitingTransformProvider(STAR, 350, period, 0, 0, 0, 0, 0,
                new OrbitingTransformProvider.Rotation(Optional.of(321.5), 0, 0));
        for (long ticks : new long[]{Long.MAX_VALUE - 10, Long.MIN_VALUE + 10}) {
            Time time = new Time(ticks, 0.75f);
            double legacyPhase = 2 * Math.PI * (time.simple() % period) / period;
            double eccentricAnomaly = Math.IEEEremainder(legacyPhase, 2 * Math.PI);
            Vector3dc expected = new Vector3d(350 * Math.cos(eccentricAnomaly), 0, 350 * Math.sin(eccentricAnomaly)).add(CENTER);
            assertEquals(expected, body.getPosition(registry, time));
            double angle = Math.PI / 2 - legacyPhase + 2 * Math.PI * (time.simple() % 321.5) / 321.5;
            Quaterniond expectedRotation = new Quaterniond().rotateY(-0.0).rotateX(-0.0).rotateX(-0.0).rotateY(angle);
            assertEquals(expectedRotation, body.getRotation(registry, time));
            long wrapped = Math.floorMod(ticks, 2049);
            double partial = 0.75 + 1e-9;
            assertEquals(0, body.getPosition(registry, ticks, partial).distance(body.getPosition(registry, wrapped, partial)), 2e-12);
            assertTrue(body.getPosition(registry, ticks, partial).distance(body.getPosition(registry, ticks, 0.75)) > 1e-10);
        }
    }

    @Test
    void fractionalTickIsReducedBeforeDividingByAShortPeriod() {
        double period = 3 * Math.scalb(1.0, -60);
        var body = new OrbitingTransformProvider(STAR, 350, period, 0, 0, 0, 0, 0,
                OrbitingTransformProvider.Rotation.TIDALLY_LOCKED);
        assertEquals(0, body.getPosition(registry, 0, 0.5).distance(body.getPosition(registry, 0, 2 * Math.scalb(1.0, -60))), 2e-12);
    }

    @Test
    void customProviderDefaultsDifferentiateGlobalTranslationAndSpin() {
        Celestial.TransformProvider custom = new Celestial.TransformProvider() {
            @Override
            public Vector3dc getPosition(Registry<Celestial> registry, Time time) {
                double t = time.simple() / 20;
                return new Vector3d(t * t, -3 * t, 8);
            }

            @Override
            public Quaterniondc getRotation(Registry<Celestial> registry, Time time) {
                return new Quaterniond().rotateZ(time.simple() * 0.04).rotateX(0.8);
            }

            @Override
            public ResourceLocation getType() {
                return GenesisMod.id("custom");
            }
        };
        Time time = new Time(88, 0.25f);
        assertEquals(0, custom.getVelocity(registry, time).distance(2 * time.simple() / 20, -3, 0), 1e-11);
        assertEquals(0, custom.getAcceleration(registry, time).distance(2, 0, 0), 1e-11);
        assertEquals(0, custom.getAngularVelocity(registry, time).distance(0, 0, 0.8), 1e-13);
        assertTrue(custom.parent().isEmpty());
        assertTrue(custom.speedBound(registry).isEmpty());
        assertTrue(custom.accelerationBound(registry).isEmpty());
    }

    private void register(ResourceLocation id, double gravity, Celestial.TransformProvider provider) {
        registry.register(ResourceKey.create(Celestial.REGISTRY_KEY, id), new Celestial(false, false, 20, 0, 1, gravity, provider), Lifecycle.stable());
    }

    private static OrbitingTransformProvider orbit(ResourceLocation parent, double distance, double period) {
        return new OrbitingTransformProvider(parent, distance, period, 0.55, 49, 17, -13, 28,
                new OrbitingTransformProvider.Rotation(Optional.of(-1891.0), 12, 39));
    }
}
