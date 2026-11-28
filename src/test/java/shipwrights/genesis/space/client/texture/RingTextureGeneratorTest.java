package shipwrights.genesis.space.client.texture;

import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.client.texture.TextureGeneratorSettings.Group;
import shipwrights.genesis.space.client.texture.TextureGeneratorSettings.NoiseType;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RingTextureGeneratorTest {
    private static final int SIZE = 64;

    private static RingTextureSettings settings(long seed) {
        return RingTextureSettings.DEFAULT.withSize(SIZE).withSeed(seed);
    }

    @Test
    void isSquare() {
        assertEquals(SIZE * SIZE, TextureGenerator.generate(settings(1)).length);
    }

    @Test
    void theSameSeedMakesTheSameRing() {
        assertArrayEquals(TextureGenerator.generate(settings(42)), TextureGenerator.generate(settings(42)));
        assertFalse(Arrays.equals(TextureGenerator.generate(settings(42)), TextureGenerator.generate(settings(43))));
    }

    /// Its left edge carries on from its right no more abruptly than any two columns side by side within it, for
    /// every kind of noise, with blocks and without, streaked the least and the most.
    ///
    /// Over several seeds, as streaked, it changes so little along a row that a block's edge falling on the seam, as
    /// one might on any column, would stand out in only one.
    @Test
    void tilesFromSideToSide() {
        for (NoiseType noise : NoiseType.values()) {
            for (double blockiness : new double[]{0, 0.5, 1}) {
                for (double streaking : new double[]{0, 1}) {
                    double seam = 0, inside = 0;
                    for (long seed = 0; seed < 8; seed++) {
                        RingTextureSettings settings = settings(seed).withNoise(noise).withBlockiness(blockiness)
                                .withStreaking(streaking);
                        int[] pixels = TextureGenerator.generate(settings);
                        for (int row = 0; row < SIZE; row++) {
                            seam += difference(pixels[row * SIZE + SIZE - 1], pixels[row * SIZE]);
                            for (int column = 0; column + 1 < SIZE; column++) {
                                inside += difference(pixels[row * SIZE + column], pixels[row * SIZE + column + 1]) / (SIZE - 1.0);
                            }
                        }
                    }
                    double seamTotal = seam, insideTotal = inside;
                    assertTrue(seam <= inside * 1.3 + 1, () -> noise + " at " + blockiness + " blocky, " + streaking
                            + " streaked: " + seamTotal + " across the seam, " + insideTotal + " for a column within");
                }
            }
        }
    }

    /// Shapes are drawn out along the ring, so it changes less from column to column than from row to row, even at
    /// the least streaking, and less still at the most
    @Test
    void streakingDrawsShapesOutAlongTheRing() {
        double[] least = new double[2], most = new double[2];
        // Over several seeds, as how much it changes along a row hangs on how its few bands happen to wander
        for (long seed = 0; seed < 4; seed++) {
            RingTextureSettings settings = settings(seed).withBlockiness(0).withDitherSpread(0);
            double[] leastHere = alongAndAcross(TextureGenerator.generate(settings.withStreaking(0)));
            double[] mostHere = alongAndAcross(TextureGenerator.generate(settings.withStreaking(1)));
            for (int i = 0; i < 2; i++) {
                least[i] += leastHere[i];
                most[i] += mostHere[i];
            }
        }
        assertTrue(least[0] < least[1] * 0.5, () -> Arrays.toString(least) + " least streaked");
        assertTrue(most[0] < least[0] * 0.85, () -> Arrays.toString(most) + " most streaked, " + Arrays.toString(least) + " least");
    }

    /// How often pixels side by side differ, then pixels one above the other
    private static double[] alongAndAcross(int[] pixels) {
        int along = 0, across = 0;
        for (int row = 0; row < SIZE; row++) {
            for (int column = 0; column < SIZE; column++) {
                int here = pixels[row * SIZE + column];
                if (here != pixels[row * SIZE + (column + 1) % SIZE]) along++;
                if (row + 1 < SIZE && here != pixels[(row + 1) * SIZE + column]) across++;
            }
        }
        return new double[]{along / (double) (SIZE * SIZE), across / (double) (SIZE * (SIZE - 1))};
    }

    /// Edge bias pushes the top and bottom rows towards the first palette's first colour, lower in the palettes the
    /// more there is of it, and at full they're mostly that colour, while the first palette still takes its share
    @Test
    void edgeBiasLeansTheEdgesTowardsTheFirstColour() {
        RingTextureSettings settings = settings(11).withBlockiness(0).withDitherSpread(0);
        int first = settings.colors(Group.FIRST).get(0);
        double previous = Double.POSITIVE_INFINITY;
        double firstAtEdges = 0;
        for (double bias : new double[]{0, 0.5, 1}) {
            int[] pixels = TextureGenerator.generate(settings.withEdgeBias(bias));
            int rankTotal = 0, atEdges = 0;
            for (int column = 0; column < SIZE; column++) {
                for (int pixel : new int[]{pixels[column], pixels[(SIZE - 1) * SIZE + column]}) {
                    rankTotal += rank(settings, pixel);
                    if (pixel == first) atEdges++;
                }
            }
            double meanRank = rankTotal / (2.0 * SIZE);
            double before = previous;
            assertTrue(meanRank < previous, () -> meanRank + " at the edges on average at " + bias + ", " + before + " with less");
            previous = meanRank;
            firstAtEdges = atEdges / (2.0 * SIZE);

            Set<Integer> firstPalette = new HashSet<>(settings.colors(Group.FIRST));
            double inFirst = Arrays.stream(pixels).filter(firstPalette::contains).count() / (double) pixels.length;
            assertEquals(settings.blend(), inFirst, 0.02, () -> "first palette's share at " + bias);
        }
        double atFull = firstAtEdges;
        assertTrue(atFull > 0.75, () -> atFull + " of the edges the first colour at full");
    }

    /// Its colours keep their alpha, through to the PNG, so it can be see-through where they are
    @Test
    void keepsItsColoursTransparency() throws IOException {
        RingTextureSettings settings = settings(7);
        Set<Integer> palette = new HashSet<>();
        settings.palette().values().forEach(palette::addAll);
        int[] pixels = TextureGenerator.generate(settings);
        Set<Integer> used = new HashSet<>();
        for (int pixel : pixels) used.add(pixel);
        assertTrue(palette.containsAll(used), "Only its own colours");
        // The default's first colour is a gap, wholly transparent, and its second faint
        assertTrue(used.contains(0x00000000) && used.contains(settings.colors(Group.FIRST).get(1)));

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(
                TextureGenerator.png(settings.width(), settings.height(), pixels, true)));
        assertTrue(image.getColorModel().hasAlpha());
        for (int i = 0; i < pixels.length; i++) {
            int read = image.getRGB(i % SIZE, i / SIZE);
            // Nothing to keep of a colour that's wholly see-through
            if ((pixels[i] >>> 24) == 0) assertEquals(0, read >>> 24);
            else assertEquals(pixels[i], read);
        }
    }

    @Test
    void recolouringReusesTheLayout() {
        RingTextureSettings settings = settings(3);
        RingTextureSettings recoloured = settings.withColor(Group.SECOND, 0, 0x80123456);
        assertTrue(settings.sameLayout(recoloured));
        assertFalse(settings.sameLayout(settings.withStreaking(0.2)));
        assertFalse(settings.sameLayout(settings.withEdgeBias(0.1)));
        assertFalse(settings.sameLayout(PlanetTextureSettings.DEFAULT));
        assertArrayEquals(TextureGenerator.generate(recoloured), TextureGenerator.layout(settings).paint(recoloured));
    }

    @Test
    void settingsSurviveBeingSaved() {
        RingTextureSettings settings = settings(-9).withNoise(NoiseType.WORLEY).withStreaking(0.3).withEdgeBias(0.7).withBlend(0.6)
                .withColors(Group.SECOND, List.of(0x7FABCDEF, 0xFF000001));
        var json = TextureGeneratorSettings.CODEC.encodeStart(JsonOps.INSTANCE, settings).result().orElseThrow();
        assertEquals("ring", json.getAsJsonObject().get("type").getAsString());
        assertEquals(settings, TextureGeneratorSettings.CODEC.parse(JsonOps.INSTANCE, json).result().orElseThrow());
    }

    /// A ring has only its two main palettes, so takes no colours for patches, poles or specks, and draws none
    @Test
    void hasOnlyItsTwoMainPalettes() {
        assertEquals(List.of(Group.FIRST, Group.SECOND), settings(1).groups());
        RingTextureSettings settings = settings(1);
        for (Group group : List.of(Group.PATCHES, Group.POLES, Group.SPECKS)) {
            settings = settings.withColors(group, List.of(0xFF123456));
            assertTrue(settings.colors(group).isEmpty(), group.toString());
        }
        int[] pixels = TextureGenerator.generate(settings);
        assertFalse(Arrays.stream(pixels).anyMatch(pixel -> pixel == 0xFF123456));
    }

    /// Where {@code pixel}'s colour is among the first and second palettes, from low to high
    private static int rank(RingTextureSettings settings, int pixel) {
        List<Integer> all = new java.util.ArrayList<>(settings.colors(Group.FIRST));
        all.addAll(settings.colors(Group.SECOND));
        return all.indexOf(pixel);
    }

    private static int difference(int a, int b) {
        int total = 0;
        for (int shift = 0; shift < 32; shift += 8) total += Math.abs((a >>> shift & 0xFF) - (b >>> shift & 0xFF));
        return total;
    }
}
