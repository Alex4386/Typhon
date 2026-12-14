#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:projection.glsl>

// A screen-filling triangle, as core/screenquad. Each corner also carries the inverse projection of
// its screen point at device depth 0 (vs. 1 the near plane); with the constant third column the
// fragment rebuilds any depth's view-space point exactly, since both are linear on the screen.
layout(location = 0) out vec2 texCoord;
layout(location = 1) out vec4 unprojected;
layout(location = 2) flat out vec4 depthColumn;

void main() {
    vec2 uv = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
    vec2 ndc = uv * 2.0 - 1.0;
    gl_Position = vec4(ndc, 0.0, 1.0);
    texCoord = uv;
    mat4 inverseProjection = inverse(ProjMat);
    unprojected = inverseProjection * vec4(ndc, 0.0, 1.0);
    depthColumn = inverseProjection[2];
}
