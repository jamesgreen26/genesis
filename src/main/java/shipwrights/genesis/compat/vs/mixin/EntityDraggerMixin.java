package shipwrights.genesis.compat.vs.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.valkyrienskies.mod.common.util.EntityDragger;
import shipwrights.genesis.compat.vs.VsCompat;

@Mixin(value = EntityDragger.class, remap = false)
public abstract class EntityDraggerMixin {
    @ModifyVariable(method = "dragEntitiesWithShips", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 1)
    private Iterable<? extends Entity> genesis$excludeTransferred(Iterable<? extends Entity> entities) {
        return VsCompat.dragCandidates(entities);
    }
}
