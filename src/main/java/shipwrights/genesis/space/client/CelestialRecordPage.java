package shipwrights.genesis.space.client;

import g_mungus.zps.client.renderer.text.TextVisualizer;
import g_mungus.zps.client.renderer.text.TextVisualizers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialRecords;

/// A book page that's a {@linkplain CelestialRecords record} of a celestial, as books show it: a still portrait of the
/// celestial, like a photograph pasted in, with its name beneath, in place of the page's text. Such pages can't be
/// edited, as that would only break them.
public final class CelestialRecordPage {

    /// How many pixels square the portrait is, each drawn {@link #PIXEL_SIZE} across
    private static final int SIDE = 48;
    private static final int PIXEL_SIZE = 2;

    /// The width of a book page's text, and how far down from the top of the book it starts
    private static final int PAGE_WIDTH = 114;
    private static final int PAGE_TOP = 32;

    private static final int BACKDROP = 0xFF0C0C14;
    private static final int BORDER = 0xFF3B2A1A;
    private static final int INK = 0x000000;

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

    /// Draws the record of {@code id} on the page of a book whose left edge is at {@code bookLeft}
    public static void render(GuiGraphics guiGraphics, Font font, ResourceLocation id, int bookLeft) {
        int size = SIDE * PIXEL_SIZE;
        int left = bookLeft + 36 + (PAGE_WIDTH - size) / 2;
        int top = PAGE_TOP + 2;
        guiGraphics.fill(left - 1, top - 1, left + size + 1, top + size + 1, BORDER);
        guiGraphics.fill(left, top, left + size, top + size, BACKDROP);

        TextVisualizers.Placed portrait = CelestialPortraits.still(id, SIDE);
        if (portrait != null) {
            for (int i = 0; i < portrait.chars().size(); i++) {
                TextVisualizer.Cell cell = portrait.cells()[i];
                int x = left + cell.column() * PIXEL_SIZE;
                int y = top + cell.row() * PIXEL_SIZE;
                guiGraphics.fill(x, y, x + PIXEL_SIZE, y + PIXEL_SIZE, 0xFF000000 | portrait.chars().get(i).color());
            }
        }

        Component name = Celestial.name(id);
        guiGraphics.drawString(font, name, bookLeft + 36 + (PAGE_WIDTH - font.width(name)) / 2, top + size + 6, INK,
                false);
    }
}
