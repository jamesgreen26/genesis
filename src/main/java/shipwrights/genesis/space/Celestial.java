package shipwrights.genesis.space;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import g_mungus.zps.gas.api.HeatSource;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.registries.DataPackRegistryEvent;
import org.joml.Quaterniondc;
import org.joml.Vector3dc;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.util.CodecRegistry;
import shipwrights.genesis.util.MoreCodecs;
import shipwrights.genesis.util.schema.Schema;

import java.util.Map;

/// @param size diameter in blocks. 0 for a point with nothing to see or land on, such as the centre a binary star
///             system's stars orbit; one should have no visualizer or dimension
/// @param surfaceTemperature temperature of open space at its surface in kelvin, which it heats space around it to
///                           (see {@link StarHeat}); 0 if it gives off no heat
/// @param heatFalloff how steeply its heat drops with distance: the temperature it gives is in proportion to
///                    `(radius / distance)^heatFalloff`. 0.5 is what radiation alone gives
/// @param spaceGravity how strongly it pulls ships in space towards it: the acceleration at its surface, as a multiple
///                     of the overworld's gravity, falling off with the square of the distance from its centre beyond
///                     that. 0 if it pulls nothing
@EventBusSubscriber(modid = GenesisMod.MOD_ID)
public record Celestial(
        boolean castsLight,
        boolean castsShadows,
        double size,
        double surfaceTemperature,
        double heatFalloff,
        double spaceGravity,
        TransformProvider transformProvider
) {
    /// A celestial whose heat, if it has any, falls off radiatively, and that pulls nothing in space
    public Celestial(boolean castsLight, boolean castsShadows, double size, double surfaceTemperature,
                     TransformProvider transformProvider) {
        this(castsLight, castsShadows, size, surfaceTemperature, HeatSource.RADIATIVE, 0, transformProvider);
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
                TransformProvider.DISPATCH_CODEC.fieldOf("transformProvider").forGetter(Celestial::transformProvider)
        ).apply(instance, Celestial::new)
    );

    public interface TransformProvider {
        Vector3dc getPosition(Registry<Celestial> celestials, Time time);

        Quaterniondc getRotation(Registry<Celestial> celestials, Time time);

        ResourceLocation getType();

        Map<ResourceLocation, MapCodec<? extends TransformProvider>> REGISTRY = new CodecRegistry<>();

        static void register(ResourceLocation type, MapCodec<? extends TransformProvider> codec) {
            REGISTRY.put(type, codec);
        }

        Codec<TransformProvider> DISPATCH_CODEC
                = ResourceLocation.CODEC.dispatchStable(TransformProvider::getType, REGISTRY::get);
    }
}
