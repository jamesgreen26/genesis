package shipwrights.genesis.space.client.map.editor;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import shipwrights.genesis.space.client.TextureSlot;
import shipwrights.genesis.space.client.texture.PlanetTextureSettings;
import shipwrights.genesis.space.client.texture.RingTextureSettings;
import shipwrights.genesis.space.client.texture.TextureGenerator;
import shipwrights.genesis.space.client.texture.TextureGeneratorSettings;
import shipwrights.genesis.space.client.texture.TextureGeneratorSettings.Group;
import shipwrights.genesis.space.client.texture.TextureGeneratorSettings.Kind;
import shipwrights.genesis.space.client.texture.TextureGeneratorSettings.NoiseType;
import shipwrights.genesis.util.MoreCodecs;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleConsumer;

/// The rows under a texture that can be {@linkplain TextureGenerator generated}, for making it from noise and a
/// palette rather than a PNG: its size and seed, the kind of noise it's from, how its two main palettes are blended,
/// how noisy, blocky and dithered it is, and its colours.
///
/// Opening the rows makes the texture straight away, and from then on, while they're open, every change makes it
/// afresh, so the celestial on the map changes as the settings do.
///
/// Textures are made off the render thread, one at a time: changes made meanwhile wait, and only the last of them is
/// made. Changing only colours reuses the last layout, so is quick enough to follow a colour being dragged.
final class TextureGeneratorForm {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int COLOR_ROW_DEPTH = 2;

    /// Told each texture made, on the render thread
    interface Generated {
        void accept(ResourceLocation location, byte[] png, TextureGeneratorSettings settings);
    }

    private final Minecraft minecraft = Minecraft.getInstance();
    private final CelestialProject project;
    private final SuggestionPopup popup;
    private final Generated onGenerated;

    /// The texture whose rows are showing, if any: only one at a time
    @Nullable
    private ResourceLocation open;
    /// The settings being edited for each texture, once its rows have been shown
    private final Map<ResourceLocation, TextureGeneratorSettings> editing = new HashMap<>();
    /// The textures that are made afresh whenever their settings change, having been generated
    private final Set<ResourceLocation> live = new HashSet<>();

    private boolean running;
    @Nullable
    private Request pending;
    /// The last layout made, kept to paint in other colours. Only used by the task making a texture, of which there's
    /// only ever one at a time.
    @Nullable
    private volatile TextureGenerator.Layout lastLayout;
    /// Counts the times generating's been stopped, so textures that were being made then aren't put in place
    private int stops;

    private record Request(ResourceLocation location, TextureGeneratorSettings settings) {}

    TextureGeneratorForm(CelestialProject project, SuggestionPopup popup, Generated onGenerated) {
        this.project = project;
        this.popup = popup;
        this.onGenerated = onGenerated;
    }

    boolean isOpen(ResourceLocation location) {
        return location.equals(open);
    }

    /// Shows the rows for {@code slot}, which has to be {@linkplain TextureSlot#generatable generatable}, and makes its
    /// texture, hiding any others, or hides them if they're showing
    void toggle(TextureSlot slot) {
        ResourceLocation location = slot.location();
        if (isOpen(location)) {
            open = null;
            live.remove(location);
        } else {
            if (open != null) live.remove(open);
            open = location;
            live.add(location);
            request(new Request(location, settings(slot)));
        }
    }

    /// Stops making the texture at {@code location} afresh, as when another's put in its place
    void stopLive(ResourceLocation location) {
        live.remove(location);
        if (pending != null && pending.location().equals(location)) pending = null;
    }

    /// Stops making any texture, and drops those being made, as when the editor's closed
    void stopAll() {
        live.clear();
        pending = null;
        stops++;
    }

    /// Hides the rows, stops making any texture, and forgets the settings being edited, so they're read afresh from the
    /// project, as when it's been put back as it was
    void reset() {
        stopAll();
        open = null;
        editing.clear();
    }

    /// The settings being edited for {@code slot}: those it was last generated with, or else the defaults for its kind
    /// of texture, with a seed of its own
    TextureGeneratorSettings settings(TextureSlot slot) {
        Kind kind = Objects.requireNonNull(slot.generator(), "Not generatable");
        TextureGeneratorSettings settings = editing.get(slot.location());
        if (settings != null && settings.kind() == kind) return settings;
        TextureGeneratorSettings saved = project.generators().get(slot.location());
        settings = saved != null && saved.kind() == kind
                ? saved : kind.defaults().withSeed(ThreadLocalRandom.current().nextInt(1_000_000));
        editing.put(slot.location(), settings);
        return settings;
    }

    /// The settings being edited for {@code location}, once {@link #settings(TextureSlot)} has found them
    private TextureGeneratorSettings settings(ResourceLocation location) {
        return Objects.requireNonNull(editing.get(location));
    }

    /// Takes {@code settings} for {@code location}, making its texture afresh if it's live
    ///
    /// @param reshape whether the rows have to be made afresh, as for a different number of colours
    private void change(ResourceLocation location, TextureGeneratorSettings settings, boolean reshape, Runnable rebuild) {
        editing.put(location, settings);
        if (live.contains(location)) request(new Request(location, settings));
        if (reshape) rebuild.run();
    }

    private void request(Request request) {
        if (running) {
            pending = request;
        } else {
            start(request);
        }
    }

    private void start(Request request) {
        running = true;
        int startedAt = stops;
        TextureGeneratorSettings settings = request.settings();
        CompletableFuture.supplyAsync(() -> {
            TextureGenerator.Layout layout = lastLayout;
            if (layout == null || !layout.settings().sameLayout(settings)) {
                layout = TextureGenerator.layout(settings);
                lastLayout = layout;
            }
            return TextureGenerator.png(layout.width(), layout.height(), layout.paint(settings), settings.transparent());
        }, Util.backgroundExecutor()).whenCompleteAsync((png, error) -> {
            running = false;
            if (error != null) {
                LOGGER.error("Couldn't generate texture {}", request.location(), error);
            } else if (startedAt == stops && live.contains(request.location())) {
                onGenerated.accept(request.location(), png, settings);
            }
            Request next = pending;
            pending = null;
            if (next != null) start(next);
        }, minecraft);
    }

    // Rows

    /// The rows for {@code slot}'s texture, which has to be {@linkplain TextureSlot#generatable generatable}
    ///
    /// @param rebuild makes the form's rows afresh, as when what they show changes
    List<FormList.Row> rows(Font font, TextureSlot slot, Runnable rebuild) {
        List<FormList.Row> rows = new ArrayList<>();
        ResourceLocation location = slot.location();
        TextureGeneratorSettings settings = settings(slot);
        String key = "generator." + location + ".";

        rows.add(sizeRow(font, location, settings, rebuild).keyed(key + "size"));

        EditBox seedBox = new EditBox(font, 0, 0, 72, 16, Component.translatable("genesis.editor.generator.seed"));
        seedBox.setMaxLength(32);
        seedBox.setValue(Long.toString(settings.seed()));
        seedBox.setTooltip(Tooltip.create(Component.translatable("genesis.editor.generator.seed.tooltip")));
        seedBox.setResponder(text -> {
            long seed = parseSeed(text);
            if (seed != settings(location).seed()) change(location, settings(location).withSeed(seed), false, rebuild);
        });
        Button reroll = Button.builder(Component.literal("↻"),
                        button -> seedBox.setValue(Integer.toString(ThreadLocalRandom.current().nextInt(1_000_000))))
                .size(16, 16)
                .tooltip(Tooltip.create(Component.translatable("genesis.editor.generator.reroll")))
                .build();
        rows.add(new FormList.Row(font, Component.translatable("genesis.editor.generator.seed"), 1, null, List.of(seedBox, reroll))
                .keyed(key + "seed"));

        String noiseKey = "genesis.editor.generator.noise." + settings.noise().getSerializedName();
        Button noiseButton = Button.builder(Component.translatable(noiseKey),
                        button -> {
                            // Shift goes back through them, as there are enough that going round is a way
                            NoiseType[] types = NoiseType.values();
                            int step = Screen.hasShiftDown() ? types.length - 1 : 1;
                            NoiseType next = types[(settings(location).noise().ordinal() + step) % types.length];
                            change(location, settings(location).withNoise(next), true, rebuild);
                        })
                .size(90, 16)
                .tooltip(Tooltip.create(Component.translatable("genesis.editor.generator.noise.tooltip",
                        Component.translatable(noiseKey + ".tooltip"))))
                .build();
        rows.add(new FormList.Row(font, Component.translatable("genesis.editor.generator.noise"), 1, null, List.of(noiseButton))
                .keyed(key + "noise"));

        Slider blend = new Slider(90, settings.blend(), "genesis.editor.generator.blend.value",
                value -> change(location, settings(location).withBlend(value), false, rebuild));
        blend.setTooltip(Tooltip.create(Component.translatable("genesis.editor.generator.blend.tooltip")));
        rows.add(new FormList.Row(font, Component.translatable("genesis.editor.generator.blend"), 1, null, List.of(blend))
                .keyed(key + "blend"));

        Slider noisiness = new Slider(90, settings.noisiness(), "genesis.editor.generator.noisiness.value",
                value -> change(location, settings(location).withNoisiness(value), false, rebuild));
        noisiness.setTooltip(Tooltip.create(Component.translatable("genesis.editor.generator.noisiness.tooltip")));
        rows.add(new FormList.Row(font, Component.translatable("genesis.editor.generator.noisiness"), 1, null, List.of(noisiness))
                .keyed(key + "noisiness"));

        if (settings instanceof RingTextureSettings ring) {
            Slider streaking = new Slider(90, ring.streaking(), "genesis.editor.generator.streaking.value",
                    value -> change(location, ((RingTextureSettings) settings(location)).withStreaking(value), false, rebuild));
            streaking.setTooltip(Tooltip.create(Component.translatable("genesis.editor.generator.streaking.tooltip")));
            rows.add(new FormList.Row(font, Component.translatable("genesis.editor.generator.streaking"), 1, null, List.of(streaking))
                    .keyed(key + "streaking"));

            Slider edgeBias = new Slider(90, ring.edgeBias(), "genesis.editor.generator.edge_bias.value",
                    value -> change(location, ((RingTextureSettings) settings(location)).withEdgeBias(value), false, rebuild));
            edgeBias.setTooltip(Tooltip.create(Component.translatable("genesis.editor.generator.edge_bias.tooltip")));
            rows.add(new FormList.Row(font, Component.translatable("genesis.editor.generator.edge_bias"), 1, null, List.of(edgeBias))
                    .keyed(key + "edge_bias"));
        }

        Slider blockiness = new Slider(90, settings.blockiness(), "genesis.editor.generator.blockiness.value",
                value -> change(location, settings(location).withBlockiness(value), false, rebuild));
        blockiness.setTooltip(Tooltip.create(Component.translatable("genesis.editor.generator.blockiness.tooltip")));
        rows.add(new FormList.Row(font, Component.translatable("genesis.editor.generator.blockiness"), 1, null, List.of(blockiness))
                .keyed(key + "blockiness"));

        Slider spread = new Slider(90, settings.ditherSpread(), "genesis.editor.generator.dither_spread.value",
                value -> change(location, settings(location).withDitherSpread(value), false, rebuild));
        spread.setTooltip(Tooltip.create(Component.translatable("genesis.editor.generator.dither_spread.tooltip")));
        rows.add(new FormList.Row(font, Component.translatable("genesis.editor.generator.dither_spread"), 1, null, List.of(spread))
                .keyed(key + "dither_spread"));

        Slider coverage = new Slider(90, settings.ditherCoverage(), "genesis.editor.generator.dither_coverage.value",
                value -> change(location, settings(location).withDitherCoverage(value), false, rebuild));
        coverage.setTooltip(Tooltip.create(Component.translatable("genesis.editor.generator.dither_coverage.tooltip")));
        rows.add(new FormList.Row(font, Component.translatable("genesis.editor.generator.dither_coverage"), 1, null, List.of(coverage))
                .keyed(key + "dither_coverage"));

        for (Group group : settings.groups()) rows.addAll(colorRows(font, location, settings, group, key, rebuild));

        return rows;
    }

    /// A button going through the sizes {@code settings}' kind of texture comes in
    private FormList.Row sizeRow(Font font, ResourceLocation location, TextureGeneratorSettings settings, Runnable rebuild) {
        Button button;
        if (settings instanceof PlanetTextureSettings planet) {
            button = Button.builder(
                            Component.translatable("genesis.editor.generator.size.value", planet.faceSize()),
                            pressed -> {
                                PlanetTextureSettings current = (PlanetTextureSettings) settings(location);
                                int size = next(PlanetTextureSettings.FACE_SIZES, current.faceSize());
                                change(location, current.withFaceSize(size), true, rebuild);
                            })
                    .tooltip(Tooltip.create(Component.translatable("genesis.editor.generator.size.tooltip",
                            planet.faceSize(), planet.width(), planet.height())))
                    .size(90, 16)
                    .build();
        } else {
            RingTextureSettings ring = (RingTextureSettings) settings;
            button = Button.builder(
                            Component.translatable("genesis.editor.generator.size.value", ring.size()),
                            pressed -> {
                                RingTextureSettings current = (RingTextureSettings) settings(location);
                                change(location, current.withSize(next(RingTextureSettings.SIZES, current.size())), true, rebuild);
                            })
                    .tooltip(Tooltip.create(Component.translatable("genesis.editor.generator.ring_size.tooltip", ring.size())))
                    .size(90, 16)
                    .build();
        }
        Component label = Component.translatable(settings instanceof RingTextureSettings
                ? "genesis.editor.generator.ring_size" : "genesis.editor.generator.size");
        return new FormList.Row(font, label, 1, null, List.of(button));
    }

    /// The size after {@code size} in {@code sizes}, going round to the first after the last
    private static int next(List<Integer> sizes, int size) {
        return sizes.get((sizes.indexOf(size) + 1) % sizes.size());
    }

    /// A heading for {@code group}, with buttons to add and remove colours, then a box for each of its colours
    private List<FormList.Row> colorRows(Font font, ResourceLocation location, TextureGeneratorSettings settings,
                                         Group group, String key, Runnable rebuild) {
        List<FormList.Row> rows = new ArrayList<>();
        List<Integer> colors = settings.colors(group);

        Button add = Button.builder(Component.literal("+"), button -> {
                    List<Integer> changed = new ArrayList<>(settings(location).colors(group));
                    changed.add(changed.isEmpty() ? firstColor(settings(location).kind(), group) : changed.get(changed.size() - 1));
                    change(location, settings(location).withColors(group, changed), true, rebuild);
                })
                .size(16, 16)
                .tooltip(Tooltip.create(Component.translatable("genesis.editor.generator.add")))
                .build();
        add.active = colors.size() < TextureGeneratorSettings.MAX_COLORS;
        Button remove = Button.builder(Component.literal("−"), button -> {
                    List<Integer> changed = new ArrayList<>(settings(location).colors(group));
                    if (changed.isEmpty()) return;
                    changed.remove(changed.size() - 1);
                    change(location, settings(location).withColors(group, changed), true, rebuild);
                })
                .size(16, 16)
                .tooltip(Tooltip.create(Component.translatable("genesis.editor.generator.remove")))
                .build();
        remove.active = colors.size() > group.minColors();

        String groupKey = "genesis.editor.generator.group." + group.getSerializedName();
        rows.add(new FormList.Row(font, Component.translatable(groupKey), 1, null, List.of(add, remove))
                .keyed(key + group.getSerializedName()));
        for (int i = 0; i < colors.size(); i++) {
            int index = i;
            Component label = Component.translatable("genesis.editor.generator.color", i + 1);
            ArgumentBox box = new ArgumentBox(font, new FieldArgument.ColorArgument(), popup,
                    new JsonPrimitive(MoreCodecs.hexColor(colors.get(i))), value -> {
                OptionalInt color = colorOf(value);
                if (color.isPresent()) {
                    // Keeping its opacity, which isn't typed
                    TextureGeneratorSettings current = settings(location);
                    int alpha = current.colors(group).get(index) & 0xFF000000;
                    change(location, current.withColor(group, index, alpha | color.getAsInt()), false, rebuild);
                }
            }, label);
            List<AbstractWidget> widgets = new ArrayList<>(List.of(box));
            if (settings.transparent()) {
                Slider opacity = new Slider(48, (colors.get(i) >>> 24) / 255.0, "genesis.editor.generator.opacity.value",
                        value -> {
                            TextureGeneratorSettings current = settings(location);
                            int rgb = current.colors(group).get(index) & 0xFFFFFF;
                            change(location, current.withColor(group, index, (int) Math.round(value * 255) << 24 | rgb), false, rebuild);
                        });
                opacity.setTooltip(Tooltip.create(Component.translatable("genesis.editor.generator.opacity.tooltip")));
                widgets.add(opacity);
            }
            rows.add(new FormList.Row(font, label, COLOR_ROW_DEPTH, null, widgets)
                    .keyed(key + group.getSerializedName() + "." + i));
        }
        return rows;
    }

    /// The colour a group with none starts from: the defaults' first, or opaque white
    private static int firstColor(Kind kind, Group group) {
        TextureGeneratorSettings defaults = kind.defaults();
        List<Integer> colors = defaults.colors(group);
        if (!colors.isEmpty()) return colors.get(0);
        return defaults.transparent() ? 0xFFFFFFFF : 0xFFFFFF;
    }

    private static OptionalInt colorOf(JsonElement json) {
        if (!json.isJsonPrimitive()) return OptionalInt.empty();
        return FieldArgument.ColorArgument.parseColor(json.getAsString());
    }

    /// A seed typed as a number, or failing that, as words, which stand for the number they hash to
    static long parseSeed(String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return 0;
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException e) {
            return trimmed.hashCode();
        }
    }

    /// A slider from 0 to 1, shown as a percentage
    private static final class Slider extends AbstractSliderButton {
        private final String messageKey;
        private final DoubleConsumer onChange;

        Slider(int width, double value, String messageKey, DoubleConsumer onChange) {
            super(0, 0, width, 16, Component.empty(), value);
            this.messageKey = messageKey;
            this.onChange = onChange;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.translatable(messageKey, Math.round(value * 100)));
        }

        @Override
        protected void applyValue() {
            onChange.accept(value);
        }
    }
}
