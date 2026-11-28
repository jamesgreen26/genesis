package shipwrights.genesis.space.client.texture;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import net.minecraft.util.StringRepresentable;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Locale;

/// What {@link TextureGenerator} makes a texture from: how big, its seed, the noise its shapes come from, how its two
/// main palettes are blended, how noisy, blocky and dithered it is, and its colours.
///
/// The texture has a height everywhere, from {@linkplain NoiseType noise}. The lowest of it is drawn in the
/// {@linkplain Group#FIRST first} palette and the rest in the {@linkplain Group#SECOND second}, each palette's colours
/// spread over its share from low to high.
public sealed interface TextureGeneratorSettings permits PlanetTextureSettings, RingTextureSettings {
    /// The most colours a group can have
    int MAX_COLORS = 12;

    /// Saved with a {@code type} saying which kind it is, or none for a planet, as they were before there were others
    Codec<TextureGeneratorSettings> CODEC = new Codec<>() {
        @Override
        public <T> DataResult<Pair<TextureGeneratorSettings, T>> decode(DynamicOps<T> ops, T input) {
            DataResult<Kind> kind = ops.get(input, "type").result()
                    .map(type -> Kind.CODEC.parse(ops, type))
                    .orElse(DataResult.success(Kind.PLANET));
            return kind.flatMap(k -> switch (k) {
                case PLANET -> PlanetTextureSettings.CODEC.decode(ops, input).map(p -> p.mapFirst(s -> s));
                case RING -> RingTextureSettings.CODEC.decode(ops, input).map(p -> p.mapFirst(s -> s));
            });
        }

        @Override
        public <T> DataResult<T> encode(TextureGeneratorSettings input, DynamicOps<T> ops, T prefix) {
            DataResult<T> encoded;
            if (input instanceof PlanetTextureSettings planet) {
                encoded = PlanetTextureSettings.CODEC.encode(planet, ops, prefix);
            } else {
                RingTextureSettings ring = (RingTextureSettings) input;
                encoded = RingTextureSettings.CODEC.encode(ring, ops, prefix);
            }
            return encoded.flatMap(map -> ops.mergeToMap(map, ops.createString("type"),
                    ops.createString(input.kind().getSerializedName())));
        }
    };

    Kind kind();

    long seed();

    /// The kind of noise the height comes from, which decides the character of its shapes
    NoiseType noise();

    /// How much of the texture is drawn in the first palette rather than the second, from 0 to 1
    double blend();

    /// How much fine detail there is, from 0 to 1: at 0 broad, smooth shapes; at 1 busy, mottled ones
    double noisiness();

    /// How big the blocks shapes are snapped to are, from 0 to 1: at 0 there are none, and shapes are smooth; at 1
    /// they're twice as big as halfway
    double blockiness();

    /// How wide the dithered transition between colours is, from 0 to 1: at 0 there's none
    double ditherSpread();

    /// How much of the edges between colours are dithered, from 0 to 1, in stretches picked by noise
    double ditherCoverage();

    /// Pixels across the whole texture
    int width();

    int height();

    /// The groups of colours it has: not every kind of texture has a use for every group
    List<Group> groups();

    /// The colours of {@code group}, in order, as {@link #argb} reads them; none for a group it doesn't have
    List<Integer> colors(Group group);

    /// Whether its colours have alpha, as {@code 0xAARRGGBB}, rather than being opaque, as {@code 0xRRGGBB}
    boolean transparent();

    /// {@code color}, one of its colours, as {@code 0xAARRGGBB}
    default int argb(int color) {
        return transparent() ? color : 0xFF000000 | color;
    }

    TextureGeneratorSettings withSeed(long seed);

    TextureGeneratorSettings withNoise(NoiseType noise);

    TextureGeneratorSettings withBlend(double blend);

    TextureGeneratorSettings withNoisiness(double noisiness);

    TextureGeneratorSettings withBlockiness(double blockiness);

    TextureGeneratorSettings withDitherSpread(double ditherSpread);

    TextureGeneratorSettings withDitherCoverage(double ditherCoverage);

    TextureGeneratorSettings withColors(Group group, List<Integer> colors);

    /// With colour {@code index} of {@code group} as {@code color}, as {@link #argb} reads it
    TextureGeneratorSettings withColor(Group group, int index, int color);

    /// Whether {@code other} is laid out the same, only in other colours, so can be drawn from the same
    /// {@link TextureGenerator.Layout}. Kinds with settings of their own check those too.
    default boolean sameLayout(TextureGeneratorSettings other) {
        if (kind() != other.kind() || width() != other.width() || height() != other.height() || seed() != other.seed()
                || noise() != other.noise() || blend() != other.blend() || noisiness() != other.noisiness()
                || blockiness() != other.blockiness() || ditherSpread() != other.ditherSpread()
                || ditherCoverage() != other.ditherCoverage()) {
            return false;
        }
        for (Group group : Group.values()) {
            if (colors(group).size() != other.colors(group).size()) return false;
        }
        return true;
    }

    /// What a generated texture's for, which decides how it's laid out
    enum Kind implements StringRepresentable {
        /// A planet drawn as a cube, its six faces laid out as {@link shipwrights.genesis.space.client.CubeFace} has
        /// them
        PLANET,
        /// A square slice of a ring, its outer edge at the top and its inner edge at the bottom, repeated along the
        /// ring, so it tiles from side to side
        RING;

        public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);

        /// The settings a texture of this kind starts from, before it's been changed
        public TextureGeneratorSettings defaults() {
            return switch (this) {
                case PLANET -> PlanetTextureSettings.DEFAULT;
                case RING -> RingTextureSettings.DEFAULT;
            };
        }

        @Override
        public @NotNull String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /// The kinds of noise a texture's height can come from, each named for its noise rather than for what it might
    /// look like, as any of them can be drawn in any colours
    enum NoiseType implements StringRepresentable {
        /// Perlin's gradient noise, in octaves: smooth, rolling shapes with wandering outlines
        PERLIN,
        /// Ridged multifractal noise: sharp, branching ridges, with smoother ground between them
        RIDGED,
        /// Billow noise, the absolute value of gradient noise in octaves: puffy, rounded lumps with creases between
        BILLOW,
        /// Worley's cellular noise, the distance to the nearest of points scattered about: round cells, low in their
        /// middles and rising to where they meet
        WORLEY,
        /// Voronoi cells, each one height throughout: flat, angular facets
        VORONOI,
        /// Gradient noise with its domain warped by more of the same: swirls and folds
        WARPED,
        /// Gradient noise stretched along the axis through a planet's poles, or across a ring: streaks running
        /// around them
        STRETCHED;

        public static final Codec<NoiseType> CODEC = StringRepresentable.fromEnum(NoiseType::values);

        @Override
        public @NotNull String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /// A set of colours with one part to play
    enum Group implements StringRepresentable {
        /// The lowest of the texture, from low to high
        FIRST(1),
        /// The rest of the texture, from low to high
        SECOND(1),
        /// Drawn in places instead of the second palette, from low to high; none for none
        PATCHES(0),
        /// Around a planet's poles, from their edge to their middle; none for none
        POLES(0),
        /// Specks scattered about; none for none
        SPECKS(0);

        public static final Codec<Group> CODEC = StringRepresentable.fromEnum(Group::values);
        private final int minColors;

        Group(int minColors) {
            this.minColors = minColors;
        }

        /// The fewest colours it can have
        public int minColors() {
            return minColors;
        }

        @Override
        public @NotNull String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
