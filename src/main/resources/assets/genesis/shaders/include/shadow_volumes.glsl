// Shadows cast onto a celestial by the others, shared by everything they're drawn on.

// Must match CelestialShadows and ShadowVolume
#define MAX_SHADOW_VOLUMES 4
#define PLANES_PER_SHADOW_VOLUME 7

uniform float ShadowVolumeCount;
// The planes bounding each occluder's shadow volume: dot(xyz, p) + w is how far inside the plane p is, as a fraction of
// the soft edge's width
uniform vec4 ShadowPlane[MAX_SHADOW_VOLUMES * PLANES_PER_SHADOW_VOLUME];

// How deep in shadow p is, from 0 to 1. It depends only on where p is in the shadow volumes, not on what surface it's
// part of, so a shadow's soft edge lines up from one surface to the next.
//
// p: in the space the planes are in
float shadowCoverage(vec3 p) {
    int count = min(int(ShadowVolumeCount + 0.5), MAX_SHADOW_VOLUMES);

    float coverage = 0.0;
    for (int volume = 0; volume < count; ++volume) {
        float depth = 1.0;
        for (int i = 0; i < PLANES_PER_SHADOW_VOLUME; ++i) {
            vec4 plane = ShadowPlane[volume * PLANES_PER_SHADOW_VOLUME + i];
            depth = min(depth, dot(plane.xyz, p) + plane.w);
        }
        // Overlapping shadows don't get any darker than one
        coverage = max(coverage, smoothstep(0.0, 1.0, depth));
    }
    return coverage;
}

// The integral of smoothstep(0, 1, x) from 0 to x
float smoothstepIntegral(float x) {
    if (x <= 0.0) return 0.0;
    if (x >= 1.0) return x - 0.5;
    return x * x * x - 0.5 * x * x * x * x;
}

// How deep in shadow the line from p0 to p1 is on average, from 0 to 1: exactly, rather than from samples along it,
// which would band where a shadow's soft edge crosses the line.
//
// Along the line, how far inside each plane a point is changes linearly, so how deep inside a volume it is, the least of
// those, is made of straight pieces, which become shallower the further along they are. Each piece's coverage is
// integrated in turn.
//
// p0, p1: in the space the planes are in
float shadowCoverageAlong(vec3 p0, vec3 p1) {
    int count = min(int(ShadowVolumeCount + 0.5), MAX_SHADOW_VOLUMES);
    vec3 delta = p1 - p0;

    float coverage = 0.0;
    for (int volume = 0; volume < count; ++volume) {
        // Each plane's depth at the start of the line, and how much it changes by the end
        float start[PLANES_PER_SHADOW_VOLUME];
        float slope[PLANES_PER_SHADOW_VOLUME];
        for (int i = 0; i < PLANES_PER_SHADOW_VOLUME; ++i) {
            vec4 plane = ShadowPlane[volume * PLANES_PER_SHADOW_VOLUME + i];
            start[i] = dot(plane.xyz, p0) + plane.w;
            slope[i] = dot(plane.xyz, delta);
        }

        float total = 0.0;
        float t = 0.0;
        // Each plane gives at most one piece
        for (int piece = 0; piece < PLANES_PER_SHADOW_VOLUME && t < 1.0; ++piece) {
            // The plane that's least deep from here on: the one least deep at t, or the shallowest of those tied
            int lowest = 0;
            for (int i = 1; i < PLANES_PER_SHADOW_VOLUME; ++i) {
                float depth = start[i] + slope[i] * t;
                float lowestDepth = start[lowest] + slope[lowest] * t;
                if (depth < lowestDepth - 1e-6 || (depth < lowestDepth + 1e-6 && slope[i] < slope[lowest])) lowest = i;
            }

            // Until a plane that gets shallower faster overtakes it
            float end = 1.0;
            for (int i = 0; i < PLANES_PER_SHADOW_VOLUME; ++i) {
                if (slope[i] >= slope[lowest]) continue;
                float crossing = (start[i] - start[lowest]) / (slope[lowest] - slope[i]);
                if (crossing > t) end = min(end, crossing);
            }

            float a = start[lowest];
            float b = slope[lowest];
            if (abs(b) < 1e-5) {
                total += smoothstep(0.0, 1.0, a + b * 0.5 * (t + end)) * (end - t);
            } else {
                total += (smoothstepIntegral(a + b * end) - smoothstepIntegral(a + b * t)) / b;
            }
            t = end;
        }
        // Overlapping shadows don't get any darker than one
        coverage = max(coverage, clamp(total, 0.0, 1.0));
    }
    return coverage;
}
