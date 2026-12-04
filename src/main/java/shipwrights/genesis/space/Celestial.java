package shipwrights.genesis.space;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import g_mungus.zps.gas.api.HeatSource;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.DataPackRegistryEvent;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.orbit.OrbitalSystem;
import shipwrights.genesis.util.CodecRegistry;
import shipwrights.genesis.util.MoreCodecs;
import shipwrights.genesis.util.schema.Schema;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/// @param size diameter in blocks. 0 for a point with nothing to see or land on, such as the centre a binary star
///             system's stars orbit; one should have no visualizer or dimension
/// @param surfaceTemperature temperature of open space at its surface in kelvin, which it heats space around it to
///                           (see {@link StarHeat}); 0 if it gives off no heat
/// @param heatFalloff how steeply its heat drops with distance: the temperature it gives is in proportion to
///                    `(radius / distance)^heatFalloff`. 0.5 is what radiation alone gives
/// @param spaceGravity how strongly it pulls ships in space towards it: the acceleration at its surface, as a multiple
///                     of the overworld's gravity, falling off with the square of the distance from its centre beyond
///                     that. 0 if it pulls nothing
@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD)
public record Celestial(
        boolean castsLight,
        boolean castsShadows,
        double size,
        double surfaceTemperature,
        double heatFalloff,
        double spaceGravity,
        Optional<Double> sphereOfInfluence,
        TransformProvider transformProvider
) {
    /// A celestial whose heat, if it has any, falls off radiatively, and that pulls nothing in space
    public Celestial(boolean castsLight, boolean castsShadows, double size, double surfaceTemperature,
                     TransformProvider transformProvider) {
        this(castsLight, castsShadows, size, surfaceTemperature, HeatSource.RADIATIVE, 0, transformProvider);
    }

    public Celestial(boolean castsLight, boolean castsShadows, double size, double surfaceTemperature,
                     double heatFalloff, double spaceGravity, TransformProvider transformProvider) {
        this(castsLight, castsShadows, size, surfaceTemperature, heatFalloff, spaceGravity, Optional.empty(), transformProvider);
    }

    public double mu() {
        return OrbitalSystem.gravitationalParameter(spaceGravity, size);
    }

    public static final ResourceKey<Registry<Celestial>> REGISTRY_KEY
            = ResourceKey.createRegistryKey(GenesisMod.id("celestial"));

    /// The name of the celestial {@code id}, translated where there's a translation for it
    public static Component name(ResourceLocation id) {
        return Component.translatableWithFallback("celestial." + id.getNamespace() + "." + id.getPath(), id.toString());
    }

    @SubscribeEvent
    public static void registerDataPackRegistries(DataPackRegistryEvent.NewRegistry event) {
        TransformProvider.register(StaticTransformProvider.TYPE, StaticTransformProvider.CODEC);
        TransformProvider.register(OrbitingTransformProvider.TYPE, OrbitingTransformProvider.CODEC);

        event.dataPackRegistry(REGISTRY_KEY, CODEC, CODEC);
    }

    Vector3dc getPosition(Level level) {
        return getPosition(level, 0f);
    }

    Quaterniondc getRotation(Level level) {
        return getRotation(level, 0f);
    }

    Vector3dc getPosition(Level level, float partialTick) {
        return transformProvider.getPosition(level.registryAccess().registryOrThrow(REGISTRY_KEY), Time.get(level, partialTick));
    }

    Quaterniondc getRotation(Level level, float partialTick) {
        return transformProvider.getRotation(level.registryAccess().registryOrThrow(REGISTRY_KEY), Time.get(level, partialTick));
    }

    public static final Codec<Celestial> CODEC = RecordCodecBuilder.create(instance ->
        instance.group(
                Codec.BOOL.fieldOf("castsLight").forGetter(Celestial::castsLight),
                MoreCodecs.bool(true).fieldOf("castsShadows").forGetter(Celestial::castsShadows),
                MoreCodecs.doubleRange(Schema.Range.atLeast(0)).fieldOf("size").forGetter(Celestial::size),
                MoreCodecs.strictOptionalField(Codec.DOUBLE, "surfaceTemperature", 0.0).forGetter(Celestial::surfaceTemperature),
                MoreCodecs.strictOptionalField(MoreCodecs.doubleRange(Schema.Range.above(0)), "heatFalloff", HeatSource.RADIATIVE).forGetter(Celestial::heatFalloff),
                MoreCodecs.strictOptionalField(MoreCodecs.doubleRange(Schema.Range.atLeast(0)), "spaceGravity", 0.0).forGetter(Celestial::spaceGravity),
                MoreCodecs.strictOptionalField(Codec.DOUBLE, "sphereOfInfluence").forGetter(Celestial::sphereOfInfluence),
                TransformProvider.DISPATCH_CODEC.fieldOf("transformProvider").forGetter(Celestial::transformProvider)
        ).apply(instance, Celestial::new)
    );

    public interface TransformProvider {
        Vector3dc getPosition(Registry<Celestial> celestials, Time time);

        Quaterniondc getRotation(Registry<Celestial> celestials, Time time);

        default Vector3dc getPosition(Registry<Celestial> celestials, long ticks, double partialTick) {
            return getPosition(celestials, new Time(ticks, (float) partialTick));
        }

        /// Global velocity in blocks/s.
        default Vector3dc getVelocity(Registry<Celestial> celestials, Time time) {
            Vector3d after = new Vector3d(getPosition(celestials, Math.incrementExact(time.ticks()), time.partialTick()));
            return after.sub(getPosition(celestials, Math.decrementExact(time.ticks()), time.partialTick())).mul(10);
        }

        default Vector3dc getVelocity(Registry<Celestial> celestials, long ticks, double partialTick) {
            return getVelocity(celestials, new Time(ticks, (float) partialTick));
        }

        /// Global acceleration in blocks/s².
        default Vector3dc getAcceleration(Registry<Celestial> celestials, Time time) {
            Vector3d center = new Vector3d(getPosition(celestials, time.ticks(), time.partialTick()));
            Vector3d after = new Vector3d(getPosition(celestials, Math.incrementExact(time.ticks()), time.partialTick())).sub(center);
            Vector3dc before = getPosition(celestials, Math.decrementExact(time.ticks()), time.partialTick());
            return after.sub(center.sub(before)).mul(400);
        }

        default Vector3dc getAcceleration(Registry<Celestial> celestials, long ticks, double partialTick) {
            return getAcceleration(celestials, new Time(ticks, (float) partialTick));
        }

        /// Angular velocity in global axes, in rad/s.
        default Vector3dc getAngularVelocity(Registry<Celestial> celestials, Time time) {
            Time before = new Time(Math.decrementExact(time.ticks()), time.partialTick());
            Time after = new Time(Math.incrementExact(time.ticks()), time.partialTick());
            Quaterniond inverse = new Quaterniond(getRotation(celestials, before)).invert();
            Quaterniond delta = new Quaterniond(getRotation(celestials, after)).mul(inverse);
            Vector3d axis = new Vector3d(delta.x, delta.y, delta.z);
            if (delta.w < 0) axis.negate();
            double length = axis.length();
            return length == 0 ? axis : axis.mul(20 * Math.atan2(length, Math.abs(delta.w)) / length);
        }

        default Optional<ResourceLocation> parent() {
            return Optional.empty();
        }

        /// Providers must honor this global speed bound (blocks/s) or, if absent, the configured speed limit.
        default OptionalDouble speedBound(Registry<Celestial> celestials) {
            return OptionalDouble.empty();
        }

        /// Providers must honor this global acceleration bound (blocks/s²), or leave it unknown.
        default OptionalDouble accelerationBound(Registry<Celestial> celestials) {
            return OptionalDouble.empty();
        }

        ResourceLocation getType();

        Map<ResourceLocation, Codec<? extends TransformProvider>> REGISTRY = new CodecRegistry<>();

        static void register(ResourceLocation type, Codec<? extends TransformProvider> codec) {
            REGISTRY.put(type, codec);
        }

        Codec<TransformProvider> DISPATCH_CODEC
                = ResourceLocation.CODEC.dispatchStable(TransformProvider::getType, REGISTRY::get);
    }
}
