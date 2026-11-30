package shipwrights.genesis.compat.sable.mixin;

import com.mojang.serialization.Dynamic;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.dimension.DimensionType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/// A player who logs out aboard a sub-level is given a login point by Sable, kept in the data of the dimension they're
/// in, which places them back on it as they're loaded. But a joining player is made in the overworld, and only moved to
/// the dimension they were saved in once they've loaded, so Sable looks for the point in the overworld's data. Anywhere
/// else, it isn't found: a player who was seated loads still riding the seat, in the sub-level's plot, before the
/// sub-level itself has loaded. Their chunks are then followed in the plot as the world's, and their client, told to
/// forget them as Sable puts the player back out, disconnects. So they're put in their own dimension first, as they
/// would be a moment later
@Mixin(Entity.class)
public abstract class EntityMixin {

    @Inject(method = "load", at = @At("HEAD"))
    private void genesis$loadInSavedDimension(CompoundTag tag, CallbackInfo ci) {
        if (!((Object) this instanceof ServerPlayer player) || !tag.contains("Dimension")) return;
        // Read as vanilla reads it as the player joins. Where that dimension is gone, they're left in the overworld,
        // as vanilla leaves them
        DimensionType.parseLegacy(new Dynamic<>(NbtOps.INSTANCE, tag.get("Dimension"))).result()
                .map(player.server::getLevel)
                .filter(level -> level != player.serverLevel())
                .ifPresent((ServerLevel level) -> player.setServerLevel(level));
    }
}
