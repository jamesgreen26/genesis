package shipwrights.genesis.compat.vs.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import shipwrights.genesis.compat.vs.VsCompat;

@Mixin(MinecraftServer.class)
public abstract class OrbitSaveMixin {
    @Inject(method = "saveAllChunks", at = @At("HEAD"), require = 1)
    private void genesis$flushCoasts(boolean suppressLog, boolean flush, boolean forced, CallbackInfoReturnable<Boolean> callback) {
        VsCompat.flushCoasts();
    }
}
