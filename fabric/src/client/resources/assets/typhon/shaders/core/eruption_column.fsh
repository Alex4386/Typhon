#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <typhon:eruption_column.glsl>

// Raymarch of one eruption column and its umbrella (fabric client, ColumnRenderer). Each pixel's
// ray runs from the camera through the column's box and stops at the scene's depth, so terrain
// hides the column, and the sky (no depth) shows it at any distance. The ash's extinction comes
// from the server's column model (ash concentration, extinction per kg); the light is a
// presentation aid (ColumnBlock).

uniform sampler2D DepthSampler;

layout(location = 0) in vec2 texCoord;
layout(location = 1) in vec4 unprojected;
layout(location = 2) flat in vec4 depthColumn;

layout(location = 0) out vec4 fragColor;

const float NO_DEPTH = 3.0e38;

vec3 viewPoint(float device) {
    #ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    float z = device;
    #else
    float z = device * 2.0 - 1.0;
    #endif
    vec4 h = unprojected + z * depthColumn;
    return h.xyz / h.w;
}

float topHatBeta(int i) {
    return Beta[i >> 2][i & 3];
}

// Extinction per block at p (vent frame) and the outward direction there, for the light.
float extinction(vec3 p, out vec3 normal) {
    int n = int(Vent.w);
    float best = 1.0e30, beta = 0.0;
    normal = vec3(0.0, 1.0, 0.0);
    for (int i = 0; i + 1 < n; i++) {
        vec3 a = Points[i].xyz, ab = Points[i + 1].xyz - a;
        float t = clamp(dot(p - a, ab) / max(dot(ab, ab), 1.0e-6), 0.0, 1.0);
        vec3 off = p - (a + t * ab);
        float r = mix(Points[i].w, Points[i + 1].w, t);
        float q = dot(off, off) / max(r * r, 1.0e-6);
        if (q < best) {
            best = q;
            // the top-hat plume's Gaussian equal: half its width squared, twice its centre value
            beta = 2.0 * mix(topHatBeta(i), topHatBeta(i + 1), t) * exp(-2.0 * q);
            normal = q > 1.0e-6 ? normalize(off) : vec3(0.0, 1.0, 0.0);
        }
    }
    if (best > 4.0) beta = 0.0;
    float radius = Umbrella.w;
    if (radius > 0.0) {
        vec3 rel = p - Umbrella.xyz;
        float s = length(rel.xz) / radius;
        if (s < 1.0) {
            float halfThick = UmbrellaShape.x * sqrt(1.0 - s * s);
            if (abs(rel.y) < halfThick && UmbrellaShape.y > beta) {
                beta = UmbrellaShape.y;
                normal = normalize(vec3(rel.x / radius, rel.y / max(UmbrellaShape.x, 1.0e-3), rel.z / radius));
            }
        }
    }
    return beta;
}

// Interleaved gradient noise (Jimenez 2014): the start of each ray is jittered inside its first
// step, so the fixed step count gives noise, not bands.
float jitter(vec2 pixel) {
    return fract(52.9829189 * fract(dot(pixel, vec2(0.06711056, 0.00583715))));
}

void main() {
    vec3 nearPoint = viewPoint(1.0);
    vec3 farPoint = viewPoint(0.5);
    vec3 dir = normalize(mat3(ViewToWorld) * (farPoint - nearPoint));
    vec3 origin = mat3(ViewToWorld) * nearPoint - Vent.xyz;

    float device = texture(DepthSampler, texCoord).r;
    float sceneDistance = device > 0.0 ? length(viewPoint(device) - nearPoint) : NO_DEPTH;

    // the ray inside the column's box
    vec3 inv = 1.0 / dir;
    vec3 t0 = (BoxMin.xyz - origin) * inv, t1 = (BoxMax.xyz - origin) * inv;
    vec3 lo = min(t0, t1), hi = max(t0, t1);
    float enter = max(max(max(lo.x, lo.y), lo.z), 0.0);
    float exit = min(min(min(hi.x, hi.y), hi.z), sceneDistance);
    if (exit <= enter) discard;

    int steps = int(BoxMin.w);
    float ds = (exit - enter) / float(steps);
    float t = enter + ds * jitter(gl_FragCoord.xy);
    float transmittance = 1.0, firstHit = -1.0;
    vec3 colour = vec3(0.0);
    for (int i = 0; i < steps; i++) {
        vec3 normal;
        float beta = extinction(origin + t * dir, normal);
        if (beta > 0.0) {
            float absorbed = 1.0 - exp(-beta * ds);
            float lit = 0.6 + 0.4 * SunDir.w * max(dot(normal, SunDir.xyz), 0.0);
            colour += transmittance * absorbed * Albedo.rgb * Ambient.rgb * lit;
            if (firstHit < 0.0) firstHit = t;
            transmittance *= 1.0 - absorbed;
            if (transmittance < 0.004) break;
        }
        t += ds;
    }
    float alpha = 1.0 - transmittance;
    if (alpha <= 0.0) discard;
    // water, lava, blindness: the environmental fog hides the column as it hides terrain
    float fog = linear_fog_value(firstHit, FogEnvironmentalStart, FogEnvironmentalEnd) * FogColor.a;
    fragColor = vec4(mix(colour, FogColor.rgb * alpha, fog), alpha);
}
