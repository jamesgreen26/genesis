uniform float ProjectionTint;

vec4 projectionTint(vec4 color) {
    if (ProjectionTint == 0.0) return color;
    float light = dot(color.rgb, vec3(0.299, 0.587, 0.114));
    return vec4(mix(color.rgb, vec3(0.38, 0.90, 1.0) * light, 0.18), color.a) * 0.84;
}
