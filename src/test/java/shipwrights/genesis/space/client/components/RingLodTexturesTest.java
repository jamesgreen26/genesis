package shipwrights.genesis.space.client.components;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RingLodTexturesTest {
    @Test
    void averagesOpaquePixels() {
        // 0xAABBGGRR: red, and blue
        assertEquals(0xFF800080, RingLodTextures.average(new int[]{0xFF0000FF, 0xFFFF0000}));
    }

    /// Transparent pixels thin it out, but don't darken it, whatever colour they're stored as
    @Test
    void transparentPixelsOnlyMakeItLessOpaque() {
        assertEquals(0x800000FF, RingLodTextures.average(new int[]{0xFF0000FF, 0x00000000}));
        assertEquals(0x800000FF, RingLodTextures.average(new int[]{0xFF0000FF, 0x00FFFFFF}));
    }

    /// Weighted by opacity: a faint pixel counts for less of the colour than an opaque one
    @Test
    void weighsColoursByOpacity() {
        // A third of the way from white towards red, as the red's half as opaque as the white
        int average = RingLodTextures.average(new int[]{0xFFFFFFFF, 0x800000FF});
        assertEquals(0xC0, average >>> 24);
        assertEquals(0xFF, average & 0xFF);
        assertEquals(0xAA, average >> 8 & 0xFF, 1);
        assertEquals(0xAA, average >> 16 & 0xFF, 1);
    }

    @Test
    void allTransparentIsTransparentBlack() {
        assertEquals(0, RingLodTextures.average(new int[]{0x00FFFFFF, 0x00123456}));
    }
}
