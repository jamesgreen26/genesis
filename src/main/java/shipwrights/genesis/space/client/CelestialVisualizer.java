package shipwrights.genesis.space.client;

import com.google.common.base.Suppliers;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import org.joml.primitives.AABBdc;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.client.shading.CelestialShadowSet;
import shipwrights.genesis.util.CodecRegistry;
import shipwrights.genesis.util.MoreCodecs;
import shipwrights.genesis.space.client.components.AtmosphereComponent;
import shipwrights.genesis.space.client.components.ShadedCubeComponent;
import shipwrights.genesis.space.client.components.StarComponent;
import shipwrights.genesis.space.client.components.StarGlowComponent;
import shipwrights.genesis.space.client.components.TexturedRingComponent;
import shipwrights.genesis.util.ResourcePackRegistry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/// How a celestial looks, loaded from {@code assets/<namespace>/genesis/celestial/<path>.json}. Shares its id with
/// the {@link shipwrights.genesis.space.Celestial} it depicts.
///
/// @param drawShadows whether the shadows other celestials cast, and its own, are drawn on what its components draw
@EventBusSubscriber(modid = GenesisMod.MOD_ID, value = Dist.CLIENT)
public record CelestialVisualizer(List<Component> components, boolean drawShadows) {
    public interface Component {
        Map<ResourceLocation, MapCodec<? extends Component>> REGISTRY = new CodecRegistry<>();

        static void register(ResourceLocation type, MapCodec<? extends Component> codec) {
            REGISTRY.put(type, codec);
        }

        Codec<Component> DISPATCH_CODEC
                = ResourceLocation.CODEC.dispatchStable(Component::getType, REGISTRY::get);

        ResourceLocation getType();

        void render(CelestialRenderContext context);

        /// How far out from {@code celestial}'s centre this draws, in its local space and in the same units as its
        /// {@linkplain Celestial#size() size}, for finding what shadows could fall on it. Empty if nothing it draws is
        /// shadowed.
        default Optional<AABBdc> bounds(Celestial celestial) {
            return Optional.empty();
        }

        /// Whether this is drawn over the sky rather than behind it, so the sky brightens it instead of hiding it
        default boolean shinesThroughSky() {
            return false;
        }

        /// The textures this draws the celestial {@code celestialId} with, which aren't named in its JSON
        default List<TextureSlot> textures(ResourceLocation celestialId) {
            return List.of();
        }
    }

    private static final List<Runnable> TEXTURE_LISTENERS = new CopyOnWriteArrayList<>();

    /// Every texture the components draw the celestial {@code celestialId} with, once each
    public List<TextureSlot> textures(ResourceLocation celestialId) {
        Map<ResourceLocation, TextureSlot> slots = new LinkedHashMap<>();
        for (Component component : components) {
            for (TextureSlot slot : component.textures(celestialId)) slots.putIfAbsent(slot.location(), slot);
        }
        return List.copyOf(slots.values());
    }

    /// Runs {@code listener} whenever celestial textures are put in place or taken away other than by a resource
    /// reload, as editors do to preview them. For components that remember what textures there are.
    public static void onTexturesChanged(Runnable listener) {
        TEXTURE_LISTENERS.add(listener);
    }

    /// Tells {@linkplain #onTexturesChanged listeners} that celestial textures have been put in place or taken away
    public static void texturesChanged() {
        TEXTURE_LISTENERS.forEach(Runnable::run);
    }

    public void render(CelestialRenderContext context, Predicate<Component> filter) {
        // Shared by every component, and only worked out if one of them draws shadows. Around all the components,
        // whether or not they're drawn now, so their shadows are the same whichever pass draws them.
        CelestialRenderContext withShadows = drawShadows
                ? context.withShadows(Suppliers.memoize(() -> CelestialShadowSet.compute(
                        context.celestials(), context.toRender(), context.time(), components)))
                : context;
        for (var component : components()) {
            if (filter.test(component)) component.render(withShadows);
        }
    }

    public static final Codec<CelestialVisualizer> CODEC = RecordCodecBuilder.create(instance ->
            instance.group(
                    Component.DISPATCH_CODEC.listOf().fieldOf("components").forGetter(CelestialVisualizer::components),
                    MoreCodecs.strictOptionalField(MoreCodecs.bool(true), "drawShadows", true)
                            .forGetter(CelestialVisualizer::drawShadows)
            ).apply(instance, CelestialVisualizer::new)
    );

    public static final ResourceKey<Registry<CelestialVisualizer>> REGISTRY_KEY
            = ResourceKey.createRegistryKey(GenesisMod.id("celestial"));

    // Must come after CODEC, which it captures during static initialization
    public static final ResourcePackRegistry<CelestialVisualizer> REGISTRY = new ResourcePackRegistry<>(REGISTRY_KEY, CODEC);

    @SubscribeEvent
    public static void registerResourcePackRegistries(RegisterClientReloadListenersEvent event) {
        Component.register(AtmosphereComponent.TYPE, AtmosphereComponent.CODEC);
        Component.register(ShadedCubeComponent.TYPE, ShadedCubeComponent.CODEC);
        Component.register(StarComponent.TYPE, StarComponent.CODEC);
        Component.register(StarGlowComponent.TYPE, StarGlowComponent.CODEC);
        Component.register(TexturedRingComponent.TYPE, TexturedRingComponent.CODEC);

        event.registerReloadListener(REGISTRY);
    }
}
