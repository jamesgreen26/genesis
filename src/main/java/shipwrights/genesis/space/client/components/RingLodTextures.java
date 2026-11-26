package shipwrights.genesis.space.client.components;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import shipwrights.genesis.GenesisMod;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// Low-detail versions of ring textures, for drawing rings from far enough away that the full texture's detail along
/// the ring, smaller than a pixel, would only flicker: each is one pixel wide, each of its rows the average of that row
/// of the full texture, so it has the same bands from the ring's outer edge to its inner, and nothing along them.
///
/// Made from the texture as it is on the GPU, wherever it came from: a resource pack, or put in place directly, as the
/// celestial editor does. Made afresh once {@linkplain #invalidate invalidated}, as when textures are reloaded or
/// replaced.
final class RingLodTextures {
    /// The textures whose low-detail versions are up to date
    private static final Set<ResourceLocation> MADE = ConcurrentHashMap.newKeySet();

    private RingLodTextures() {}

    /// Where the low-detail version of {@code texture} is, having made it if it wasn't up to date. On the render
    /// thread.
    static ResourceLocation of(ResourceLocation texture) {
        ResourceLocation location = location(texture);
        if (MADE.add(texture)) {
            TextureManager manager = Minecraft.getInstance().getTextureManager();
            NativeImage averaged = averageRows(manager.getTexture(texture));
            // Replacing, and closing, any made before
            manager.register(location, new DynamicTexture(averaged));
        }
        return location;
    }

    /// Where the low-detail version of {@code texture} goes, whether or not it's been made
    static ResourceLocation location(ResourceLocation texture) {
        return GenesisMod.id("ring_lod/" + texture.getNamespace() + "/" + texture.getPath());
    }

    /// Has every low-detail version made afresh when next drawn, as the textures they're made from may have changed
    static void invalidate() {
        MADE.clear();
    }

    /// {@code texture}, read back from the GPU, with each row averaged to a single pixel. Weighted by how opaque each
    /// pixel is, so a row's colour is that of what can be seen of it, unaffected by the colour of transparent pixels,
    /// and its opacity the average of theirs.
    private static NativeImage averageRows(AbstractTexture texture) {
        RenderSystem.assertOnRenderThread();
        GlStateManager._bindTexture(texture.getId());
        int width = GlStateManager._getTexLevelParameter(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int height = GlStateManager._getTexLevelParameter(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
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
        return Math.clamp(Math.round(value), 0, 255);
    }
}
