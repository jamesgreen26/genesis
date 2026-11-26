package shipwrights.genesis.space.client.texture;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The {@linkplain TextureGeneratorSettings settings} {@link TextureGenerator} makes a ring's texture from: a square
/// slice of the ring, its outer edge at the top and its inner edge at the bottom, that tiles from side to side, as the
/// ring repeats it along its length. Its colours can be partly or wholly transparent, so the ring can have gaps, or
/// parts that are only faint.
///
/// @param size      pixels across the texture, and down it
/// @param streaking how drawn out shapes are along the ring, from 0 to 1: always into bands running around it, and at
///                  1 twice as drawn out as at 0
/// @param edgeBias  how much the top and bottom edges, the ring's outer and inner edges, are pushed towards the start
///                  of the first palette, from 0 to 1: at 0 not at all, and at 1 so the very edges are mostly its first
///                  colour, less so further in, and not at all halfway between them
/// @param palette   the colours of each {@link Group}, as {@code 0xAARRGGBB}, in order
public record RingTextureSettings(int size, long seed, NoiseType noise, double blend, double noisiness,
                                  double streaking, double edgeBias, double blockiness, double ditherSpread, double ditherCoverage,
                                  Map<Group, List<Integer>> palette) implements TextureGeneratorSettings {
    public static final List<Integer> SIZES = List.of(16, 32, 64, 128, 256);
    public static final int DEFAULT_SIZE = 64;
    /// The groups a ring has colours for: only its two main palettes, its bands being all there is to it
    public static final List<Group> GROUPS = List.of(Group.FIRST, Group.SECOND);

    /// Dusty and banded: a gap and fainter bands in the first palette, and the opaque body of the ring in the second
    public static final RingTextureSettings DEFAULT = new RingTextureSettings(DEFAULT_SIZE, 0, NoiseType.PERLIN, 0.4,
            0.4, 0, 0.5, 0.25, 0.5, 0.75,
            Map.of(Group.FIRST, List.of(0x00000000, 0x508C8478, 0xA09C9385),
                    Group.SECOND, List.of(0xFFA89E89, 0xFFB3A994, 0xFFC4BBA6, 0xFFD3CBB8)));

    private static final Pattern HEX_COLOR = Pattern.compile("#?([0-9a-fA-F]{6})([0-9a-fA-F]{2})?");

    /// A colour, packed as {@code 0xAARRGGBB}, written as {@code #RRGGBBAA}, or {@code #RRGGBB} when it's opaque
    private static final Codec<Integer> ARGB = Codec.STRING.comapFlatMap(text -> {
        Matcher matcher = HEX_COLOR.matcher(text);
        if (!matcher.matches()) {
            return DataResult.error(() -> "Expected a colour as #RRGGBB or #RRGGBBAA, got \"" + text + "\"");
        }
        int alpha = matcher.group(2) == null ? 0xFF : HexFormat.fromHexDigits(matcher.group(2));
        return DataResult.success(alpha << 24 | HexFormat.fromHexDigits(matcher.group(1)));
    }, color -> {
        String rgb = String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF);
        int alpha = color >>> 24;
        return alpha == 0xFF ? rgb : rgb + String.format(Locale.ROOT, "%02X", alpha);
    });

    public static final Codec<RingTextureSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.intRange(8, 1024).optionalFieldOf("size", DEFAULT_SIZE).forGetter(RingTextureSettings::size),
            Codec.LONG.optionalFieldOf("seed", 0L).forGetter(RingTextureSettings::seed),
            NoiseType.CODEC.optionalFieldOf("noise", DEFAULT.noise).forGetter(RingTextureSettings::noise),
            Codec.doubleRange(0, 1).optionalFieldOf("blend", DEFAULT.blend).forGetter(RingTextureSettings::blend),
            Codec.doubleRange(0, 1).optionalFieldOf("noisiness", DEFAULT.noisiness).forGetter(RingTextureSettings::noisiness),
            Codec.doubleRange(0, 1).optionalFieldOf("streaking", DEFAULT.streaking).forGetter(RingTextureSettings::streaking),
            // None for rings saved before there was any
            Codec.doubleRange(0, 1).optionalFieldOf("edge_bias", 0.0).forGetter(RingTextureSettings::edgeBias),
            Codec.doubleRange(0, 1).optionalFieldOf("blockiness", DEFAULT.blockiness).forGetter(RingTextureSettings::blockiness),
            Codec.doubleRange(0, 1).optionalFieldOf("dither_spread", DEFAULT.ditherSpread).forGetter(RingTextureSettings::ditherSpread),
            Codec.doubleRange(0, 1).optionalFieldOf("dither_coverage", DEFAULT.ditherCoverage).forGetter(RingTextureSettings::ditherCoverage),
            Codec.unboundedMap(Group.CODEC, ARGB.listOf()).fieldOf("palette").forGetter(RingTextureSettings::palette)
    ).apply(instance, RingTextureSettings::new));

    public RingTextureSettings {
        EnumMap<Group, List<Integer>> copy = new EnumMap<>(Group.class);
        // Only the groups it has
        for (Group group : Group.values()) {
            copy.put(group, GROUPS.contains(group) ? List.copyOf(palette.getOrDefault(group, List.of())) : List.of());
        }
        // In the groups' order, so they're saved in it
        palette = Collections.unmodifiableMap(copy);
    }

    @Override
    public Kind kind() {
        return Kind.RING;
    }

    @Override
    public int width() {
        return size;
    }

    @Override
    public int height() {
        return size;
    }

    @Override
    public List<Group> groups() {
        return GROUPS;
    }

    @Override
    public List<Integer> colors(Group group) {
        return palette.get(group);
    }

    @Override
    public boolean transparent() {
        return true;
    }

    @Override
    public boolean sameLayout(TextureGeneratorSettings other) {
        return TextureGeneratorSettings.super.sameLayout(other)
                && other instanceof RingTextureSettings ring && ring.streaking == streaking && ring.edgeBias == edgeBias;
    }

    @Override
    public RingTextureSettings withColors(Group group, List<Integer> colors) {
        Map<Group, List<Integer>> changed = new EnumMap<>(palette);
        changed.put(group, colors);
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, changed);
    }

    @Override
    public RingTextureSettings withColor(Group group, int index, int color) {
        List<Integer> colors = new ArrayList<>(colors(group));
        colors.set(index, color);
        return withColors(group, colors);
    }

    public RingTextureSettings withSize(int size) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public RingTextureSettings withSeed(long seed) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public RingTextureSettings withNoise(NoiseType noise) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public RingTextureSettings withBlend(double blend) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public RingTextureSettings withNoisiness(double noisiness) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }

    public RingTextureSettings withStreaking(double streaking) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }

    public RingTextureSettings withEdgeBias(double edgeBias) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public RingTextureSettings withBlockiness(double blockiness) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public RingTextureSettings withDitherSpread(double ditherSpread) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public RingTextureSettings withDitherCoverage(double ditherCoverage) {
        return new RingTextureSettings(size, seed, noise, blend, noisiness, streaking, edgeBias, blockiness, ditherSpread, ditherCoverage, palette);
    }
}
