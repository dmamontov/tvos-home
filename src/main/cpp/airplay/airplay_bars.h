#pragma once

namespace airplay {
struct Placement { float x, y; };

// Always use a single scale and a centered quad. Size depends only on
// geometry and the selected mode, never on any pixel or player overlay.
inline Placement fit(int w, int h, int sw, int sh, bool fillHeight) {
    if (w<=0 || h<=0 || sw<=0 || sh<=0) return {0,0};
    const float sx=float(sw)/w, sy=float(sh)/h;
    const float scale=(fillHeight && w>h && sw>sh) ? sy : (sx<sy ? sx : sy);
    return {w*scale/sw, h*scale/sh};
}
}
