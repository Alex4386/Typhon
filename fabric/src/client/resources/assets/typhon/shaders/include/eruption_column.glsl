#ifndef TYPHON_ERUPTION_COLUMN_GLSL
#define TYPHON_ERUPTION_COLUMN_GLSL

// One eruption column, packed by ColumnBlock (fabric client). Lengths are blocks; "vent frame" is
// world axes with the vent's top at the origin; "camera frame" is world axes with the camera at it.
layout(std140) uniform TyphonColumn {
    mat4 ViewToWorld;    // inverse of the camera's view rotation
    vec4 Vent;           // xyz the vent in the camera frame, w the number of centreline points
    vec4 BoxMin;         // vent frame; w the ray steps
    vec4 BoxMax;         // vent frame
    vec4 Umbrella;       // xyz the umbrella's centre (vent frame), w its radius (0: none)
    vec4 UmbrellaShape;  // x half its thickness at the axis, y its extinction per block
    vec4 Albedo;         // rgb
    vec4 SunDir;         // xyz towards the sun, w its strength
    vec4 Ambient;        // rgb the sky's light on clouds
    vec4 Points[16];     // xyz the axis (vent frame), w the top-hat radius
    vec4 Beta[4];        // top-hat extinction per block at each point, four to a vec4
};

#endif
