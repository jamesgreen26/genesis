package shipwrights.genesis.mixin;

import net.minecraft.Util;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.registries.ForgeRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.TimeSmoothing;
import shipwrights.genesis.space.DimensionExtras;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin implements TimeSmoothing.Smoothed {
    @Unique
    private final TimeSmoothing genesis$timeSmoothing = new TimeSmoothing();
    @Unique
    private boolean genesis$tickingTime;

    @Override
    public double genesis$dayTimeOffset() {
        return genesis$timeSmoothing.offset(genesis$nowMillis());
    }

    @Unique
    private static double genesis$nowMillis() {
        return Util.getNanos() / 1e6;
    }

    @Inject(method = "tickTime", at = @At("HEAD"))
    private void genesis$startTickingTime(CallbackInfo ci) {
        genesis$tickingTime = true;
    }

    @Inject(method = "tickTime", at = @At("TAIL"))
    private void genesis$stopTickingTime(CallbackInfo ci) {
        genesis$tickingTime = false;
    }

    /// Smooths over the day time being set other than by ticking, which is the server correcting it
    @Inject(method = "setDayTime", at = @At("HEAD"))
    private void genesis$smoothDayTimeCorrection(long time, CallbackInfo ci) {
        if (genesis$tickingTime) return;
        ClientLevel level = (ClientLevel) (Object) this;
        // Negative while the daylight cycle's off
        genesis$timeSmoothing.jumped(Math.abs(time) - level.getDayTime(), genesis$nowMillis());
    }

    @Unique
    private static final ResourceKey<Biome> GENESIS$GEOTHERMAL_DEPTHS =
            ResourceKey.create(Registries.BIOME, GenesisMod.id("moon_geothermal_depths"));
    @Unique
    private static final float GENESIS$STEAM_CHANCE = 0.6F;
    /// ZPS's buoyant steam puff, as its vents use. Looked up by id, as its type lives in Kelvin, which we don't compile
    /// against
    @Unique
    private static final ResourceLocation GENESIS$STEAM_PARTICLE = ResourceLocation.fromNamespaceAndPath("zps", "steam");

    /// Steam rising off still water in the moon's geothermal depths. Rides vanilla's ambient tick, which samples random
    /// blocks around the player each tick, so it's spread over the nearby pools the way ambient block effects are
    @Inject(method = "doAnimateTick", at = @At("TAIL"))
    private void genesis$steamOffGeothermalPools(int x, int y, int z, int range, RandomSource random, Block block,
                                                 BlockPos.MutableBlockPos pos, CallbackInfo ci) {
        ClientLevel level = (ClientLevel) (Object) this;
        if (random.nextFloat() >= GENESIS$STEAM_CHANCE || !level.getFluidState(pos).is(Fluids.WATER)
                || !level.getBlockState(pos.above()).isAir() || !level.getBiome(pos).is(GENESIS$GEOTHERMAL_DEPTHS)) {
            return;
        }
        if (!(ForgeRegistries.PARTICLE_TYPES.getValue(GENESIS$STEAM_PARTICLE) instanceof ParticleOptions steam)) {
            return;
        }
        level.addParticle(steam,
                pos.getX() + random.nextDouble(), pos.getY() + 0.95, pos.getZ() + random.nextDouble(),
                0.0, 0.02 + random.nextDouble() * 0.02, 0.0);
    }

    /// Where it hasn't loaded the chunks, the client takes the biome to be plains, tinting the fog and sky there plains'
    /// blue. Take it to be the dimension's {@linkplain DimensionExtras#fallbackBiome() fallback biome} instead, where it
    /// has one
    @Inject(method = "getUncachedNoiseBiome", at = @At("HEAD"), cancellable = true)
    private void genesis$fallBackToDimensionBiome(int x, int y, int z, CallbackInfoReturnable<Holder<Biome>> cir) {
        ClientLevel level = (ClientLevel) (Object) this;
        DimensionExtras.of(level).flatMap(DimensionExtras::fallbackBiomeKey)
                .flatMap(biome -> level.registryAccess().registryOrThrow(Registries.BIOME).getHolder(biome))
                .ifPresent(cir::setReturnValue);
    }
}
