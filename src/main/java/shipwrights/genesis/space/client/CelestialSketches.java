package shipwrights.genesis.space.client;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.level.material.MapColor;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.Time;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Sketches of celestials, as books show their {@linkplain CelestialRecordPage records}: each celestial drawn
/// offscreen, {@linkplain CelestialPortraits#renderPosed posed} as every celestial is, so each is seen the same way and
/// fills the page alike, over black and again over white, then drawn onto
/// the page by the `genesis:sketch` shader in the colours of a map, dithered between, as map art is, with nothing
/// behind it, much as the Simulated contraption diagram draws contraptions.
///
/// Drawn at the start of a frame, as portraits are, and kept until the resources or the world change.
@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, value = Dist.CLIENT)
public final class CelestialSketches {

    /// Every colour a map can show, in a row, which sketches are drawn in; made when first needed
    private static final ResourceLocation MAP_PALETTE = GenesisMod.id("sketch_map_palette");
    private static boolean mapPaletteMade;

    /// A sketch of {@code id}, {@code resolution} pixels square, with the celestial {@code celestialSize} of them across
    private record Key(ResourceLocation id, int resolution, int celestialSize) {}

    /// A celestial drawn twice, over black and over white, for the shader to tell from the difference how opaque each
    /// pixel of it is, and its colour without the background's
    private record Drawing(TextureTarget overBlack, TextureTarget overWhite) {
        void destroy() {
            overBlack.destroyBuffers();
            overWhite.destroyBuffers();
        }
    }

    private static final Map<Key, Drawing> SKETCHES = new HashMap<>();

    /// How many texels of the drawing across each pixel of the sketch is made from, so its edges are smooth
    private static final int SUPERSAMPLING = 4;
    private static final Set<Key> REQUESTED = new LinkedHashSet<>();

    private static @Nullable ShaderInstance shader;

    private CelestialSketches() {
    }

    @Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModEvents {
        private ModEvents() {
        }

        @SubscribeEvent
        public static void registerShaders(RegisterShadersEvent event) throws IOException {
            // Leaves the page's own alpha alone
            event.registerShader(new BlendedShaderInstance(event.getResourceProvider(), GenesisMod.id("sketch"),
                    DefaultVertexFormat.POSITION_TEX, () -> RenderSystem.blendFuncSeparate(
                    GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                    GlStateManager.SourceFactor.ZERO, GlStateManager.DestFactor.ONE)), loaded -> shader = loaded);
        }

        @SubscribeEvent(priority = EventPriority.LOW)
        public static void registerReloadListeners(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) resourceManager -> clear());
        }
    }

    /// Draws a sketch of {@code id}, {@code size} GUI pixels square, with its top left at {@code x}, {@code y}. Nothing,
    /// for a frame or two, until it's been drawn. One texel of the drawing to a GUI pixel, so its lines are as crisp as
    /// the rest of the GUI.
    ///
    /// @param celestialSize how many GUI pixels across the celestial is, in the middle of the sketch: the rest of it is
    ///                      room for what's around it, such as rings, which fade out towards the sketch's edges
    public static void render(GuiGraphics guiGraphics, ResourceLocation id, int x, int y, int size, int celestialSize) {
        Drawing sketch = get(new Key(id, size, celestialSize));
        if (sketch == null || shader == null) return;
        // What's been drawn so far goes under the sketch
        guiGraphics.flush();

        RenderSystem.enableBlend();
        RenderSystem.setShaderTexture(0, sketch.overBlack().getColorTextureId());
        RenderSystem.setShaderTexture(1, sketch.overWhite().getColorTextureId());
        RenderSystem.setShaderTexture(2, mapPalette());
        RenderSystem.setShader(() -> shader);
        shader.safeGetUniform("Supersampling").set(SUPERSAMPLING);

        // The drawing's rows go bottom up, as OpenGL keeps them
        Matrix4f pose = guiGraphics.pose().last().pose();
        BufferBuilder builder = Tesselator.getInstance().getBuilder();
        builder.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        builder.vertex(pose, x, y, 0).uv(0, 1).endVertex();
        builder.vertex(pose, x, y + size, 0).uv(0, 0).endVertex();
        builder.vertex(pose, x + size, y + size, 0).uv(1, 0).endVertex();
        builder.vertex(pose, x + size, y, 0).uv(1, 1).endVertex();
        BufferUploader.drawWithShader(builder.end());

        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
    }

    /// The map colours, as a texture: every map colour but {@link MapColor#NONE}, at each of the brightnesses maps
    /// shade it with
    private static ResourceLocation mapPalette() {
        if (!mapPaletteMade) {
            List<Integer> colors = new ArrayList<>();
            for (int id = 0; id < 64; id++) {
                MapColor mapColor = MapColor.byId(id);
                if (mapColor == MapColor.NONE) continue;
                for (MapColor.Brightness brightness : MapColor.Brightness.values()) {
                    colors.add(mapColor.calculateRGBColor(brightness));
                }
            }
            NativeImage image = new NativeImage(colors.size(), 1, false);
            // Already as NativeImage keeps them: ABGR
            for (int i = 0; i < colors.size(); i++) image.setPixelRGBA(i, 0, colors.get(i));
            Minecraft.getInstance().getTextureManager().register(MAP_PALETTE, new DynamicTexture(image));
            mapPaletteMade = true;
        }
        return MAP_PALETTE;
    }

    private static @Nullable Drawing get(Key key) {
        Drawing sketch = SKETCHES.get(key);
        if (sketch == null) REQUESTED.add(key);
        return sketch;
    }

    @SubscribeEvent
    public static void onRenderFrame(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START || REQUESTED.isEmpty()) return;
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) return;
        Registry<Celestial> celestials = level.registryAccess().registry(Celestial.REGISTRY_KEY).orElse(null);
        if (celestials == null) return;

        // One a frame is plenty: there's rarely more than the one page open
        Iterator<Key> requested = REQUESTED.iterator();
        Key key = requested.next();
        requested.remove();
        Celestial celestial = celestials.get(key.id());
        CelestialVisualizer visualizer = CelestialVisualizer.REGISTRY.registry().getOptional(key.id()).orElse(null);
        if (celestial == null || visualizer == null) return;

        Time time = Time.get(level, 0f);
        int resolution = key.resolution() * SUPERSAMPLING;
        Drawing drawing = new Drawing(
                new TextureTarget(resolution, resolution, true, Minecraft.ON_OSX),
                new TextureTarget(resolution, resolution, true, Minecraft.ON_OSX));
        try {
            double room = (double) key.resolution() / key.celestialSize();
            CelestialPortraits.renderPosed(drawing.overBlack(), 0f, key.id(), celestial, visualizer, celestials, time, room,
                    0);
            CelestialPortraits.renderPosed(drawing.overWhite(), 1f, key.id(), celestial, visualizer, celestials, time, room,
                    0);
        } finally {
            minecraft.getMainRenderTarget().bindWrite(true);
        }
        SKETCHES.put(key, drawing);
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        clear();
    }

    private static void clear() {
        SKETCHES.values().forEach(Drawing::destroy);
        SKETCHES.clear();
        REQUESTED.clear();
    }
}
