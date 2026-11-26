package shipwrights.genesis.space.client.texture;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import shipwrights.genesis.util.MoreCodecs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/// The {@linkplain TextureGeneratorSettings settings} {@link TextureGenerator} makes a planet's surface from, drawn as
/// a cube laid out as {@link shipwrights.genesis.space.client.CubeFace} has it, with opaque colours.
///
/// @param faceSize pixels across each face, so the texture's three times that wide and twice that high
/// @param palette  the colours of each {@link Group}, as {@code 0xRRGGBB}, in order
public record PlanetTextureSettings(int faceSize, long seed, NoiseType noise, double blend, double noisiness, double blockiness,
                                    double ditherSpread, double ditherCoverage,
                                    Map<Group, List<Integer>> palette) implements TextureGeneratorSettings {
    public static final List<Integer> FACE_SIZES = List.of(32, 64, 128, 256);
    public static final int DEFAULT_FACE_SIZE = 128;

    /// Grey and cratered, as the moon: its darker greys in the first palette and its lighter in the second
    public static final PlanetTextureSettings DEFAULT = new PlanetTextureSettings(DEFAULT_FACE_SIZE, 0, NoiseType.PERLIN, 0.45, 0.5, 0.5, 0.5, 0.75,
            Map.of(Group.FIRST, List.of(0x27272E, 0x303038, 0x464852),
                    Group.SECOND, List.of(0x5E606F, 0x6E7081, 0x797C8F, 0x9698A7),
                    Group.SPECKS, List.of(0x66746B)));

    public static final Codec<PlanetTextureSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.intRange(8, 1024).optionalFieldOf("face_size", DEFAULT_FACE_SIZE).forGetter(PlanetTextureSettings::faceSize),
            Codec.LONG.optionalFieldOf("seed", 0L).forGetter(PlanetTextureSettings::seed),
            NoiseType.CODEC.optionalFieldOf("noise", DEFAULT.noise).forGetter(PlanetTextureSettings::noise),
            Codec.doubleRange(0, 1).optionalFieldOf("blend", DEFAULT.blend).forGetter(PlanetTextureSettings::blend),
            Codec.doubleRange(0, 1).optionalFieldOf("noisiness", DEFAULT.noisiness).forGetter(PlanetTextureSettings::noisiness),
            Codec.doubleRange(0, 1).optionalFieldOf("blockiness", DEFAULT.blockiness).forGetter(PlanetTextureSettings::blockiness),
            Codec.doubleRange(0, 1).optionalFieldOf("dither_spread", DEFAULT.ditherSpread).forGetter(PlanetTextureSettings::ditherSpread),
            Codec.doubleRange(0, 1).optionalFieldOf("dither_coverage", DEFAULT.ditherCoverage).forGetter(PlanetTextureSettings::ditherCoverage),
            Codec.unboundedMap(Group.CODEC, MoreCodecs.RGB.listOf()).fieldOf("palette").forGetter(PlanetTextureSettings::palette)
    ).apply(instance, PlanetTextureSettings::new));

    public PlanetTextureSettings {
        EnumMap<Group, List<Integer>> copy = new EnumMap<>(Group.class);
        for (Group group : Group.values()) copy.put(group, List.copyOf(palette.getOrDefault(group, List.of())));
        // In the groups' order, so they're saved in it
        palette = Collections.unmodifiableMap(copy);
    }

    @Override
    public Kind kind() {
        return Kind.PLANET;
    }

    @Override
    public List<Group> groups() {
        return List.of(Group.values());
    }

    @Override
    public List<Integer> colors(Group group) {
        return palette.get(group);
    }

    @Override
    public boolean transparent() {
        return false;
    }

    @Override
    public PlanetTextureSettings withColors(Group group, List<Integer> colors) {
        Map<Group, List<Integer>> changed = new EnumMap<>(palette);
        changed.put(group, colors);
        return new PlanetTextureSettings(faceSize, seed, noise, blend, noisiness, blockiness, ditherSpread, ditherCoverage, changed);
    }

    @Override
    public PlanetTextureSettings withColor(Group group, int index, int color) {
        List<Integer> colors = new ArrayList<>(colors(group));
        colors.set(index, color & 0xFFFFFF);
        return withColors(group, colors);
    }

    public PlanetTextureSettings withFaceSize(int faceSize) {
        return new PlanetTextureSettings(faceSize, seed, noise, blend, noisiness, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public PlanetTextureSettings withSeed(long seed) {
        return new PlanetTextureSettings(faceSize, seed, noise, blend, noisiness, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public PlanetTextureSettings withNoise(NoiseType noise) {
        return new PlanetTextureSettings(faceSize, seed, noise, blend, noisiness, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public PlanetTextureSettings withBlend(double blend) {
        return new PlanetTextureSettings(faceSize, seed, noise, blend, noisiness, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public PlanetTextureSettings withNoisiness(double noisiness) {
        return new PlanetTextureSettings(faceSize, seed, noise, blend, noisiness, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public PlanetTextureSettings withBlockiness(double blockiness) {
        return new PlanetTextureSettings(faceSize, seed, noise, blend, noisiness, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public PlanetTextureSettings withDitherSpread(double ditherSpread) {
        return new PlanetTextureSettings(faceSize, seed, noise, blend, noisiness, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public PlanetTextureSettings withDitherCoverage(double ditherCoverage) {
        return new PlanetTextureSettings(faceSize, seed, noise, blend, noisiness, blockiness, ditherSpread, ditherCoverage, palette);
    }

    @Override
    public int width() {
        return faceSize * 3;
    }

    @Override
    public int height() {
        return faceSize * 2;
    }
}
