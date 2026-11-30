package shipwrights.genesis.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.BookViewScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import shipwrights.genesis.space.client.CelestialRecordPage;

/// Books being read, as on a lectern or once signed, show their {@linkplain CelestialRecordPage celestial record}
/// pages as the celestials they record, rather than their text
@Mixin(BookViewScreen.class)
public abstract class BookViewScreenMixin extends Screen {

    @Shadow
    private BookViewScreen.BookAccess bookAccess;

    @Shadow
    private int currentPage;

    private BookViewScreenMixin(Component title) {
        super(title);
    }

    @Unique
    private @Nullable ResourceLocation genesis$recorded() {
        return CelestialRecordPage.recorded(bookAccess.getPage(currentPage).getString());
    }

    /// The page's lines of text, the only sequences of characters it draws
    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphics;drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/util/FormattedCharSequence;IIIZ)I"))
    private int genesis$hideRecordText(GuiGraphics guiGraphics, Font font, FormattedCharSequence text, int x, int y,
                                       int color, boolean dropShadow, Operation<Integer> original) {
        return genesis$recorded() != null ? 0 : original.call(guiGraphics, font, text, x, y, color, dropShadow);
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void genesis$renderRecord(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        ResourceLocation recorded = genesis$recorded();
        if (recorded != null) CelestialRecordPage.render(guiGraphics, font, recorded, (width - 192) / 2);
    }
}
