#version 150

// The paper grain, wobble and dust are adapted from Clockwork's clockwork_blueprint_sketch.fsh, itself
// adapted from Enderkinesis' strike_sketch.fsh (Apache-2.0); see META-INF/licenses/enderkinesis.txt.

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

// How far the outline wanders, in pixels, as a hand drawing it would
const float WOBBLE = 0.6;

// How much the paper's tooth and the rubbing of the pencil break up the colour, from 0 for not at all to 1
const float GRAIN = 0.6;

// How much graphite dust smudges onto the page just around it, from 0 for none
const float DUST = 1.0;

// What dust is drawn in: graphite
const vec3 GRAPHITE = vec3(0.22, 0.23, 0.25);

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

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
}

// Smooth noise, for the patches the pencil's rubbed in more and less
float paperNoise(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x),
               mix(hash(i + vec2(0.0, 1.0)), hash(i + 1.0), f.x), f.y);
}

// Where to look in place of pixel p, wandering slowly, as a hand drawing it would
vec2 wobble(vec2 p, float seed, float amount) {
    vec2 drift = vec2(sin(p.y * 0.047 + seed) + sin(p.y * 0.113 + seed * 2.1) * 0.35,
                      cos(p.x * 0.053 + seed * 1.7) + sin(p.x * 0.097 + seed) * 0.35);
    return p + drift * amount;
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
    vec4 covered = coverage(wobble(pixel, 5.0, WOBBLE));

    // How much of the area around it the celestial covers, for the dust smudged off it onto the page
    float around = 0.0;
    for (int x = -1; x <= 1; x++) {
        for (int y = -1; y <= 1; y++) {
            around += matte((pixel + 0.5 + vec2(x, y) * 2.2) / size).a;
        }
    }
    around /= 9.0;
    float tooth = 0.66 + 0.34 * hash(pixel);
    float rubbed = 0.78 + 0.22 * paperNoise(pixel / vec2(8.0, 3.0));
    float dust = around * around * (1.0 - covered.a) * 0.09 * rubbed * tooth * DUST;

    if (covered.a < 0.03) {
        fragColor = dust > 0.004 ? vec4(GRAPHITE, dust) * ColorModulator : vec4(0.0);
        return;
    }
    // Its colour as a map would show it: the nearest map colour, dithered; as opaque as it covers the pixel, so its
    // edges are smooth, and what's see-through, as an atmosphere is, is washed in faintly
    vec3 exposed = clamp(covered.rgb * EXPOSURE, 0.0, 1.0);
    vec3 mapped = nearestMapColor(exposed + (bayer(pixel) - 0.5) * DITHER_SPREAD);

    // Broken up by the paper's tooth and how the pencil's rubbed in
    float alpha = covered.a * mix(1.0, tooth * rubbed, GRAIN);
    fragColor = vec4(mapped, max(alpha, dust)) * ColorModulator;
}
