package shipwrights.genesis.space.client;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialRecords;

/// A book page that's a {@linkplain CelestialRecords record} of a celestial, as books show it: a {@linkplain
/// CelestialSketches sketch} of the celestial, with its name beneath, in place of the page's text. Such pages can't be
/// edited, as that would only break them.
public final class CelestialRecordPage {

    /// The width of a book page's text, which the sketch is as wide as, and as tall
    private static final int PAGE_WIDTH = 114;

    /// How many GUI pixels across the celestial's drawn in the sketch, leaving room around it for its rings and such
    private static final int CELESTIAL_SIZE = 96;

    /// How much wider the sketch is than the celestial's framed in, which {@linkplain CelestialPortraits portraits}
    /// share, so a celestial's framed alike in both
    static final double ROOM = (double) PAGE_WIDTH / CELESTIAL_SIZE;

    /// How far down from the top of the book the sketch starts: a little above the page's text, as its edges fade out
    private static final int SKETCH_TOP = 28;

    private static final int INK = 0x000000;

    /// The shadow a sketched celestial casts on the page, as big as the sketch with {@link #SHADOW_PADDING} around it,
    /// for it to soften into. Every celestial's
    /// sketched in the same pose and framing, so its cube's shadow is always this one. It's made for the pose
    /// {@link CelestialPortraits#renderPosed} gives, and the sketch's sizes here; it has to be remade if they change.
    private static final ResourceLocation SHADOW = GenesisMod.id("textures/gui/celestial_record_shadow.png");
    private static final int SHADOW_PADDING = 16;

    private CelestialRecordPage() {
    }

    /// The celestial {@code page} records, if it's a record of one in the world being played
    public static @Nullable ResourceLocation recorded(String page) {
        ResourceLocation id = CelestialRecords.readPage(page);
        if (id == null) return null;
        ClientLevel level = Minecraft.getInstance().level;
        boolean known = level != null && level.registryAccess().registry(Celestial.REGISTRY_KEY)
                .map(celestials -> celestials.containsKey(id))
                .orElse(false);
        return known ? id : null;
    }

    private static boolean castsShadows(ResourceLocation id) {
        ClientLevel level = Minecraft.getInstance().level;
        return level != null && level.registryAccess().registry(Celestial.REGISTRY_KEY)
                .flatMap(celestials -> celestials.getOptional(id))
                .map(Celestial::castsShadows)
                .orElse(false);
    }

    /// Draws the record of {@code id} on the page of a book whose left edge is at {@code bookLeft}
    public static void render(GuiGraphics guiGraphics, Font font, ResourceLocation id, int bookLeft) {
        int left = bookLeft + 36;
        if (castsShadows(id)) {
            RenderSystem.enableBlend();
            int size = PAGE_WIDTH + 2 * SHADOW_PADDING;
            guiGraphics.blit(SHADOW, left - SHADOW_PADDING, SKETCH_TOP - SHADOW_PADDING, 0, 0, size, size, size, size);
            RenderSystem.disableBlend();
        }
        CelestialSketches.render(guiGraphics, id, left, SKETCH_TOP, PAGE_WIDTH, CELESTIAL_SIZE);

        Component name = Celestial.name(id);
        guiGraphics.drawString(font, name, left + (PAGE_WIDTH - font.width(name)) / 2, SKETCH_TOP + PAGE_WIDTH + 2,
                INK, false);
    }
}
