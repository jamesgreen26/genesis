package shipwrights.genesis.space.client.components;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import shipwrights.genesis.GenesisMod;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// Low-detail versions of ring textures, for drawing rings from far enough away that the full texture's detail along
/// the ring, smaller than a pixel, would only flicker: each is one pixel wide, each of its rows the average of that row
/// of the full texture, so it has the same bands from the ring's outer edge to its inner, and nothing along them.
///
/// Made from the texture as it is on the GPU, wherever it came from: a resource pack, or put in place directly, as the
/// celestial editor does. Made afresh once {@linkplain #invalidate invalidated}, as when textures are reloaded or
/// replaced.
final class RingLodTextures {
    /// The low-detail versions that are up to date, by the textures they're made from
    private static final Map<ResourceLocation, Lod> MADE = new ConcurrentHashMap<>();

    private RingLodTextures() {}

    /// A low-detail version of a texture
    ///
    /// @param location where it is
    /// @param repeat   how far along a side of the ring the texture it's made from repeats after, in units of the
    ///                 ring's width: its width over its height, as its pixels are drawn square
    record Lod(ResourceLocation location, double repeat) {}

    /// The low-detail version of {@code texture}, having made it if it wasn't up to date. On the render thread.
    static Lod of(ResourceLocation texture) {
        Lod made = MADE.get(texture);
        if (made != null) return made;

        RenderSystem.assertOnRenderThread();
        TextureManager manager = Minecraft.getInstance().getTextureManager();
        GlStateManager._bindTexture(manager.getTexture(texture).getId());
        int width = GlStateManager._getTexLevelParameter(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int height = GlStateManager._getTexLevelParameter(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        Lod lod = new Lod(location(texture), width > 0 && height > 0 ? width / (double) height : 1);
        // Replacing, and closing, any made before
        manager.register(lod.location(), new DynamicTexture(averageRows(width, height)));
        MADE.put(texture, lod);
        return lod;
    }

    /// Where the low-detail version of {@code texture} goes, whether or not it's been made
    static ResourceLocation location(ResourceLocation texture) {
        return GenesisMod.id("ring_lod/" + texture.getNamespace() + "/" + texture.getPath());
    }

    /// Has every low-detail version made afresh when next drawn, as the textures they're made from may have changed
    static void invalidate() {
        MADE.clear();
    }

    /// The texture that's bound, {@code width} by {@code height}, read back from the GPU, with each row averaged to a
    /// single pixel. Weighted by how opaque each pixel is, so a row's colour is that of what can be seen of it,
    /// unaffected by the colour of transparent pixels, and its opacity the average of theirs.
    private static NativeImage averageRows(int width, int height) {
        NativeImage averaged = new NativeImage(1, Math.max(1, height), false);
        if (width <= 0 || height <= 0) return averaged;

        try (NativeImage full = new NativeImage(width, height, false)) {
            full.downloadTexture(0, false);
            int[] row = new int[width];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) row[x] = full.getPixelRGBA(x, y);
                averaged.setPixelRGBA(0, y, average(row));
            }
        }
        return averaged;
    }

    /// The average of {@code pixels}, as {@code 0xAABBGGRR}, as {@link NativeImage} has them, weighted by opacity:
    /// its colour that of the opaque parts, and its opacity the average. Transparent black if they're all transparent.
    static int average(int[] pixels) {
        // Colours times opacity, and opacity, summed
        double red = 0, green = 0, blue = 0, alpha = 0;
        for (int pixel : pixels) {
            double a = (pixel >>> 24) / 255.0;
            red += (pixel & 0xFF) * a;
            green += (pixel >> 8 & 0xFF) * a;
            blue += (pixel >> 16 & 0xFF) * a;
            alpha += a;
        }
        if (alpha <= 0) return 0;
        return channel(alpha / pixels.length * 255) << 24 | channel(blue / alpha) << 16
                | channel(green / alpha) << 8 | channel(red / alpha);
    }

    private static int channel(double value) {
        return (int) Math.max(0, Math.min(255, Math.round(value)));
    }
}
