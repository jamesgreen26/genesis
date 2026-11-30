package shipwrights.genesis.space.client;

import g_mungus.zps.client.renderer.text.TextVisualizer;
import g_mungus.zps.client.renderer.text.TextVisualizers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.jetbrains.annotations.Nullable;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialRecords;

import java.util.ArrayList;
import java.util.List;

/// Shows a {@linkplain CelestialRecords record} of a celestial on a ZPS text display: a portrait of it, when the
/// record has the display to itself, or else its text, in {@link #RECORD_COLOR}. A record whose hash is wrong, as one
/// written by hand would be, gets neither, and shows as plain text.
@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class CelestialTextVisualizer implements TextVisualizer {

    private static final int RECORD_COLOR = 0xE8C872;

    private CelestialTextVisualizer() {
    }

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        // Setup runs alongside other mods', and the visualizers aren't kept thread-safely
        event.enqueueWork(() -> TextVisualizers.register(CelestialRecords.TAG, new CelestialTextVisualizer()));
    }

    @Override
    public List<VisualGlyph> visualize(String text, DyeColor dye) {
        int color = CelestialRecords.read(text) != null ? RECORD_COLOR : dye.getTextColor();
        List<VisualGlyph> glyphs = new ArrayList<>(text.length());
        for (int i = 0; i < text.length(); i++) {
            glyphs.add(new VisualGlyph(text.charAt(i), color));
        }
        return glyphs;
    }

    /// Whether {@code id} is a celestial in the world being played, to draw
    private static boolean known(ResourceLocation id) {
        ClientLevel level = Minecraft.getInstance().level;
        return level != null && level.registryAccess().registry(Celestial.REGISTRY_KEY)
                .map(celestials -> celestials.containsKey(id))
                .orElse(false);
    }

    /// A portrait as big as fits, in the middle of the display. Until it's been drawn, nothing, rather than the text
    /// for a frame or two.
    ///
    /// Overrides {@code TextVisualizer.draw}, from ZPS versions that have it; ZPS versions without it show the text.
    public TextVisualizers.@Nullable Placed draw(String text, DyeColor dye, int columns, int rows) {
        ResourceLocation id = CelestialRecords.read(text);
        int side = Math.min(columns, rows);
        if (id == null || side <= 0 || !known(id)) return null;
        TextVisualizers.Placed portrait = CelestialPortraits.get(id, side, (columns - side) / 2, (rows - side) / 2);
        return portrait != null ? portrait : new TextVisualizers.Placed(List.of(), new Cell[0]);
    }
}
