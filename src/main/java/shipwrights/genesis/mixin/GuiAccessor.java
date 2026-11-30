package shipwrights.genesis.mixin;

import net.minecraft.client.gui.Gui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Gui.class)
public interface GuiAccessor {
    /// How big the spyglass's scope is drawn, as a multiple of the screen's smaller side; it grows to its full size
    /// over a moment after starting to scope
    @Accessor("scopeScale")
    float genesis$getScopeScale();
}
