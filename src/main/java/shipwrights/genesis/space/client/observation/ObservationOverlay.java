package shipwrights.genesis.space.client.observation;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector4f;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.mixin.GuiAccessor;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.Observation;
import shipwrights.genesis.space.SkyPosition;
import shipwrights.genesis.space.Time;
import shipwrights.genesis.space.VantagePoint;

/// Shows how an {@linkplain ObservationTracker observation} is going: brackets closing in on the celestial as it goes
/// on, with its name beneath, and the experience bar standing in as the progress bar, the way a horse's jump takes it
/// over. Before observing, says which key to hold.
@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, value = Dist.CLIENT)
public final class ObservationOverlay {

    private static final ResourceLocation BAR_BACKGROUND = GenesisMod.id("textures/gui/hud/observation_background.png");
    private static final ResourceLocation BAR_PROGRESS = GenesisMod.id("textures/gui/hud/observation_progress.png");

    /// The bar's size and place, as vanilla lays out the experience bar
    private static final int BAR_WIDTH = 182;
    private static final int BAR_HEIGHT = 5;
    private static final int BAR_BOTTOM_MARGIN = 29;

    /// How far up from the bottom of the screen messages are, as vanilla places them above the hotbar
    private static final int MESSAGE_BOTTOM_MARGIN = 72;

    /// How far beyond the celestial the brackets start, and end up when the observation's done
    private static final float BRACKET_START_GAP = 30f;
    private static final float BRACKET_END_GAP = 3f;

    /// The smallest the brackets close to, for celestials that are no more than a speck
    private static final float BRACKET_MIN_RADIUS = 6f;
    private static final int BRACKET_LENGTH = 6;

    /// How close to the edges of the screen the brackets, and the name beneath them, can come
    private static final float SCREEN_MARGIN = 8f;

    /// How much of the spyglass scope's texture can be seen through, as a fraction of its width from the middle
    private static final float SCOPE_CLEAR_FRACTION = 110f / 256f;

    /// How far below the brackets the celestial's name is
    private static final int LABEL_GAP = 4;

    private static final int COLOR = 0xFFFFFF;
    private static final int WARNING_COLOR = 0xFF8060;
    private static final int RECORDED_COLOR = 0x80FF80;

    /// The level's view rotation and projection as last drawn, to find where celestials are on screen
    private static final Matrix4f modelView = new Matrix4f();
    private static final Matrix4f projection = new Matrix4f();

    private ObservationOverlay() {
    }

    @Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModEvents {
        private ModEvents() {
        }

        @SubscribeEvent
        public static void registerGuiOverlays(RegisterGuiOverlaysEvent event) {
            // Over the spyglass's scope
            event.registerAbove(VanillaGuiOverlay.SPYGLASS.id(), "observation",
                    (gui, guiGraphics, partialTick, width, height) -> render(guiGraphics, partialTick));
            event.registerAbove(VanillaGuiOverlay.EXPERIENCE_BAR.id(), "observation_progress",
                    (gui, guiGraphics, partialTick, width, height) -> renderBar(guiGraphics, partialTick));
        }
    }

    /// Takes the experience bar, and the level drawn with it, off the screen while observing, for the progress to show
    /// in its place
    @SubscribeEvent
    public static void onRenderGuiOverlay(RenderGuiOverlayEvent.Pre event) {
        if (event.getOverlay().id().equals(VanillaGuiOverlay.EXPERIENCE_BAR.id()) && ObservationTracker.target() != null) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        // AFTER_LEVEL is given the projection's pose stack rather than the camera's, so the camera's rotation is taken
        // from earlier in the frame
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY) return;
        modelView.set(event.getPoseStack().last().pose());
        projection.set(event.getProjectionMatrix());
    }

    private static void renderBar(GuiGraphics guiGraphics, float partialTick) {
        if (Minecraft.getInstance().options.hideGui || ObservationTracker.target() == null) return;

        int x = guiGraphics.guiWidth() / 2 - BAR_WIDTH / 2;
        int y = guiGraphics.guiHeight() - BAR_BOTTOM_MARGIN;
        guiGraphics.blit(BAR_BACKGROUND, x, y, 0, 0, BAR_WIDTH, BAR_HEIGHT, BAR_WIDTH, BAR_HEIGHT);
        // One more than the width, as vanilla fills its bars, so a full bar reaches the far end
        int filled = (int) (ObservationTracker.progress(partialTick) * (BAR_WIDTH + 1));
        if (filled > 0) {
            guiGraphics.blit(BAR_PROGRESS, x, y, 0, 0, Math.min(filled, BAR_WIDTH), BAR_HEIGHT, BAR_WIDTH, BAR_HEIGHT);
        }
    }

    private static void render(GuiGraphics guiGraphics, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.options.hideGui) return;
        Font font = minecraft.font;

        ResourceLocation target = ObservationTracker.target();
        if (target == null) {
            ResourceLocation recorded = ObservationTracker.recentlyRecorded();
            if (recorded != null) {
                renderMessage(guiGraphics, font, Component.translatable("genesis.observation.recorded",
                        Celestial.name(recorded)), 0xFF << 24 | RECORDED_COLOR);
            } else {
                renderPrompt(guiGraphics, font, partialTick);
            }
            return;
        }

        float progress = ObservationTracker.progress(partialTick);
        boolean drifting = ObservationTracker.drifting();
        Observation.Book bookProblem = ObservationTracker.bookProblem();
        boolean needsBook = bookProblem != null;
        boolean tooFar = ObservationTracker.tooFar();
        int alpha = drifting || needsBook || tooFar ? 0x80 : 0xFF;

        renderTargetBox(guiGraphics, font, target, progress, alpha << 24 | COLOR, partialTick);

        Component message = tooFar ? Component.translatable("genesis.observation.too_far")
                : bookProblem == Observation.Book.MISSING ? Component.translatable("genesis.observation.needs_book")
                : bookProblem == Observation.Book.FULL ? Component.translatable("genesis.observation.book_full")
                : drifting ? Component.translatable("genesis.observation.hold_steady")
                : null;
        if (message != null) {
            renderMessage(guiGraphics, font, message, 0xFF << 24 | (needsBook || tooFar ? WARNING_COLOR : COLOR));
        }
    }

    /// Brackets around the celestial, closing in as {@code progress} goes on, with its name beneath. Kept clear of the
    /// rest of the HUD: inside the spyglass's scope, above the hotbar and the messages over it, and on screen. A
    /// celestial too big for that is framed by the biggest box that fits, as near to where it is as fits too.
    private static void renderTargetBox(GuiGraphics guiGraphics, Font font, ResourceLocation target, float progress,
                                        int color, float partialTick) {
        float width = guiGraphics.guiWidth();
        float height = guiGraphics.guiHeight();
        ScreenCircle onScreen = onScreen(target, guiGraphics, partialTick);
        // Behind the camera, though under the crosshair, it's one so near it fills the view
        if (onScreen == null) onScreen = new ScreenCircle(width / 2, height / 2, Float.MAX_VALUE);

        Area area = new Area(SCREEN_MARGIN, width - SCREEN_MARGIN, SCREEN_MARGIN,
                height - MESSAGE_BOTTOM_MARGIN - SCREEN_MARGIN, LABEL_GAP + font.lineHeight,
                width / 2, height / 2, scopeRadius(width, height) - SCREEN_MARGIN);

        // Placed so the brackets fit where they start out, the furthest out they go, so they close straight in;
        // shrunk until they do
        float start = Math.min(Math.max(onScreen.radius(), BRACKET_MIN_RADIUS), Math.max(width, height))
                + BRACKET_START_GAP;
        float minStart = BRACKET_MIN_RADIUS + BRACKET_START_GAP;
        float[] centre = area.place(onScreen.x(), onScreen.y(), start);
        while (centre == null && start > minStart) {
            start = Math.max(minStart, start * 0.9f);
            centre = area.place(onScreen.x(), onScreen.y(), start);
        }
        // Too cramped for even the smallest; drawn where it is regardless
        if (centre == null) centre = new float[]{onScreen.x(), onScreen.y()};

        float radius = start - BRACKET_START_GAP + Mth.lerp(progress, BRACKET_START_GAP, BRACKET_END_GAP);
        int x = Math.round(centre[0]);
        int y = Math.round(centre[1]);
        renderBrackets(guiGraphics, x, y, Math.round(radius), color);
        guiGraphics.drawCenteredString(font, Celestial.name(target), x, Math.round(y + radius) + LABEL_GAP, color);
    }

    /// How far from the middle of the screen the spyglass's scope can be seen through, as it's drawn now; unbounded
    /// when it isn't drawn, as in third person
    private static float scopeRadius(float width, float height) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.options.getCameraType().isFirstPerson()) return Float.MAX_VALUE;
        float scale = ((GuiAccessor) minecraft.gui).genesis$getScopeScale();
        return Mth.floor(Math.min(width, height) * scale) * SCOPE_CLEAR_FRACTION;
    }

    /// Where the brackets can go: within a rectangle, which the name beneath them has to fit in too, and with their
    /// corners within a circle
    ///
    /// @param labelSpace how much room the name takes beneath the brackets
    private record Area(float left, float right, float top, float bottom, float labelSpace,
                        float circleX, float circleY, float circleRadius) {

        /// Where brackets {@code half} from their centre fit, as near to {@code x}, {@code y} as they can; null if
        /// they don't fit anywhere
        float @Nullable [] place(float x, float y, float half) {
            float cx = clamp(x, left + half, right - half);
            float cy = clamp(y, top + half, bottom - half - labelSpace);
            if (fits(cx, cy, half)) return new float[]{cx, cy};

            // Drawn in towards the middle of the circle, as little as fits
            float low = 0, high = 1;
            boolean found = false;
            for (int i = 0; i < 16; i++) {
                float t = (low + high) / 2;
                float px = clamp(circleX + (cx - circleX) * t, left + half, right - half);
                float py = clamp(circleY + (cy - circleY) * t, top + half, bottom - half - labelSpace);
                if (fits(px, py, half)) {
                    found = true;
                    low = t;
                } else {
                    high = t;
                }
            }
            if (!found) return null;
            return new float[]{
                    clamp(circleX + (cx - circleX) * low, left + half, right - half),
                    clamp(circleY + (cy - circleY) * low, top + half, bottom - half - labelSpace)
            };
        }

        private boolean fits(float x, float y, float half) {
            if (x - half < left - 0.5f || x + half > right + 0.5f) return false;
            if (y - half < top - 0.5f || y + half + labelSpace > bottom + 0.5f) return false;
            float dx = Math.abs(x - circleX) + half;
            float dy = Math.abs(y - circleY) + half;
            return dx * dx + dy * dy <= circleRadius * circleRadius;
        }

        /// {@code value} kept between {@code min} and {@code max}, or halfway between them if there's no room
        private static float clamp(float value, float min, float max) {
            return min > max ? (min + max) / 2 : Mth.clamp(value, min, max);
        }
    }

    /// Which key to hold to observe, fading in
    private static void renderPrompt(GuiGraphics guiGraphics, Font font, float partialTick) {
        float opacity = ObservationTracker.promptOpacity(partialTick);
        // Eased in, so it creeps in rather than popping up
        int alpha = Math.round(opacity * opacity * 255);
        // Text drawn with very little alpha is drawn opaque, so vanilla doesn't draw it at all; nor does this
        if (alpha <= 8) return;
        renderMessage(guiGraphics, font, Component.translatable("genesis.observation.prompt",
                ObservationTracker.OBSERVE.getTranslatedKeyMessage()), alpha << 24 | COLOR);
    }

    /// {@code message} where vanilla puts its messages above the hotbar, on the same backdrop
    ///
    /// @param color ARGB
    private static void renderMessage(GuiGraphics guiGraphics, Font font, Component message, int color) {
        int width = font.width(message);
        int x = (guiGraphics.guiWidth() - width) / 2;
        int y = guiGraphics.guiHeight() - MESSAGE_BOTTOM_MARGIN;
        // As vanilla draws its backdrop behind messages over the hotbar, faded with the message
        int backdrop = Minecraft.getInstance().options.getBackgroundColor(0f);
        if (backdrop != 0) {
            guiGraphics.fill(x - 2, y - 2, x + width + 2, y + font.lineHeight + 2,
                    FastColor.ARGB32.multiply(backdrop, color | 0xFFFFFF));
        }
        guiGraphics.drawString(font, message, x, y, color);
    }

    /// Where the celestial is on screen, and how big, in GUI coordinates; null if it's behind the camera
    private static @Nullable ScreenCircle onScreen(ResourceLocation id, GuiGraphics guiGraphics, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) return null;
        Registry<Celestial> celestials = level.registryAccess().registry(Celestial.REGISTRY_KEY).orElse(null);
        Celestial celestial = celestials == null ? null : celestials.get(id);
        if (celestial == null) return null;

        Camera camera = minecraft.gameRenderer.getMainCamera();
        Vec3 eye = camera.getPosition();
        Time time = Time.get(level, partialTick);
        VantagePoint vantagePoint = VantagePoint.get(level, time, new Vector3d(eye.x, eye.y, eye.z));
        if (!vantagePoint.isReal()) return null;

        // Brought to a unit distance away, as celestials are too far away for single precision
        Vector3d position = new Vector3d(SkyPosition.of(celestials, celestial, vantagePoint, time, eye).position());
        double distance = position.length();
        if (distance == 0) return null;
        position.div(distance);
        double boundingRadius = celestial.size() / 2 * Math.sqrt(3) / distance;

        Vector4f clip = new Vector4f((float) position.x, (float) position.y, (float) position.z, 1f)
                .mul(modelView)
                .mul(projection);
        if (clip.w <= 0) return null;
        float x = (clip.x / clip.w + 1) / 2 * guiGraphics.guiWidth();
        float y = (1 - clip.y / clip.w) / 2 * guiGraphics.guiHeight();
        // The projection's vertical scale is how many half screen heights a unit across is, a unit away
        float radius = (float) (boundingRadius * projection.m11() / clip.w * guiGraphics.guiHeight() / 2);
        // Just in front of the camera, the projection runs off towards infinity
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(radius)) return null;
        return new ScreenCircle(x, y, radius);
    }

    private record ScreenCircle(float x, float y, float radius) {}

    /// Four corner brackets, {@code radius} from {@code centreX}, {@code centreY}
    private static void renderBrackets(GuiGraphics guiGraphics, int centreX, int centreY, int radius, int color) {
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                int x = centreX + sx * radius;
                int y = centreY + sy * radius;
                // Horizontal and vertical arms, pointing back towards the middle
                int hx = sx < 0 ? x : x - BRACKET_LENGTH + 1;
                int vy = sy < 0 ? y : y - BRACKET_LENGTH + 1;
                guiGraphics.fill(hx, y, hx + BRACKET_LENGTH, y + 1, color);
                guiGraphics.fill(x, vy, x + 1, vy + BRACKET_LENGTH, color);
            }
        }
    }
}
