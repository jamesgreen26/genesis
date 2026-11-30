package shipwrights.genesis.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.BookEditScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import shipwrights.genesis.space.client.CelestialRecordPage;

/// A book and quill shows its {@linkplain CelestialRecordPage celestial record} pages as the celestials they record,
/// rather than their text, and doesn't let them be edited. Turning past them still works.
@Mixin(BookEditScreen.class)
public abstract class BookEditScreenMixin extends Screen {

    @Shadow
    private boolean isSigning;

    @Shadow
    private String getCurrentPageText() {
        throw new AssertionError();
    }

    private BookEditScreenMixin(Component title) {
        super(title);
    }

    @Unique
    private @Nullable ResourceLocation genesis$recorded() {
        return isSigning ? null : CelestialRecordPage.recorded(getCurrentPageText());
    }

    @Inject(method = "charTyped", at = @At("HEAD"), cancellable = true)
    private void genesis$noTypingOnRecords(char codePoint, int modifiers, CallbackInfoReturnable<Boolean> cir) {
        if (genesis$recorded() != null) cir.setReturnValue(false);
    }

    /// Only the keys that turn the page do anything on a record
    @Inject(method = "bookKeyPressed", at = @At("HEAD"), cancellable = true)
    private void genesis$noEditingKeysOnRecords(int keyCode, int scanCode, int modifiers,
                                                CallbackInfoReturnable<Boolean> cir) {
        if (keyCode == GLFW.GLFW_KEY_PAGE_UP || keyCode == GLFW.GLFW_KEY_PAGE_DOWN) return;
        if (genesis$recorded() != null) cir.setReturnValue(false);
    }

    /// However else it might be asked to, a record's text isn't changed
    @Inject(method = "setCurrentPageText", at = @At("HEAD"), cancellable = true)
    private void genesis$keepRecords(String text, CallbackInfo ci) {
        if (genesis$recorded() != null) ci.cancel();
    }

    /// The page's lines of text, which a record has instead of a celestial. The fourth component drawn: after the
    /// signing screen's two and the page number
    @WrapOperation(method = "render", at = @At(value = "INVOKE", ordinal = 3,
            target = "Lnet/minecraft/client/gui/GuiGraphics;drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)I"))
    private int genesis$hideRecordText(GuiGraphics guiGraphics, Font font, Component text, int x, int y, int color,
                                       boolean dropShadow, Operation<Integer> original) {
        return genesis$recorded() != null ? 0 : original.call(guiGraphics, font, text, x, y, color, dropShadow);
    }

    @Inject(method = {"renderHighlight", "renderCursor"}, at = @At("HEAD"), cancellable = true)
    private void genesis$noSelectionOnRecords(CallbackInfo ci) {
        if (genesis$recorded() != null) ci.cancel();
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void genesis$renderRecord(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        ResourceLocation recorded = genesis$recorded();
        if (recorded != null) CelestialRecordPage.render(guiGraphics, font, recorded, (width - 192) / 2);
    }
}
