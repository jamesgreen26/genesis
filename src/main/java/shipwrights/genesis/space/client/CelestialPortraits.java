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
import org.joml.primitives.AABBdc;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL32;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.Time;
import shipwrights.genesis.space.VantagePoint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Pixel portraits of celestials, for text displays to show {@linkplain shipwrights.genesis.space.CelestialRecords
/// records} of them: each celestial drawn offscreen as it was when first asked for, lit from the side by whatever
/// lights it, and boiled down to a square of pixels. Each portrait is a loop of {@link #FRAMES} frames of the
/// celestial turning on a turntable under that light, once every {@link #LOOP_MILLIS}.
///
/// Portraits are asked for while displays are being drawn, in the middle of drawing the level, so their frames are
/// drawn at the start of following frames, a few at a time, and kept until the resources or the world change. Until
/// a frame's been drawn, the last one drawn before it stands in for it.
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

    /// Cells darker than this in every channel are left empty, for the display to show through
    private static final int EMPTY_THRESHOLD = 10;

    /// The field of view the celestial's drawn through
    private static final double FOV = Math.toRadians(30);

    /// How much room is left around the celestial, as a multiple of what it takes up
    private static final double FRAMING = 1.1;

    /// How far round from the light the view is, so the line between day and night shows
    private static final double VIEW_ANGLE = Math.toRadians(40);

    /// How far above the light's plane the view is, as the tangent of the angle
    private static final double ELEVATION = 0.3;

    /// A portrait of {@code id}, {@code side} pixels square, with its top left in the cell {@code left}, {@code top},
    /// of {@code frames} frames: a whole loop, or one, for a still
    private record Key(ResourceLocation id, int side, int left, int top, int frames) {}

    /// A portrait's frames, in order, of which the first {@link #drawn} have been drawn
    private static final class Portrait {
        final TextVisualizers.Placed[] frames;
        int drawn;
        /// When it shows the celestial, the same for every frame, so only its turning changes; set as the first is
        /// drawn
        @Nullable Time time;

        Portrait(int frames) {
            this.frames = new TextVisualizers.Placed[frames];
        }
    }

    private static final Map<Key, Portrait> PORTRAITS = new HashMap<>();
    /// Portraits with frames still to be drawn
    private static final Set<Key> UNFINISHED = new LinkedHashSet<>();

    private CelestialPortraits() {
    }

    /// The portrait of {@code id}, {@code side} pixels square, with its top left in the cell {@code left},
    /// {@code top}, as it is now in its loop; null if none of it's been drawn yet, in which case it soon will be
    public static TextVisualizers.@Nullable Placed get(ResourceLocation id, int side, int left, int top) {
        Portrait portrait = portrait(new Key(id, side, left, top, FRAMES));
        if (portrait.drawn == 0) return null;
        int frame = (int) (Util.getMillis() % LOOP_MILLIS * FRAMES / LOOP_MILLIS);
        return portrait.frames[Math.min(frame, portrait.drawn - 1)];
    }

    /// A still portrait of {@code id}, {@code side} pixels square, as the first frame of its loop; null if it hasn't
    /// been drawn yet, in which case it soon will be
    public static TextVisualizers.@Nullable Placed still(ResourceLocation id, int side) {
        Portrait portrait = portrait(new Key(id, side, 0, 0, 1));
        return portrait.drawn == 0 ? null : portrait.frames[0];
    }

    /// The portrait {@code key} describes, asked to be drawn if it hasn't been
    private static Portrait portrait(Key key) {
        return PORTRAITS.computeIfAbsent(key, k -> {
            UNFINISHED.add(k);
            return new Portrait(k.frames());
        });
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
                portrait.drawn = key.frames();
            }
            if (portrait.time == null) portrait.time = Time.get(level, 0f);
            for (; budget > 0 && portrait.drawn < key.frames(); budget--, portrait.drawn++) {
                // A whole turn over a loop of the frames there'd be, so a still is the loop's first
                double turn = 2 * Math.PI * portrait.drawn / FRAMES;
                portrait.frames[portrait.drawn] = frame(draw(minecraft, key, celestial, visualizer, celestials,
                        portrait.time, turn), key);
            }
            if (portrait.drawn == key.frames()) unfinished.remove();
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

    /// A frame's pixels, from the colours drawn, a cell of them at a time
    private static TextVisualizers.Placed frame(NativeImage image, Key key) {
        int side = key.side();
        List<TextVisualizers.VisualChar> chars = new ArrayList<>();
        List<TextVisualizer.Cell> cells = new ArrayList<>();
        int samples = SUPERSAMPLING * SUPERSAMPLING;
        for (int row = 0; row < side; row++) {
            for (int column = 0; column < side; column++) {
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
                if (Math.max(r, Math.max(g, b)) < EMPTY_THRESHOLD) continue;
                chars.add(new TextVisualizers.VisualChar(' ', ' ', r << 16 | g << 8 | b, true));
                cells.add(new TextVisualizer.Cell(key.left() + column, key.top() + row));
            }
        }
        image.close();
        return new TextVisualizers.Placed(chars, cells.toArray(TextVisualizer.Cell[]::new));
    }

    /// The celestial drawn offscreen and read back, top row first, turned {@code turn} radians about its own axis from
    /// how it really is. Seen from the same place, the same way up, however it's turned: with its axis upright, so it
    /// turns in place rather than wobbling about.
    private static NativeImage draw(Minecraft minecraft, Key key, Celestial celestial, CelestialVisualizer visualizer,
                                    Registry<Celestial> realCelestials, Time time, double turn) {
        // Its own +Y, which it's turned about
        Vector3d axis = celestial.transformProvider().getRotation(realCelestials, time)
                .transform(new Vector3d(0, 1, 0));
        Registry<Celestial> celestials = turned(realCelestials, key.id(), celestial, turn);
        celestial = celestials.get(key.id());
        int resolution = key.side() * SUPERSAMPLING;
        TextureTarget target = new TextureTarget(resolution, resolution, true, Minecraft.ON_OSX);
        target.setClearColor(0, 0, 0, 0);
        target.clear(Minecraft.ON_OSX);
        target.bindWrite(true);

        Vector3dc centre = celestial.transformProvider().getPosition(celestials, time);
        double distance = extent(celestial, visualizer) / Math.sin(FOV / 2) * FRAMING;
        Vector3d offset = new Quaterniond().rotateAxis(VIEW_ANGLE, axis)
                .transform(towardsLight(celestial, celestials, time, centre, axis));
        offset.fma(ELEVATION, axis).normalize(distance);
        Vec3 camera = new Vec3(centre.x() + offset.x, centre.y() + offset.y, centre.z() + offset.z);

        Quaterniond rotation = new Matrix3d()
                .setLookAlong(new Vector3d(offset).negate(), axis)
                .getNormalizedRotation(new Quaterniond());
        PoseStack poseStack = new PoseStack();
        poseStack.mulPose(new Quaternionf(rotation));

        // Only this one's drawn, but every celestial is still there to place it and shadow it
        MappedRegistry<CelestialVisualizer> visualizers = new MappedRegistry<>(CelestialVisualizer.REGISTRY_KEY, Lifecycle.stable());
        visualizers.register(ResourceKey.create(CelestialVisualizer.REGISTRY_KEY, key.id()), visualizer, Lifecycle.stable());
        visualizers.freeze();

        RenderSystem.backupProjectionMatrix();
        PoseStack modelView = RenderSystem.getModelViewStack();
        modelView.pushPose();
        modelView.setIdentity();
        RenderSystem.applyModelViewMatrix();
        float fogStart = RenderSystem.getShaderFogStart();
        FogRenderer.setupNoFog();
        NativeImage image = new NativeImage(resolution, resolution, false);
        try {
            // Near and far planes don't matter much: celestials are drawn with depth clamping, at depths of their own
            RenderSystem.setProjectionMatrix(new Matrix4f().setPerspective((float) FOV, 1f,
                    (float) (distance * 1e-3), (float) (distance * 4)), VertexSorting.DISTANCE_TO_ORIGIN);
            CelestialRenderDispatcher.renderCelestials(poseStack, camera, celestials, visualizers, time,
                    VantagePoint.InSpace.INSTANCE, null, component -> true, 0, CelestialRenderDispatcher.DEPTH_STEP);

            RenderSystem.bindTexture(target.getColorTextureId());
            image.downloadTexture(0, false);
            // Read bottom row first, as OpenGL keeps them
            image.flipY();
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

            target.destroyBuffers();
            minecraft.getMainRenderTarget().bindWrite(true);
        }
        return image;
    }

    /// {@code celestials}, but with the one called {@code id} turned {@code turn} radians about its own axis: where it
    /// is, and so where everything placed relative to it is, stays the same
    private static Registry<Celestial> turned(Registry<Celestial> celestials, ResourceLocation id, Celestial celestial,
                                              double turn) {
        Celestial.TransformProvider real = celestial.transformProvider();
        Celestial.TransformProvider turning = new Celestial.TransformProvider() {
            @Override
            public Vector3dc getPosition(Registry<Celestial> registry, Time time) {
                return real.getPosition(registry, time);
            }

            @Override
            public Quaterniondc getRotation(Registry<Celestial> registry, Time time) {
                return new Quaterniond(real.getRotation(registry, time)).rotateY(turn);
            }

            @Override
            public ResourceLocation getType() {
                return real.getType();
            }
        };

        MappedRegistry<Celestial> registry = new MappedRegistry<>(Celestial.REGISTRY_KEY, Lifecycle.stable());
        for (Map.Entry<ResourceKey<Celestial>, Celestial> entry : celestials.entrySet()) {
            Celestial each = entry.getKey().location().equals(id)
                    ? new Celestial(celestial.castsLight(), celestial.castsShadows(), celestial.size(), celestial.mass(),
                            celestial.surfaceTemperature(), celestial.heatFalloff(), turning)
                    : entry.getValue();
            registry.register(entry.getKey(), each, Lifecycle.stable());
        }
        return registry.freeze();
    }

    /// How far out from its centre the celestial's drawn: the corners of its cube, or further for what's drawn around
    /// it, such as an atmosphere
    private static double extent(Celestial celestial, CelestialVisualizer visualizer) {
        double extent = celestial.size() / 2 * Math.sqrt(3);
        for (CelestialVisualizer.Component component : visualizer.components()) {
            AABBdc bounds = component.bounds(celestial).orElse(null);
            if (bounds == null) continue;
            double x = Math.max(Math.abs(bounds.minX()), Math.abs(bounds.maxX()));
            double y = Math.max(Math.abs(bounds.minY()), Math.abs(bounds.maxY()));
            double z = Math.max(Math.abs(bounds.minZ()), Math.abs(bounds.maxZ()));
            extent = Math.max(extent, Math.sqrt(x * x + y * y + z * z));
        }
        return extent;
    }

    /// The direction from {@code centre} to the nearest other celestial that gives light, flattened onto the plane at
    /// right angles to {@code axis}, so the view can be from its lit side; any direction in that plane if there's none,
    /// as for a star
    private static Vector3d towardsLight(Celestial celestial, Registry<Celestial> celestials, Time time, Vector3dc centre,
                                         Vector3dc axis) {
        Vector3d nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (Celestial other : celestials) {
            if (other == celestial || !other.castsLight()) continue;
            Vector3d direction = new Vector3d(other.transformProvider().getPosition(celestials, time)).sub(centre);
            double distance = direction.length();
            if (distance > 0 && distance < nearestDistance) {
                nearest = direction.div(distance);
                nearestDistance = distance;
            }
        }
        if (nearest != null) {
            nearest.fma(-nearest.dot(axis), axis);
            if (nearest.lengthSquared() > 1e-6) return nearest.normalize();
        }
        // Whichever of +Z and +X is further from the axis, flattened
        Vector3d any = Math.abs(axis.z()) < Math.abs(axis.x()) ? new Vector3d(0, 0, 1) : new Vector3d(1, 0, 0);
        return any.fma(-any.dot(axis), axis).normalize();
    }
}
