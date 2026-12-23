#pragma once
#include <math.h>
#include <stdint.h>

namespace glass {
inline float clamp(float v, float hi) { return v < 0 ? 0 : v > hi ? hi : v; }
inline unsigned blend(unsigned a, unsigned b, unsigned t) {
    // Two lanes, eight fractional bits per channel.
    constexpr unsigned lanes = 0x00ff00ffu;
    unsigned rb = (a & lanes) * (256-t) + (b & lanes) * t;
    unsigned g = (a & 0xff00u) * (256-t) + (b & 0xff00u) * t;
    return ((rb >> 8) & lanes) | ((g >> 8) & 0xff00u);
}

inline unsigned sample(const int32_t* src, int w, int h, float u, float v) {
    u = clamp(u, float(w-1));
    v = clamp(v, float(h-1));
    int x = int(u), y = int(v);
    unsigned fx = unsigned((u-x)*256), fy = unsigned((v-y)*256);
    const int32_t* a = src + y*w + x;
    const int32_t* b = y+1 < h ? a+w : a;
    int dx = int(x+1 < w);
    return blend(blend(a[0], a[dx], fx), blend(b[0], b[dx], fx), fy);
}

// The CPU only sees the small, already frosted backdrop. Output is a local
// texture, clipped by the same antialiased path as the tint and specular rim.
// The centre samples 1:1. Bend along the local normal of a rounded edge,
// including the corners, with zero slope at the transition to flat glass.
inline bool render(int32_t* pixels, int length, int sw, int sh, int tw, int th,
                   int screenW, int screenH, int left, int top, int w, int h,
                   float radius, float lens) {
    if (!pixels || sw < 1 || sh < 1 || tw < 1 || th < 1 ||
        int64_t(sw)*sh > 65536 || int64_t(tw)*th > 40960 || sw*sh + tw*th > length ||
        screenW < 1 || screenH < 1 || w < 1 || h < 1 || w > 16384 || h > 16384 ||
        !(radius > 0 && radius <= 16384 && lens > 0 && lens <= 1024)) return false;
    int32_t* dst = pixels + sw*sh;
    float half = .5f * (w < h ? w : h);
    bool capsule = radius >= half - .5f;
    float reach = capsule ? half : clamp(radius * 1.48f, half);
    float band = clamp(lens * 2.5f, half * .65f);
    if (!(band >= .25f)) return false;
    float sx = float(sw)/screenW, sy = float(sh)/screenH;
    float stepX = float(w)/tw, stepY = float(h)/th;
    for (int j = 0; j < th; ++j) {
        float y = (j+.5f)*stepY, dy = y < h*.5f ? y : h-y;
        for (int i = 0; i < tw; ++i) {
            float x = (i+.5f)*stepX, dx = x < w*.5f ? x : w-x;
            float nx = 0, ny = 0, distance;
            if (dx < reach && dy < reach) {
                float a = reach-dx, b = reach-dy;
                if (capsule) {
                    distance = reach - sqrtf(a*a+b*b);
                } else {
                    // The continuous corners in Ui.surfacePath approximate a superellipse.
                    distance = reach - sqrtf(sqrtf(a*a*a*a + b*b*b*b));
                    a *= a*a;
                    b *= b*b;
                }
                float inv = 1.f / fmaxf(.00001f, sqrtf(a*a+b*b));
                nx = a*inv;
                ny = b*inv;
            } else if (dx < dy) {
                distance = dx;
                nx = 1;
            } else {
                distance = dy;
                ny = 1;
            }
            if (x > w*.5f) nx = -nx;
            if (y > h*.5f) ny = -ny;
            float t = clamp(1.f-distance/band, 1.f);
            float bend = (1.65f * band) * t*t*(3.f-2.f*t);
            unsigned color = sample(pixels, sw, sh, (left+x+nx*bend)*sx-.5f, (top+y+ny*bend)*sy-.5f);
            // Narrow directional caustic near the lip, with a soft inner shadow.
            if (t > 0) {
                unsigned glint = unsigned((26.f + 9.f*nx + 12.f*ny)*t*t*t);
                color = blend(color, 0, unsigned(40.f*t*(1.f-t)));
                color = blend(color, 0xf3faffu, glint);
            }
            *dst++ = int32_t(color | 0xff000000u);
        }
    }
    return true;
}
} // namespace glass
