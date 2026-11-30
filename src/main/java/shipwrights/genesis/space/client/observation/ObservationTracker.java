package shipwrights.genesis.space.client.observation;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.network.GenesisNetwork;
import shipwrights.genesis.network.ObservationCompletePacket;
import shipwrights.genesis.space.Observation;

/// Tracks the local player's {@linkplain Observation observation}: which celestial they're keeping under their
/// spyglass's crosshair while holding {@link #OBSERVE}, and for how long. Without the key held nothing happens beyond a
/// {@linkplain #prompting() prompt}, so scoping for any other reason isn't intruded on. Slipping off it drains the
/// progress rather than losing it, so a wobble isn't punished; once it's recorded, the player has to look away, or
/// stop scoping, before observing it again.
@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, value = Dist.CLIENT)
public final class ObservationTracker {

    /// Only active while scoping, so though it's on Tab by default it never really conflicts with the player list,
    /// which is hidden while it's held instead
    private static final IKeyConflictContext WHILE_SCOPING = new IKeyConflictContext() {
        @Override
        public boolean isActive() {
            return KeyConflictContext.IN_GAME.isActive();
        }

        @Override
        public boolean conflicts(IKeyConflictContext other) {
            return other == this;
        }
    };

    /// Held to observe the celestial being looked at through a spyglass
    public static final KeyMapping OBSERVE = new KeyMapping("key.genesis.observe", WHILE_SCOPING,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_TAB, "key.categories.genesis");

    /// How much progress is lost each tick while drifting
    private static final int DRIFT_DRAIN = 2;

    /// How often the progress ticks audibly
    private static final int CLICK_INTERVAL = 10;

    /// How long "recorded" shows for after an observation completes
    private static final int RECORDED_TICKS = 40;

    /// How long the prompt takes to fade in, and out
    private static final int PROMPT_FADE_IN_TICKS = 40;
    private static final int PROMPT_FADE_OUT_TICKS = 10;

    private static @Nullable ResourceLocation target;
    private static int progress;
    private static int previousProgress;
    private static boolean drifting;
    private static Observation.Book book = Observation.Book.READY;
    private static boolean tooFar;

    /// Whether there's a celestial in view to observe, if the key were held
    private static boolean prompting;
    private static float promptOpacity;
    private static float previousPromptOpacity;

    /// The celestial just recorded, which can't be observed again until it's looked away from
    private static @Nullable ResourceLocation recorded;
    private static int recordedTicks;

    private ObservationTracker() {
    }

    /// The celestial being observed, if any
    public static @Nullable ResourceLocation target() {
        return target;
    }

    /// How far through observing {@link #target()} the player is, from 0 to 1
    public static float progress(float partialTick) {
        float ticks = previousProgress + (progress - previousProgress) * partialTick;
        return Mth.clamp(ticks / Observation.OBSERVE_TICKS, 0f, 1f);
    }

    /// Whether the target's drifted off centre, so progress is draining
    public static boolean drifting() {
        return drifting;
    }

    /// Why the celestial under the crosshair can't be recorded, if it's for want of a book with room in it
    public static @Nullable Observation.Book bookProblem() {
        return book == Observation.Book.READY ? null : book;
    }

    /// Whether the celestial under the crosshair is too far away, too small in the sky, to observe
    public static boolean tooFar() {
        return tooFar;
    }

    /// Whether a celestial is in view that holding {@link #OBSERVE} would start observing
    public static boolean prompting() {
        return prompting;
    }

    /// How much the prompt shows, from 0 to 1: it fades in slowly while {@linkplain #prompting() prompting}, and
    /// out quickly after
    public static float promptOpacity(float partialTick) {
        return Mth.lerp(partialTick, previousPromptOpacity, promptOpacity);
    }

    /// The celestial just recorded, while "recorded" shows
    public static @Nullable ResourceLocation recentlyRecorded() {
        return recordedTicks > 0 ? recorded : null;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.isPaused()) return;
        previousProgress = progress;
        // As things were last tick, which is near enough for a fade
        previousPromptOpacity = promptOpacity;
        promptOpacity = prompting
                ? Math.min(1f, promptOpacity + 1f / PROMPT_FADE_IN_TICKS)
                : Math.max(0f, promptOpacity - 1f / PROMPT_FADE_OUT_TICKS);
        if (recordedTicks > 0) recordedTicks--;

        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null || !player.isScoping()) {
            reset();
            recorded = null;
            return;
        }

        Observation.Sighting nearest = Observation.sight(minecraft.level, player.getEyePosition(1f),
                player.getViewVector(1f), 0f, 1.0);

        // Looked away from what was just recorded, so it can be observed again
        if (recorded != null && (nearest == null || !nearest.id().equals(recorded))) recorded = null;
        if (nearest != null && nearest.id().equals(recorded)) {
            reset();
            return;
        }

        if (!OBSERVE.isDown()) {
            reset();
            prompting = nearest != null && nearest.largeEnough();
            return;
        }

        // Slipped off what was being observed: drain what's been done until it's gone, before taking up anything else
        if (target != null && (nearest == null || !nearest.id().equals(target)) && progress > 0) {
            drifting = true;
            book = Observation.Book.READY;
            tooFar = false;
            progress = Math.max(0, progress - DRIFT_DRAIN);
            if (progress == 0) reset();
            return;
        }
        if (nearest == null) {
            reset();
            return;
        }

        target = nearest.id();
        drifting = false;
        tooFar = !nearest.largeEnough();
        book = tooFar ? Observation.Book.READY : Observation.book(player);
        if (tooFar || book != Observation.Book.READY) {
            progress = 0;
            previousProgress = 0;
            return;
        }

        progress++;
        if (progress % CLICK_INTERVAL == 0 && progress < Observation.OBSERVE_TICKS) {
            float pitch = 0.8f + 0.8f * progress / Observation.OBSERVE_TICKS;
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_HAT.value(), pitch, 0.25f));
        }
        if (progress >= Observation.OBSERVE_TICKS) {
            GenesisNetwork.sendToServer(new ObservationCompletePacket(target));
            recorded = target;
            recordedTicks = RECORDED_TICKS;
            reset();
        }
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        reset();
        recorded = null;
        recordedTicks = 0;
    }

    @Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModEvents {
        private ModEvents() {
        }

        @SubscribeEvent
        public static void registerKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(OBSERVE);
        }
    }

    /// The player list is on the same key by default; it's hidden while observing instead of covering the sky
    @SubscribeEvent
    public static void onRenderGuiOverlay(RenderGuiOverlayEvent.Pre event) {
        if (!event.getOverlay().id().equals(VanillaGuiOverlay.PLAYER_LIST.id())) return;
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null && player.isScoping() && OBSERVE.isDown()) event.setCanceled(true);
    }

    private static void reset() {
        prompting = false;
        target = null;
        progress = 0;
        previousProgress = 0;
        drifting = false;
        book = Observation.Book.READY;
        tooFar = false;
    }
}
