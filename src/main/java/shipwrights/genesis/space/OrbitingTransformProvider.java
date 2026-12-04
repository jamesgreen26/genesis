package shipwrights.genesis.space;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.util.MoreCodecs;
import shipwrights.genesis.util.schema.Schema;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Places a celestial on an elliptical orbit around its parent, described by classical orbital elements.
 * <p>
 * An uninclined orbit lies in the XZ plane and, for a positive period, moves from +X towards +Z.
 * All angles are in degrees, distances in blocks and times in ticks.
 *
 * @param parentId             celestial to orbit
 * @param distance             semi-major axis; the radius for circular orbits
 * @param period               ticks per orbit, negative for retrograde
 * @param eccentricity         0 for a circle, approaching 1 for increasingly stretched ellipses
 * @param inclination          tilt of the orbital plane
 * @param inclinationDirection direction, around Y from +X, of the line the orbital plane tilts about
 *                             (longitude of the ascending node)
 * @param periapsisAngle       angle within the orbital plane from the ascending node to the closest approach
 * @param startAngle           angle past periapsis at tick 0 (true anomaly)
 * @param rotation             spin of the celestial
 */
public record OrbitingTransformProvider(
        ResourceLocation parentId,
        double distance,
        double period,
        double eccentricity,
        double inclination,
        double inclinationDirection,
        double periapsisAngle,
        double startAngle,
        Rotation rotation
) implements Celestial.TransformProvider {

    static ResourceLocation TYPE = GenesisMod.id("orbiting");

    /// What a new orbit starts out around
    private static final ResourceLocation DEFAULT_PARENT = GenesisMod.id("sun");

    /// What a new orbit's period and day length start as, in ticks: a Minecraft day, rather than an instant
    private static final double ONE_DAY = 24000;

    private static final int MAX_ITERATIONS = 32;
    private static final double TOLERANCE = 1e-12;
    private static final double BOUND_ROUNDOFF = 1 + 32 * Math.ulp(1.0);

    /**
     * @param dayLength  ticks between the parent returning to the same place in the sky. Positive spins it east, as
     *                   {@link VantagePoint} has it, so the parent rises in the east; negative the other way. Empty when
     *                   tidally locked
     * @param axialTilt  tilt of the spin axis away from the orbit normal, about the ascending node
     * @param startAngle spin at tick 0, measured from the -Z face pointing at the parent
     */
    public record Rotation(Optional<Double> dayLength, double axialTilt, double startAngle) {
        public static final Rotation TIDALLY_LOCKED = new Rotation(Optional.empty(), 0.0, 0.0);

        private static final String TIDALLY_LOCKED_NAME = "tidally_locked";

        private static final Schema.NumberSchema DAY_LENGTH_SCHEMA =
                new Schema.NumberSchema(Schema.NumberKind.DOUBLE, Schema.Range.nonZero(), BigDecimal.valueOf(ONE_DAY));

        // Declared as a whole: probing the either would stop at the number, which declares itself, and never see the word
        private static final Codec<Optional<Double>> DAY_LENGTH_CODEC = MoreCodecs.declaring(
                Codec.either(MoreCodecs.ranged(Codec.DOUBLE, DAY_LENGTH_SCHEMA, BigDecimal::doubleValue),
                                MoreCodecs.oneOf(TIDALLY_LOCKED_NAME))
                        .xmap(
                                either -> either.map(Optional::of, name -> Optional.empty()),
                                dayLength -> dayLength.<Either<Double, String>>map(Either::left)
                                        .orElseGet(() -> Either.right(TIDALLY_LOCKED_NAME))),
                new Schema.UnionSchema(List.of(DAY_LENGTH_SCHEMA, new Schema.ChoiceSchema(List.of(TIDALLY_LOCKED_NAME)))),
                Optional.empty());

        public static final Codec<Rotation> CODEC = RecordCodecBuilder.create(instance ->
                instance.group(
                        DAY_LENGTH_CODEC.fieldOf("dayLength").forGetter(Rotation::dayLength),
                        MoreCodecs.strictOptionalField(Codec.DOUBLE, "axialTilt", 0.0).forGetter(Rotation::axialTilt),
                        MoreCodecs.strictOptionalField(Codec.DOUBLE, "startAngle", 0.0).forGetter(Rotation::startAngle)
                ).apply(instance, Rotation::new)
        );
    }

    @Override
    public Vector3dc getPosition(Registry<Celestial> celestials, Time time) {
        if (OrbitalMode.enabled(celestials)) return getPosition(celestials, time.ticks(), time.partialTick());
        Vector3dc parentPosition = getParent(celestials).transformProvider().getPosition(celestials, time);
        // Wrap before dividing so precision holds for large game times
        double mean = getStartMeanAnomaly() + 2.0 * Math.PI * (time.simple() % period) / period;
        double anomaly = solveKepler(mean, eccentricity);
        return rotateInOrbit(new Vector3d(distance * (Math.cos(anomaly) - eccentricity), 0,
                distance * Math.sqrt(1.0 - eccentricity * eccentricity) * Math.sin(anomaly)))
                .add(parentPosition);
    }

    @Override
    public Vector3dc getPosition(Registry<Celestial> celestials, long ticks, double partialTick) {
        return localPosition(ticks, partialTick, effectivePeriod(celestials))
                .add(getParent(celestials).transformProvider().getPosition(celestials, ticks, partialTick));
    }

    Vector3d localPosition(long ticks, double partialTick, double periodTicks) {
        double anomaly = eccentricAnomaly(ticks, partialTick, periodTicks);
        return rotateInOrbit(orbitalPosition(anomaly));
    }

    private double eccentricAnomaly(long ticks, double partialTick, double periodTicks) {
        double mean = preciseStartMeanAnomaly() + phase(ticks, partialTick, periodTicks);
        double signed = Math.IEEEremainder(mean, 2 * Math.PI);
        if (signed == 0 || eccentricity == 0) return signed;
        double target = Math.abs(signed);
        double low = 0;
        double high = Math.min(Math.PI, Math.nextUp(target / (1 - eccentricity)));
        double anomaly = eccentricity < 0.8 ? target : Math.min(high, Math.cbrt(6 * target / eccentricity));
        for (int i = 0; i < 96; i++) {
            double residual = meanAnomaly(anomaly) - target;
            double step = residual / radiusRatio(anomaly);
            if (Math.abs(step) <= Math.ulp(anomaly)) return Math.copySign(anomaly, signed);
            if (residual < 0) low = anomaly;
            else high = anomaly;
            if (Math.nextUp(low) >= high) return Math.copySign(anomaly, signed);
            double next = anomaly - step;
            anomaly = next > low && next < high ? next : low + (high - low) * 0.5;
        }
        throw new ArithmeticException("Kepler solution did not converge");
    }

    private Vector3d orbitalPosition(double anomaly) {
        return new Vector3d(distance * ((1 - eccentricity) - oneMinusCos(anomaly)), 0,
                distance * minorAxisRatio() * Math.sin(anomaly));
    }

    private double minorAxisRatio() {
        return Math.sqrt((1 - eccentricity) * (1 + eccentricity));
    }

    private static double oneMinusCos(double anomaly) {
        double halfSine = Math.sin(0.5 * anomaly);
        return 2 * halfSine * halfSine;
    }

    private double radiusRatio(double anomaly) {
        return (1 - eccentricity) + eccentricity * oneMinusCos(anomaly);
    }

    private Vector3d rotateInOrbit(Vector3d vector) {
        return getOrbitalPlane().rotateY(-Math.toRadians(periapsisAngle)).transform(vector);
    }

    @Override
    public Vector3dc getVelocity(Registry<Celestial> celestials, Time time) {
        return getVelocity(celestials, time.ticks(), time.partialTick());
    }

    @Override
    public Vector3dc getVelocity(Registry<Celestial> celestials, long ticks, double partialTick) {
        return localVelocity(ticks, partialTick, effectivePeriod(celestials))
                .add(getParent(celestials).transformProvider().getVelocity(celestials, ticks, partialTick));
    }

    Vector3d localVelocity(long ticks, double partialTick, double periodTicks) {
        double anomaly = eccentricAnomaly(ticks, partialTick, periodTicks);
        double rate = (40 * Math.PI / periodTicks) / radiusRatio(anomaly);
        return rotateInOrbit(new Vector3d(-distance * Math.sin(anomaly), 0,
                distance * minorAxisRatio() * Math.cos(anomaly)).mul(rate));
    }

    @Override
    public Vector3dc getAcceleration(Registry<Celestial> celestials, Time time) {
        return getAcceleration(celestials, time.ticks(), time.partialTick());
    }

    @Override
    public Vector3dc getAcceleration(Registry<Celestial> celestials, long ticks, double partialTick) {
        double periodTicks = effectivePeriod(celestials);
        double anomaly = eccentricAnomaly(ticks, partialTick, periodTicks);
        double radiusRatio = radiusRatio(anomaly);
        double rate = 40 * Math.PI / periodTicks / radiusRatio;
        return rotateInOrbit(orbitalPosition(anomaly).div(radiusRatio).mul(-rate).mul(rate))
                .add(getParent(celestials).transformProvider().getAcceleration(celestials, ticks, partialTick));
    }

    @Override
    public Quaterniondc getRotation(Registry<Celestial> celestials, Time time) {
        boolean enabled = OrbitalMode.enabled(celestials);
        double orbitalPhase = enabled ? phase(time.ticks(), time.partialTick(), effectivePeriod(celestials, true))
                : 2.0 * Math.PI * (time.simple() % period) / period;
        double mean = (enabled ? preciseStartMeanAnomaly() : getStartMeanAnomaly()) + orbitalPhase;
        // Tidally locked bodies turn once per orbit, in the same sense, following the mean longitude so the same face
        // points at the parent. The extra quarter turn points -Z at the parent rather than +X away from it
        double angle = Math.PI / 2.0 - Math.toRadians(periapsisAngle + rotation.startAngle()) - mean;

        // A day turns it from there the other way, right-handed about +Y, which is east on its surface
        if (rotation.dayLength().isPresent()) {
            double dayLength = rotation.dayLength().get();
            angle += enabled ? phase(time.ticks(), time.partialTick(), dayLength)
                    : 2.0 * Math.PI * (time.simple() % dayLength) / dayLength;
        }
        return spinPlane().rotateY(angle);
    }

    private Quaterniond spinPlane() {
        return getOrbitalPlane().rotateX(-Math.toRadians(rotation.axialTilt()));
    }

    @Override
    public Vector3dc getAngularVelocity(Registry<Celestial> celestials, Time time) {
        double rate = -40 * Math.PI / effectivePeriod(celestials);
        if (rotation.dayLength().isPresent()) rate += 40 * Math.PI / rotation.dayLength().get();
        return spinPlane().transform(new Vector3d(0, rate, 0));
    }

    @Override
    public Optional<ResourceLocation> parent() {
        return Optional.of(parentId);
    }

    public double effectivePeriod(Registry<Celestial> celestials) {
        return effectivePeriod(celestials, OrbitalMode.enabled(celestials));
    }

    double effectivePeriod(Registry<Celestial> celestials, boolean enabled) {
        if (!enabled) return period;
        double mu = getParent(celestials).mu();
        return mu > 0 ? Math.copySign(40 * Math.PI * (Math.sqrt(distance) / Math.sqrt(mu) * distance), period) : period;
    }

    double localSpeedBound(double periodTicks) {
        double speed = Math.abs(40 * Math.PI / periodTicks) * distance * Math.sqrt((1 + eccentricity) / (1 - eccentricity));
        return Math.nextUp(speed * BOUND_ROUNDOFF);
    }

    double localAccelerationBound(double periodTicks) {
        double rate = 40 * Math.PI / periodTicks / (1 - eccentricity);
        return Math.nextUp(distance * rate * rate * BOUND_ROUNDOFF);
    }

    @Override
    public OptionalDouble speedBound(Registry<Celestial> celestials) {
        OptionalDouble parentBound = getParent(celestials).transformProvider().speedBound(celestials);
        return parentBound.isEmpty() ? parentBound : OptionalDouble.of(Math.nextUp(
                parentBound.getAsDouble() + localSpeedBound(effectivePeriod(celestials))));
    }

    @Override
    public OptionalDouble accelerationBound(Registry<Celestial> celestials) {
        OptionalDouble parentBound = getParent(celestials).transformProvider().accelerationBound(celestials);
        return parentBound.isEmpty() ? parentBound : OptionalDouble.of(Math.nextUp(
                parentBound.getAsDouble() + localAccelerationBound(effectivePeriod(celestials))));
    }

    @Override
    public ResourceLocation getType() {
        return TYPE;
    }

    private Celestial getParent(Registry<Celestial> celestials) {
        Celestial parentCelestial = celestials.get(parentId);
        if (parentCelestial == null) {
            throw new IllegalStateException("Orbiting celestial references unknown parent " + parentId);
        }
        return parentCelestial;
    }

    /**
     * Rotates the XZ plane onto the orbital plane, with the ascending node along +X.
     */
    private Quaterniond getOrbitalPlane() {
        return new Quaterniond()
                .rotateY(-Math.toRadians(inclinationDirection))
                .rotateX(-Math.toRadians(inclination));
    }

    private static double phase(long ticks, double partialTick, double periodTicks) {
        long tail = ticks % 2048;
        double whole = Math.IEEEremainder(ticks - tail, periodTicks);
        double remainder = Math.IEEEremainder(whole + Math.IEEEremainder(tail, periodTicks), periodTicks);
        return 2 * Math.PI * ((remainder + Math.IEEEremainder(partialTick, periodTicks)) / periodTicks);
    }

    private double getStartMeanAnomaly() {
        double eccentricAnomaly = startEccentricAnomaly(startAngle);
        return eccentricAnomaly - eccentricity * Math.sin(eccentricAnomaly);
    }

    private double preciseStartMeanAnomaly() {
        return meanAnomaly(startEccentricAnomaly(Math.IEEEremainder(startAngle, 360)));
    }

    private double meanAnomaly(double anomaly) {
        if (Math.abs(anomaly) > 0.5) return anomaly - eccentricity * Math.sin(anomaly);
        double square = anomaly * anomaly;
        double term = anomaly * square / 6;
        double difference = term;
        for (int n = 4; n <= 16; n += 2) {
            term *= -square / (n * (n + 1));
            difference += term;
        }
        return (1 - eccentricity) * anomaly + eccentricity * difference;
    }

    private double startEccentricAnomaly(double angle) {
        double trueAnomaly = Math.toRadians(angle);
        return 2.0 * Math.atan2(
                Math.sqrt(1.0 - eccentricity) * Math.sin(trueAnomaly / 2.0),
                Math.sqrt(1.0 + eccentricity) * Math.cos(trueAnomaly / 2.0)
        );
    }

    /**
     * Solves Kepler's equation {@code M = E - e sin E} for the eccentric anomaly {@code E} using Newton's method.
     */
    private static double solveKepler(double meanAnomaly, double eccentricity) {
        double m = Math.IEEEremainder(meanAnomaly, 2.0 * Math.PI);
        if (eccentricity == 0.0) {
            return m;
        }

        // Starting guess from Danby, "Fundamentals of Celestial Mechanics", converges for all elliptical orbits
        double e = m + 0.85 * eccentricity * Math.signum(Math.sin(m));
        for (int i = 0; i < MAX_ITERATIONS; i++) {
            double step = (e - eccentricity * Math.sin(e) - m) / (1.0 - eccentricity * Math.cos(e));
            e -= step;
            if (Math.abs(step) <= TOLERANCE) {
                break;
            }
        }
        return e;
    }

    // Kept a MapCodecCodec: the type dispatch codec only inlines fields alongside "type" for MapCodecCodecs, and
    // otherwise looks for them under a separate "value" key
    public static final Codec<OrbitingTransformProvider> CODEC = RecordCodecBuilder.<OrbitingTransformProvider>mapCodec(instance ->
            instance.group(
                    MoreCodecs.registryId(Celestial.REGISTRY_KEY, DEFAULT_PARENT).fieldOf("parent").forGetter(OrbitingTransformProvider::parentId),
                    MoreCodecs.doubleRange(Schema.Range.above(0)).fieldOf("distance").forGetter(OrbitingTransformProvider::distance),
                    MoreCodecs.doubleRange(Schema.Range.nonZero(), ONE_DAY).fieldOf("period").forGetter(OrbitingTransformProvider::period),
                    MoreCodecs.strictOptionalField(MoreCodecs.doubleRange(Schema.Range.from(0, 1)), "eccentricity", 0.0).forGetter(OrbitingTransformProvider::eccentricity),
                    MoreCodecs.strictOptionalField(Codec.DOUBLE, "inclination", 0.0).forGetter(OrbitingTransformProvider::inclination),
                    MoreCodecs.strictOptionalField(Codec.DOUBLE, "inclinationDirection", 0.0).forGetter(OrbitingTransformProvider::inclinationDirection),
                    MoreCodecs.strictOptionalField(Codec.DOUBLE, "periapsisAngle", 0.0).forGetter(OrbitingTransformProvider::periapsisAngle),
                    MoreCodecs.strictOptionalField(Codec.DOUBLE, "startAngle", 0.0).forGetter(OrbitingTransformProvider::startAngle),
                    MoreCodecs.strictOptionalField(Rotation.CODEC, "rotation", Rotation.TIDALLY_LOCKED).forGetter(OrbitingTransformProvider::rotation)
            ).apply(instance, OrbitingTransformProvider::new)
    ).codec();
}
