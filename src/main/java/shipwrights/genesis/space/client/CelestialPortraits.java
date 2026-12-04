package shipwrights.genesis.space.client;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.serialization.Lifecycle;
import g_mungus.zps.client.renderer.text.TextVisualizer;
import g_mungus.zps.client.renderer.text.TextVisualizers;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3d;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL32;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.Time;
import shipwrights.genesis.space.VantagePoint;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Pixel portraits of celestials, for text displays to show {@linkplain shipwrights.genesis.space.CelestialRecords
/// records} of them: each celestial drawn offscreen as it was when first asked for, {@linkplain #renderPosed posed}
/// and framed as books {@linkplain CelestialSketches sketch} it, and boiled down to a display's worth of pixels, the
/// celestial in the middle and the space around it filling the rest. Each portrait is a loop of {@link #FRAMES} frames
/// of the celestial turning on a turntable, the view and light staying put, once every {@link #LOOP_MILLIS}.
///
/// Portraits are asked for while displays are being drawn, in the middle of drawing the level, so their frames are
/// drawn at the start of following frames, a few at a time, and kept until the resources or the world change. Until
/// they've all been drawn, the first stands still for the loop.
@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, value = Dist.CLIENT)
public final class CelestialPortraits {

    /// How many of the portrait's pixels each of its cells is drawn from, across, to smooth its edges
    private static final int SUPERSAMPLING = 4;

    /// How many frames of portraits are drawn a frame at most
    private static final int PER_FRAME = 8;

    /// How many frames a portrait's loop has: 20 a second
    private static final int FRAMES = 80;

    /// How long a portrait's loop takes, in milliseconds: one whole turn of the celestial
    private static final long LOOP_MILLIS = 4000;

    /// The field of view the celestial's drawn through
    private static final double FOV = Math.toRadians(30);

    /// Which way a {@linkplain #renderPosed posed} celestial is seen from, in its own frame: from above, and a little
    /// to one side of a corner, so three of its faces show, unevenly
    private static final Vector3dc POSED_VIEW = new Vector3d(1.0, 0.75, 1.4);

    /// Which way a posed celestial is lit from, in its own frame: low, from in front and to the left as it's seen,
    /// 55° round from where it's seen from, so the face on the right is in shade, and the celestial's shadow on what's
    /// around it, such as its rings, falls back across them on the right, where it can be seen
    private static final Vector3dc POSED_LIGHT = new Vector3d(-0.33, 0.45, 0.94);

    /// How far from a posed celestial its light is, in multiples of the camera's distance: far enough that it lights
    /// the celestial evenly
    private static final double POSED_LIGHT_DISTANCE = 1000;

    /// How much room is left around a posed celestial's cube, as a multiple of what it takes up
    private static final double POSED_FRAMING = 1.05;

    /// A portrait of {@code id}, {@code columns} by {@code rows} pixels, filling a display that size
    private record Key(ResourceLocation id, int columns, int rows) {}

    /// A portrait's frames, in order, of which the first {@link #drawn} have been drawn
    private static final class Portrait {
        final TextVisualizers.Placed[] frames = new TextVisualizers.Placed[FRAMES];
        /// Every cell of the display, a row at a time from the top: the cells of every frame, as each fills them all
        final TextVisualizer.Cell[] cells;
        int drawn;
        /// When it shows the celestial, the same for every frame, so only its turning changes; set as the first is
        /// drawn
        @Nullable Time time;

        Portrait(Key key) {
            cells = new TextVisualizer.Cell[key.columns() * key.rows()];
            for (int row = 0; row < key.rows(); row++) {
                for (int column = 0; column < key.columns(); column++) {
                    cells[row * key.columns() + column] = new TextVisualizer.Cell(column, row);
                }
            }
        }
    }

    private static final Map<Key, Portrait> PORTRAITS = new HashMap<>();
    /// Portraits with frames still to be drawn
    private static final Set<Key> UNFINISHED = new LinkedHashSet<>();

    private CelestialPortraits() {
    }

    /// The portrait of {@code id} filling a display {@code columns} by {@code rows} cells, as it is now in its loop;
    /// null if none of it's been drawn yet, in which case it soon will be
    public static TextVisualizers.@Nullable Placed get(ResourceLocation id, int columns, int rows) {
        Portrait portrait = PORTRAITS.computeIfAbsent(new Key(id, columns, rows), key -> {
            UNFINISHED.add(key);
            return new Portrait(key);
        });
        if (portrait.drawn == 0) return null;
        // Held still on the first frame until the loop's all drawn: following the newest frame drawn, several of
        // which are drawn a frame, would spin it round far too fast, and jump back when the loop came round
        if (portrait.drawn < FRAMES) return portrait.frames[0];
        int frame = (int) (Util.getMillis() % LOOP_MILLIS * FRAMES / LOOP_MILLIS);
        return portrait.frames[frame];
    }


    @SubscribeEvent
    public static void onRenderFrame(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START || UNFINISHED.isEmpty()) return;
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) return;
        Registry<Celestial> celestials = level.registryAccess().registry(Celestial.REGISTRY_KEY).orElse(null);
        if (celestials == null) return;

        int budget = PER_FRAME;
        Iterator<Key> unfinished = UNFINISHED.iterator();
        while (budget > 0 && unfinished.hasNext()) {
            Key key = unfinished.next();
            Portrait portrait = PORTRAITS.get(key);
            Celestial celestial = celestials.get(key.id());
            CelestialVisualizer visualizer = CelestialVisualizer.REGISTRY.registry().getOptional(key.id()).orElse(null);
            if (celestial == null || visualizer == null) {
                // Nothing to draw: an empty portrait, so it isn't asked for again
                Arrays.fill(portrait.frames, new TextVisualizers.Placed(List.of(), new TextVisualizer.Cell[0]));
                portrait.drawn = FRAMES;
            }
            if (portrait.time == null) portrait.time = Time.get(level, 0f);
            for (; budget > 0 && portrait.drawn < FRAMES; budget--, portrait.drawn++) {
                double turn = 2 * Math.PI * portrait.drawn / FRAMES;
                portrait.frames[portrait.drawn] = frame(draw(minecraft, key, celestial, visualizer, celestials,
                        portrait.time, turn), key, portrait.cells);
            }
            if (portrait.drawn == FRAMES) unfinished.remove();
        }
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        clear();
    }

    @Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModEvents {
        @SubscribeEvent(priority = EventPriority.LOW)
        public static void registerReloadListeners(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) resourceManager -> clear());
        }
    }

    private static void clear() {
        PORTRAITS.clear();
        UNFINISHED.clear();
    }

    /// A frame's pixels, from the colours drawn, a cell of them at a time, in {@code cells}
    private static TextVisualizers.Placed frame(NativeImage image, Key key, TextVisualizer.Cell[] cells) {
        TextVisualizers.VisualChar[] chars = new TextVisualizers.VisualChar[cells.length];
        int samples = SUPERSAMPLING * SUPERSAMPLING;
        for (int row = 0; row < key.rows(); row++) {
            for (int column = 0; column < key.columns(); column++) {
                int r = 0, g = 0, b = 0;
                for (int y = 0; y < SUPERSAMPLING; y++) {
                    for (int x = 0; x < SUPERSAMPLING; x++) {
                        int abgr = image.getPixelRGBA(column * SUPERSAMPLING + x, row * SUPERSAMPLING + y);
                        r += abgr & 0xFF;
                        g += abgr >> 8 & 0xFF;
                        b += abgr >> 16 & 0xFF;
                    }
                }
                r /= samples;
                g /= samples;
                b /= samples;
                chars[row * key.columns() + column] = new TextVisualizers.VisualChar(' ', ' ', r << 16 | g << 8 | b, true);
            }
        }
        image.close();
        return new TextVisualizers.Placed(Arrays.asList(chars), cells);
    }

    /// The celestial drawn offscreen and read back, top row first, {@linkplain #renderPosed posed} as in a book but
    /// turned {@code turn} radians about its own axis
    private static NativeImage draw(Minecraft minecraft, Key key, Celestial celestial, CelestialVisualizer visualizer,
                                    Registry<Celestial> realCelestials, Time time, double turn) {
        int width = key.columns() * SUPERSAMPLING, height = key.rows() * SUPERSAMPLING;
        TextureTarget target = new TextureTarget(width, height, true, Minecraft.ON_OSX);
        NativeImage image = new NativeImage(width, height, false);
        try {
            renderPosed(target, 0f, key.id(), celestial, visualizer, realCelestials, time, CelestialRecordPage.ROOM,
                    turn);
            RenderSystem.bindTexture(target.getColorTextureId());
            image.downloadTexture(0, false);
            // Read bottom row first, as OpenGL keeps them
            image.flipY();
        } finally {
            target.destroyBuffers();
            minecraft.getMainRenderTarget().bindWrite(true);
        }
        return image;
    }

    /// Draws the celestial {@code id} into {@code target}, cleared first to the grey {@code background}, from 0 for
    /// black to 1 for white, posed as every celestial is in a book: seen from the same way round in its own frame, {@link #POSED_VIEW}, the same way up, from as far as
    /// fits its cube, and so its surface, in the view, whatever's around it; and lit from the same way, {@link
    /// #POSED_LIGHT}. It's drawn in a scene of its own, with nothing in it but the celestial and, unless it gives
    /// light itself, the nearest that does, moved to light it from there. Leaves {@code target} bound for drawing to.
    ///
    /// @param room how much wider the view is than the celestial's framed in, so there's room around it for what's
    ///             around it, such as rings
    /// @param turn how far, in radians, the celestial's turned about its own axis from that pose, the view and light
    ///             staying where they are, so it turns in place
    static void renderPosed(TextureTarget target, float background, ResourceLocation id, Celestial celestial,
                            CelestialVisualizer visualizer, Registry<Celestial> realCelestials, Time time, double room,
                            double turn) {
        Vector3dc centre = celestial.transformProvider().getPosition(realCelestials, time);
        Quaterniondc orientation = celestial.transformProvider().getRotation(realCelestials, time);
        Vector3d view = orientation.transform(new Vector3d(POSED_VIEW)).normalize();
        Vector3d up = orientation.transform(new Vector3d(0, 1, 0));
        double radius = celestial.size() / 2 * Math.sqrt(3);
        double distance = radius / Math.sin(FOV / 2) * POSED_FRAMING;
        Vec3 camera = new Vec3(centre.x() + view.x * distance, centre.y() + view.y * distance,
                centre.z() + view.z * distance);

        MappedRegistry<Celestial> scene = new MappedRegistry<>(Celestial.REGISTRY_KEY, Lifecycle.stable());
        scene.register(ResourceKey.create(Celestial.REGISTRY_KEY, id),
                placed(celestial, centre, new Quaterniond(orientation).rotateY(turn)), Lifecycle.stable());
        if (!celestial.castsLight()) {
            Map.Entry<ResourceKey<Celestial>, Celestial> light = nearestLight(celestial, realCelestials, time, centre);
            if (light != null) {
                Vector3d lightPosition = orientation.transform(new Vector3d(POSED_LIGHT)).normalize()
                        .mul(distance * POSED_LIGHT_DISTANCE).add(centre);
                scene.register(light.getKey(), placed(light.getValue(), lightPosition, new Quaterniond()),
                        Lifecycle.stable());
            }
        }
        scene.freeze();

        double fov = 2 * Math.atan(Math.tan(FOV / 2) * room);
        draw(target, background, id, visualizer, scene, time, camera, view.negate(), up, distance, fov);
    }

    /// {@code celestial}, but held still at {@code position}, turned {@code rotation}
    private static Celestial placed(Celestial celestial, Vector3dc position, Quaterniondc rotation) {
        Celestial.TransformProvider real = celestial.transformProvider();
        Celestial.TransformProvider still = new Celestial.TransformProvider() {
            @Override
            public Vector3dc getPosition(Registry<Celestial> registry, Time time) {
                return position;
            }

            @Override
            public Quaterniondc getRotation(Registry<Celestial> registry, Time time) {
                return rotation;
            }

            @Override
            public ResourceLocation getType() {
                return real.getType();
            }
        };
        return new Celestial(celestial.castsLight(), celestial.castsShadows(), celestial.size(),
                celestial.surfaceTemperature(), celestial.heatFalloff(), celestial.spaceGravity(), celestial.sphereOfInfluence(), still);
    }

    /// The nearest celestial to {@code centre} that gives light, other than {@code celestial}, if there's any
    private static Map.@Nullable Entry<ResourceKey<Celestial>, Celestial> nearestLight(
            Celestial celestial, Registry<Celestial> celestials, Time time, Vector3dc centre) {
        Map.Entry<ResourceKey<Celestial>, Celestial> nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (Map.Entry<ResourceKey<Celestial>, Celestial> entry : celestials.entrySet()) {
            Celestial other = entry.getValue();
            if (other == celestial || !other.castsLight()) continue;
            double distance = other.transformProvider().getPosition(celestials, time).distance(centre);
            if (distance < nearestDistance) {
                nearest = entry;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    /// Draws the celestial {@code id}, of those in {@code celestials}, into {@code target}, cleared first to the grey
    /// {@code background}, seen from {@code camera} looking along {@code forward}, {@code up} being up, from about
    /// {@code distance} away, through a field of view {@code fov} radians across its narrower side; the wider side,
    /// when it isn't square, shows more of what's around. Leaves {@code target} bound for drawing to.
    private static void draw(TextureTarget target, float background, ResourceLocation id, CelestialVisualizer visualizer,
                             Registry<Celestial> celestials, Time time, Vec3 camera, Vector3dc forward, Vector3dc up,
                             double distance, double fov) {
        target.setClearColor(background, background, background, 0);
        target.clear(Minecraft.ON_OSX);
        target.bindWrite(true);

        Quaterniond rotation = new Matrix3d()
                .setLookAlong(forward, up)
                .getNormalizedRotation(new Quaterniond());
        PoseStack poseStack = new PoseStack();
        poseStack.mulPose(new Quaternionf(rotation));

        // Only this one's drawn, but every celestial in the scene is still there to place it, light it and shadow it
        MappedRegistry<CelestialVisualizer> visualizers = new MappedRegistry<>(CelestialVisualizer.REGISTRY_KEY, Lifecycle.stable());
        visualizers.register(ResourceKey.create(CelestialVisualizer.REGISTRY_KEY, id), visualizer, Lifecycle.stable());
        visualizers.freeze();

        RenderSystem.backupProjectionMatrix();
        PoseStack modelView = RenderSystem.getModelViewStack();
        modelView.pushPose();
        modelView.setIdentity();
        RenderSystem.applyModelViewMatrix();
        float fogStart = RenderSystem.getShaderFogStart();
        FogRenderer.setupNoFog();
        try {
            // Near and far planes don't matter much: celestials are drawn with depth clamping, at depths of their own
            float aspect = (float) target.width / target.height;
            double fovY = aspect < 1 ? 2 * Math.atan(Math.tan(fov / 2) / aspect) : fov;
            RenderSystem.setProjectionMatrix(new Matrix4f().setPerspective((float) fovY, aspect,
                    (float) (distance * 1e-3), (float) (distance * 4)), VertexSorting.DISTANCE_TO_ORIGIN);
            CelestialRenderDispatcher.renderCelestials(poseStack, camera, celestials, visualizers, time,
                    VantagePoint.InSpace.INSTANCE, null, component -> true, 0, CelestialRenderDispatcher.DEPTH_STEP);
        } finally {
            GL11.glDepthRange(0, 1);
            GL11.glDisable(GL32.GL_DEPTH_CLAMP);
            RenderSystem.setShaderFogStart(fogStart);
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
            RenderSystem.depthMask(true);
            RenderSystem.enableDepthTest();
            RenderSystem.enableCull();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableBlend();
            RenderSystem.setShaderColor(1, 1, 1, 1);
        }
    }
}
