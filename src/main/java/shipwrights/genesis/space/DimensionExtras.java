package shipwrights.genesis.space;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.DataPackRegistryEvent;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.util.MoreCodecs;
import shipwrights.genesis.util.schema.Schema;

import java.util.Optional;

/// What Genesis adds to a dimension, beyond vanilla's definition of it. Keyed by the dimension's id, and synced to
/// clients, which are never sent the dimension's own definition. A dimension without one is as vanilla has it.
///
/// @param fallbackBiome the biome the client takes the dimension to have where it hasn't loaded the chunks, for the fog
///                      and sky colours there (see {@link shipwrights.genesis.mixin.ClientLevelMixin}), rather than
///                      vanilla's plains
/// @param gravity       multiplier on vanilla gravity in the dimension, relative to the overworld's 1 (see
///                      {@link Gravity})
@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD)
public record DimensionExtras(Optional<ResourceLocation> fallbackBiome, double gravity) {
    public static final ResourceKey<Registry<DimensionExtras>> REGISTRY_KEY =
            ResourceKey.createRegistryKey(GenesisMod.id("dimension_extras"));

    public static final Codec<DimensionExtras> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            MoreCodecs.strictOptionalField(MoreCodecs.registryId(Registries.BIOME), "fallbackBiome")
                    .forGetter(DimensionExtras::fallbackBiome),
            MoreCodecs.strictOptionalField(MoreCodecs.doubleRange(Schema.Range.atLeast(0)), "gravity", 1.0)
                    .forGetter(DimensionExtras::gravity)
    ).apply(instance, DimensionExtras::new));

    @SubscribeEvent
    public static void registerDataPackRegistries(DataPackRegistryEvent.NewRegistry event) {
        event.dataPackRegistry(REGISTRY_KEY, CODEC, CODEC);
    }

    public static Optional<DimensionExtras> of(Level level) {
        // Tolerates the registry being absent rather than crashing a tick
        return level.registryAccess().registry(REGISTRY_KEY)
                .flatMap(extras -> extras.getOptional(level.dimension().location()));
    }

    public Optional<ResourceKey<Biome>> fallbackBiomeKey() {
        return fallbackBiome.map(id -> ResourceKey.create(Registries.BIOME, id));
    }
}
