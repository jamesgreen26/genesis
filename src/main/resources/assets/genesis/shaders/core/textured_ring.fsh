#version 150

#moj_import <genesis:projection_tint.glsl>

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

// How much of the length of each side of the ring, at each end, the texture's crossfaded with the next side's over:
// from not at all this far from the end to half and half where it meets the next side
const float CORNER_FADE = 0.25;
const float HALF_PI = 1.5707963;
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

vec4 premultiplied(vec4 color) {
    return vec4(color.rgb * color.a, color.a);
}

// The texture's pixel in a column, wrapping around, of a row, premultiplied, so a transparent pixel's colour counts
// for nothing
vec4 texel(float column, int row, vec2 size) {
    return premultiplied(texelFetch(Sampler0, ivec2(int(mod(column, size.x)), row), 0));
}

void main() {
    if (behindCube()) discard;

    // The texture's a slice of the ring, repeated along it with its pixels kept square, with the middle of a slice in
    // the middle of each side, and slid along it as far as the ring's rotated
    vec2 size = vec2(textureSize(Sampler0, 0));
    float along = texCoord.x;
    float x = floor((0.5 + (along - Slide) * size.y / size.x) * size.x);
    int row = int(clamp(floor(texCoord.y * size.y), 0.0, size.y - 1.0));
    vec4 near = texel(x, row, size);

    // Each side lays the texture out from its own middle, so where two meet, along the diagonal from one corner of
    // the ring to the other, they needn't line up. Towards there, each side's texture carries on around the corner
    // onto the next, fading out as it goes, while the next's, carried back around it, fades in: the ring unfolded
    // there, each along the other's rows, as far along them as twice how far out the row is, the length of a side
    // there. Both slide the same way as the ring rotates.
    //
    // Each of either texture's pixels fades evenly all over, by how far its middle is from the corner along its own
    // side: half and half on the diagonal, and the same seen from either side, so the diagonal doesn't show.
    //
    // Each row turns the corner in a square a pixel across, the diagonal from its inner corner to its outer. Inside
    // it, the textures' pixels fan out from its inner corner: a pixel's edge comes in as the square's side towards the
    // side it's on, and sweeps around to leave as its side towards the next, as the next side's pixels are, so it
    // turns the corner with straight edges, without gaps or overlaps, the same seen from either side.
    float side = sign(along);
    float outwards = OuterEdge - texCoord.y;
    float rowOutwards = OuterEdge - (float(row) + 0.5) / size.y;
    float fade = CORNER_FADE * 2.0 * rowOutwards;
    // How far along this side towards the nearer corner, in units of the ring's width
    float towards = abs(along);
    if (outwards - towards < fade + 2.0 / size.y) {
        // How far along the side the corner comes up on it is, unfolded, as that side has it: as far as it's along
        // that side, as far as it's carried back from the next, or in between, turning the corner
        float unfolded;
        if (floor((OuterEdge - towards) * size.y) == float(row)) {
            // As the side the corner comes up on sees it: how far along it, and how far out
            vec2 corner = side > 0.0 ? vec2(towards, outwards) : vec2(outwards, towards);
            float rowInner = OuterEdge - (float(row) + 1.0) / size.y;
            float turned = atan(corner.y - rowInner, corner.x - rowInner) / HALF_PI;
            unfolded = rowInner + (1.0 - turned) / size.y;
        } else if (side > 0.0) {
            unfolded = towards;
        } else {
            unfolded = 2.0 * rowOutwards - towards;
        }
        // The side the corner comes up on, and the side it leads to, which lays the texture out sooner
        float upX = floor((0.5 + (unfolded - Slide) * size.y / size.x) * size.x);
        float onX = floor((0.5 + (unfolded - 2.0 * rowOutwards - Slide) * size.y / size.x) * size.x);
        float upAlong = ((upX + 0.5) / size.x - 0.5) * size.x / size.y + Slide;
        float onAlong = ((onX + 0.5) / size.x - 0.5) * size.x / size.y + Slide;
        // How far each pixel's middle is from the corner along its own side, positive inside it: the one runs up to
        // the corner, and the other from it
        float upShare = 0.5 + 0.5 * clamp((rowOutwards - upAlong) / fade, -1.0, 1.0);
        float onShare = 0.5 + 0.5 * clamp((onAlong + rowOutwards) / fade, -1.0, 1.0);
        // Each pixel's share of what's drawn here, of the two that overlap. They come to one, or near enough, but not
        // quite, as the pixels' middles needn't be the same distance from the corner.
        near = (upShare * texel(upX, row, size) + onShare * texel(onX, row, size)) / max(upShare + onShare, 1e-4);
    }

    // How many pixels across a pixel of the texture is drawn at here: as big as it is, after any scaling it's drawn
    // with, then projected from as far from the camera as this is. gl_FragCoord.w is one over that distance, or one
    // with no perspective.
    float texelPixels = RingWidth / size.y * drawnScale * ProjMat[1][1] * ScreenSize.y * 0.5 * gl_FragCoord.w;
    float detail = clamp((texelPixels - NO_DETAIL_PIXELS) / (FULL_DETAIL_PIXELS - NO_DETAIL_PIXELS), 0.0, 1.0);
    // Blended premultiplied, as above. The low-detail version has nothing along the ring, so lines up at the corners as
    // it is.
    vec4 far = premultiplied(texture(Sampler1, vec2(0.5, texCoord.y)));
    vec4 blended = mix(far, near, detail);
    if (blended.a <= 0.0) discard;

    // A shadow takes away all of the star's light and leaves the rest, making the ring as dark in shadow as the night
    // side of the cube it's around
    float lighting = AMBIENT_LIGHT + (1.0 - AMBIENT_LIGHT) * (1.0 - shadowCoverage(localPos));

    // Premultiplied, so the dithering isn't faded out along with the ring
    fragColor = vec4(dither(blended.rgb * lighting), blended.a);
    fragColor = projectionTint(fragColor);
}
