#version 150

// A pencil-on-paper look, in the spirit of hlorenzi's "Hand-drawn Sketch Effect" (Shadertoy); no code is taken from it.

// A celestial as drawn offscreen over black, and again over white. Where it's opaque the two are the same; where it's
// see-through, as an atmosphere or a glow is, the white shows through the one more than the black does the other.
uniform sampler2D Sampler0;
uniform sampler2D Sampler1;
// The colours maps are drawn in, a row of them in any order, which it's drawn in too
uniform sampler2D Sampler2;

uniform vec4 ColorModulator;
// How many of the drawing's texels across each of the sketch's pixels covers, to smooth its edges
uniform int Supersampling;

in vec2 texCoord0;

out vec4 fragColor;

// How much brighter than drawn to take it to be, as its shaded side is dark enough that few map colours would reach it
const float EXPOSURE = 1.3;

// How far either way each pixel's colour is nudged by the dither before the nearest map colour is found, so that
// colours between two map colours come out as a mix of both, as dithered map art does
const float DITHER_SPREAD = 0.12;

// How much more opaque than drawn to make what's see-through, such as an atmosphere, so it doesn't fade into the page
const float SEE_THROUGH_BOOST = 2.0;

// Over how many texels from the sketch's edges it fades out, by dithering away more of it the nearer the edge, so that
// what reaches them, such as rings, doesn't end in a hard line
const float EDGE_FADE = 14.0;

// How far, in pixels, the outline strays from where it's drawn, and over how many pixels it strays one way and back,
// as an unsteady hand's line does
const float WANDER = 0.7;
const float WANDER_LENGTH = 18.0;

// How much the pencil's strokes and the paper's tooth thin the colour where they're lightest, from 0 for not at all to 1
const float GRAIN = 0.35;

// Which way the pencil's strokes run, and how long and how wide each is in pixels
const vec2 STROKE_DIRECTION = vec2(0.8, 0.6);
const float STROKE_LENGTH = 6.0;
const float STROKE_WIDTH = 1.2;

// How dark the graphite smudged onto the page around it gets at most, from 0 for none, and how far from it it reaches
// in pixels
const float DUST = 0.1;
const float DUST_REACH = 3.0;
const int DUST_SAMPLES = 8;

// What the dust is: graphite
const vec3 GRAPHITE = vec3(0.2, 0.2, 0.23);

const float TAU = 6.2831853;

// The celestial there, as it would be over nothing: its own colour, and how opaque it is. Over black it's its colour
// times its opacity; over white, that plus the white let through.
vec4 matte(vec2 uv) {
    vec3 overBlack = texture(Sampler0, uv).rgb;
    vec3 overWhite = texture(Sampler1, uv).rgb;
    float alpha = clamp(1.0 - dot(overWhite - overBlack, vec3(1.0 / 3.0)), 0.0, 1.0);
    vec3 color = alpha > 0.001 ? clamp(overBlack / alpha, 0.0, 1.0) : vec3(0.0);
    return vec4(color, alpha);
}

// A 4x4 ordered dither's threshold for this pixel, between 0 and 1
float bayer(vec2 pixel) {
    int x = int(mod(pixel.x, 4.0));
    int y = int(mod(pixel.y, 4.0));
    int index = x + y * 4;
    const float[16] thresholds = float[16](0.0, 8.0, 2.0, 10.0, 12.0, 4.0, 14.0, 6.0, 3.0, 11.0, 1.0, 9.0, 15.0, 7.0, 13.0, 5.0);
    return (thresholds[index] + 0.5) / 16.0;
}

// The map colour nearest to color, weighting each channel by how much the eye notices a difference in it
vec3 nearestMapColor(vec3 color) {
    int count = textureSize(Sampler2, 0).x;
    vec3 nearest = vec3(0.0);
    float nearestGap = 1e9;
    for (int i = 0; i < count; i++) {
        vec3 candidate = texelFetch(Sampler2, ivec2(i, 0), 0).rgb;
        vec3 difference = color - candidate;
        float gap = dot(difference * difference, vec3(2.0, 4.0, 3.0));
        if (gap < nearestGap) {
            nearestGap = gap;
            nearest = candidate;
        }
    }
    return nearest;
}

// Chris Wellons' lowbias32 integer hash (public domain), which scrambles every bit of x into every bit of its result
uint scramble(uint x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

// A number between 0 and 1 that looks random, the same each time for the same cell and stream, and unrelated between
// streams, so that each use of it can have its own
float random(ivec2 cell, uint stream) {
    uint h = scramble(uint(cell.x) ^ scramble(uint(cell.y) ^ scramble(stream)));
    return float(h >> 8) / 16777216.0;
}

// Noise that changes smoothly from one whole p to the next, between 0 and 1
float smoothNoise(vec2 p, uint stream) {
    ivec2 cell = ivec2(floor(p));
    vec2 f = fract(p);
    vec2 blend = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
    float below = mix(random(cell, stream), random(cell + ivec2(1, 0), stream), blend.x);
    float above = mix(random(cell + ivec2(0, 1), stream), random(cell + ivec2(1, 1), stream), blend.x);
    return mix(below, above, blend.y);
}

// Where to look in place of pixel, strayed a little, as an unsteady hand's line does
vec2 wander(vec2 pixel) {
    vec2 p = pixel / WANDER_LENGTH;
    return pixel + (vec2(smoothNoise(p, 1u), smoothNoise(p, 2u)) * 2.0 - 1.0) * WANDER;
}

// How thickly the pencil's laid down at pixel, between 0 and 1: in strokes, all running the same way, pressed on harder
// in some patches than others, over paper whose tooth catches more of it in some places than others
float pencil(vec2 pixel) {
    vec2 across = vec2(-STROKE_DIRECTION.y, STROKE_DIRECTION.x);
    vec2 strokeSpace = vec2(dot(pixel, STROKE_DIRECTION) / STROKE_LENGTH, dot(pixel, across) / STROKE_WIDTH);
    float stroke = smoothNoise(strokeSpace, 3u);
    float pressure = smoothNoise(pixel / 11.0, 4u);
    float tooth = random(ivec2(pixel), 5u);
    return 0.2 * stroke + 0.45 * pressure + 0.35 * tooth;
}

// How much of the page around pixel the celestial covers, for the graphite smudged off it: from a ring of places around
// it, turned at random from one pixel to the next so that the dust comes out speckled rather than in a pattern
float nearby(vec2 pixel, vec2 size) {
    ivec2 cell = ivec2(pixel);
    float turn = random(cell, 6u) * TAU;
    float covered = 0.0;
    for (int i = 0; i < DUST_SAMPLES; i++) {
        float angle = turn + float(i) * TAU / float(DUST_SAMPLES);
        float reach = DUST_REACH * (0.4 + 0.6 * random(cell, uint(7 + i)));
        covered += matte((pixel + 0.5 + vec2(cos(angle), sin(angle)) * reach) / size).a;
    }
    return covered / float(DUST_SAMPLES);
}

// The celestial over the whole of the sketch's pixel at pixel: the average of the drawing's texels it covers, so
// that a pixel the celestial's edge passes through is as opaque as how much of it the celestial covers
vec4 coverage(vec2 pixel) {
    vec2 texel = 1.0 / vec2(textureSize(Sampler0, 0));
    float alpha = 0.0;
    vec3 premultiplied = vec3(0.0);
    for (int x = 0; x < Supersampling; x++) {
        for (int y = 0; y < Supersampling; y++) {
            vec4 taken = matte((pixel * float(Supersampling) + vec2(x, y) + 0.5) * texel);
            // See-through parts made more opaque, so they show on the page, before they're averaged: what's already
            // opaque stays as it is, so how much of a pixel a solid edge covers still smooths it
            float opacity = min(taken.a * SEE_THROUGH_BOOST, 1.0);
            alpha += opacity;
            premultiplied += taken.rgb * opacity;
        }
    }
    float samples = float(Supersampling * Supersampling);
    alpha /= samples;
    return vec4(alpha > 0.001 ? premultiplied / samples / alpha : vec3(0.0), alpha);
}

void main() {
    vec2 size = vec2(textureSize(Sampler0, 0)) / float(Supersampling);
    vec2 pixel = floor(texCoord0 * size);
    vec2 fromEdges = min(pixel + 0.5, size - pixel - 0.5);
    float fade = clamp(min(fromEdges.x, fromEdges.y) / EDGE_FADE, 0.0, 1.0);
    if (fade <= bayer(pixel)) {
        fragColor = vec4(0.0);
        return;
    }
    vec4 covered = coverage(wander(pixel));
    float laid = pencil(pixel);

    // Graphite smudged onto the bare page just around it, more the more of it there is nearby
    float around = nearby(pixel, size);
    float dust = around * around * (1.0 - covered.a) * DUST * (0.4 + 0.6 * laid);

    if (covered.a < 0.03) {
        fragColor = dust > 0.004 ? vec4(GRAPHITE, dust) * ColorModulator : vec4(0.0);
        return;
    }
    // Its colour as a map would show it: the nearest map colour, dithered; as opaque as it covers the pixel, so its
    // edges are smooth, and what's see-through, as an atmosphere is, is washed in faintly
    vec3 exposed = clamp(covered.rgb * EXPOSURE, 0.0, 1.0);
    vec3 mapped = nearestMapColor(exposed + (bayer(pixel) - 0.5) * DITHER_SPREAD);

    // Thinned where the pencil's laid down lightly
    float alpha = covered.a * (1.0 - GRAIN * (1.0 - laid));
    fragColor = vec4(mapped, max(alpha, dust)) * ColorModulator;
}
