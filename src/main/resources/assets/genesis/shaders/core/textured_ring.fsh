#version 150

#moj_import <genesis:dither.glsl>
#moj_import <genesis:shadow_volumes.glsl>

// Light that reaches the whole ring, whether or not it's in shadow. The same as on the cube the ring is around.
const float AMBIENT_LIGHT = 0.1;

// x: how far along its side of the ring this is from the middle of the side, in units of the ring's width
// y: from 0 at the ring's outer edge to 1 at its inner edge
in vec2 texCoord;
// In the celestial's local space, as are the camera and the shadow planes
in vec3 localPos;
in float drawnScale;

uniform sampler2D Sampler0;
// The texture with each of its rows averaged to one pixel, for drawing the ring where its detail along the ring would
// be smaller than a pixel, and only flicker
uniform sampler2D Sampler1;
uniform mat4 ProjMat;
uniform vec2 ScreenSize;
uniform vec3 CameraPosition;
// Half the size of the cube the ring is around
uniform float HalfSize;
// How far the ring's outer edge is from the middle of the celestial, in units of the ring's width
uniform float OuterEdge;
// How wide the ring is, from its inner edge to its outer, in the celestial's local space
uniform float RingWidth;
// How far the texture's slid along each side, in the direction it runs along them, as the ring rotates, in units of
// the ring's width
uniform float Slide;

// How far either side of the diagonal where two sides of the ring meet the texture's blended between them, in its
// pixels
const float CORNER_BLEND = 3.0;
// How many pixels across a pixel of the texture is drawn at, at most, where only its low-detail version's drawn, and at
// least, where only the full texture is. Between them, the two are blended.
const float NO_DETAIL_PIXELS = 1.0;
const float FULL_DETAIL_PIXELS = 3.0;

out vec4 fragColor;

// Whether the cube is between the camera and this part of the ring. A celestial is drawn at a single depth, so the
// depth test can't tell.
bool behindCube() {
    vec3 ray = localPos - CameraPosition;
    vec3 t1 = (-HalfSize - CameraPosition) / ray;
    vec3 t2 = (HalfSize - CameraPosition) / ray;
    vec3 tMin = min(t1, t2);
    vec3 tMax = max(t1, t2);
    float tNear = max(max(tMin.x, tMin.y), tMin.z);
    float tFar = min(min(tMax.x, tMax.y), tMax.z);
    // The ray reaches this part of the ring at 1
    return tNear < tFar && tFar > 0.0 && tNear < 1.0;
}

// Ordered dither thresholds, in sixteenths, for each pixel of a 4×4 tile, row by row
const float BAYER[16] = float[16](0.0, 8.0, 2.0, 10.0, 12.0, 4.0, 14.0, 6.0, 3.0, 11.0, 1.0, 9.0, 15.0, 7.0, 13.0, 5.0);

// The ordered dither threshold for a pixel, from 0 to 1
float bayer(ivec2 pixel) {
    return (BAYER[(pixel.y & 3) * 4 + (pixel.x & 3)] + 0.5) / 16.0;
}

// The colour of the texture as it's laid out along a side, at a point given as how far along the side it is from its
// middle and how far out from the middle of the celestial, both in units of the ring's width
vec4 sampleSide(vec2 size, float along, float outwards) {
    // A slice of the ring, repeated along it with its pixels kept square, and with the middle of a slice in the
    // middle of each side, slid along it as far as the ring's rotated. Clamped across, as a point past a side's end
    // can be past the ring's edges on that side.
    return texture(Sampler0, vec2(0.5 + (along - Slide) * size.y / size.x, clamp(OuterEdge - outwards, 0.0, 1.0)));
}

void main() {
    if (behindCube()) discard;

    // Each side lays the texture out from its own middle, so where two meet, along the diagonal from one corner of
    // the ring to the other, they needn't line up. Near there, the texture's drawn partly as the side it's on lays it
    // out and partly as the side across the diagonal would, dithered between them: half and half on the diagonal, so
    // either side of it look the same, and less and less of the other side further from it.
    //
    // Worked out at the middle of the texture's pixel this is in, on its own side, so each pixel's one colour. Its
    // pixels move with it as it slides, so it slides smoothly rather than a pixel at a time.
    vec2 size = vec2(textureSize(Sampler0, 0));
    vec2 texel = floor(vec2((0.5 + (texCoord.x - Slide) * size.y / size.x) * size.x, texCoord.y * size.y));
    float along = ((texel.x + 0.5) / size.x - 0.5) * size.x / size.y + Slide;
    float outwards = OuterEdge - (texel.y + 0.5) / size.y;
    vec4 color = sampleSide(size, along, outwards);

    // How far from the diagonal it is, in pixels, and how much of it's drawn as its own side lays the texture out
    float fromDiagonal = (outwards - abs(along)) * size.y;
    float own = 0.5 + 0.5 * clamp(fromDiagonal / CORNER_BLEND, 0.0, 1.0);
    if (bayer(ivec2(texel)) > own) {
        // The side across the diagonal is turned a quarter from this one: how far out from the middle this is, it's
        // as far along, and how far along this is, as far out
        color = sampleSide(size, -sign(along) * outwards, abs(along));
    }

    // How many pixels across a pixel of the texture is drawn at here: as big as it is, after any scaling it's drawn
    // with, then projected from as far from the camera as this is. gl_FragCoord.w is one over that distance, or one
    // with no perspective.
    float texelPixels = RingWidth / size.y * drawnScale * ProjMat[1][1] * ScreenSize.y * 0.5 * gl_FragCoord.w;
    float detail = clamp((texelPixels - NO_DETAIL_PIXELS) / (FULL_DETAIL_PIXELS - NO_DETAIL_PIXELS), 0.0, 1.0);
    // Blended premultiplied, so a transparent pixel's colour counts for nothing. The low-detail version has nothing
    // along the ring, so lines up at the corners as it is.
    vec4 far = texture(Sampler1, vec2(0.5, texCoord.y));
    vec4 blended = mix(vec4(far.rgb * far.a, far.a), vec4(color.rgb * color.a, color.a), detail);
    if (blended.a <= 0.0) discard;

    // A shadow takes away all of the star's light and leaves the rest, making the ring as dark in shadow as the night
    // side of the cube it's around
    float lighting = AMBIENT_LIGHT + (1.0 - AMBIENT_LIGHT) * (1.0 - shadowCoverage(localPos));

    // Premultiplied, so the dithering isn't faded out along with the ring
    fragColor = vec4(dither(blended.rgb * lighting), blended.a);
}
