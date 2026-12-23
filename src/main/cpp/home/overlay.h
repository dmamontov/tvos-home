#pragma once
#include "system/display.h"
#include <string.h>

namespace overlay {
using layout::rounded;

// Anchor the tray at Home even while its content moves into the library.
// Use the current translation when reversing an unfinished transition.
inline void position(int* out, bool expanded, float unit, int viewport, int tray, int top,
                     int rowBottom, int rowHeight, int scroll, int label, int padding,
                     float translation, int fullMs) {
    int below = viewport - rowBottom + scroll;
    float center = expanded
        ? rowHeight * (1.224f - 1.f) * .5f + rounded(16 * unit) - rounded(2 * unit) - label / 2.f
        : float(padding);
    float caption = center - below;
    int home = viewport > tray ? viewport - tray : 0;
    int library = rounded(30 * unit) - top;
    int target = expanded ? library : home;
    int travel = home > library ? home - library : library - home;
    memcpy(out, &caption, sizeof(float));
    out[1] = top + home;
    out[2] = target;
    out[3] = fullMs > 0 ? layout::slide(fullMs, target - translation, travel) : 0;
}

// Row height, tray, edge lift, second-row reveal, vertical gap, then
// horizontal gaps. Round absolute positions so the final edge stays fixed.
constexpr int RowHeader = 5, RowLimit = 64;
inline void row(int* out, int cols, int width, int tile, int px, int py, float unit) {
    const int height = rounded(tile * .60f);
    const float lift = (1.224f - 1.f);
    const int extension = rounded(tile * lift * .5f - height * lift * .5f) + py - px;
    out[0] = height;
    out[1] = height + 2 * py;
    out[2] = extension > 0 ? extension : 0;
    out[3] = py + rounded(16.f * unit) - rounded(55.f * unit);
    out[4] = rounded(55.f * unit);
    out[RowHeader] = 0;
    int prev = 0;
    for (int col = 1; col < cols; ++col) {
        int pos = rounded(col * (width - tile) / float(cols - 1));
        out[RowHeader + col] = pos - prev - tile;
        prev = pos;
    }
}

// Shadow, raised card and the source rectangle projected onto the card.
// Keep the multiply/divide order for fractional heights on the TV renderer.
constexpr int DockFloats = 12;
inline void dock(float* a, int w, int h, int sw, int sh, int mw, int mh,
                 int l, int t, int r, int b) {
    const float pad = w / 100.f;
    a[0] = -22 * pad;
    a[1] = -18 * pad;
    a[2] = w + 22 * pad;
    a[3] = h + 28 * pad;
    const int top = rounded(sw * .18f);
    a[4] = -rounded(sw * .22f) * (w / float(sw));
    a[5] = -top * h / float(sh);
    a[6] = w - a[4];
    a[7] = a[5] + (sh + top + rounded(sw * .28f)) * (h / float(sh));
    const float sx = w / float(mw), sy = h / float(mh);
    a[8] = l * sx;
    a[9] = t * sy;
    a[10] = r * sx;
    a[11] = b * sy;
}

// A fading group can distribute its alpha to separate GPU layers only when
// their full extents (including both sides of a rapid focus reversal) are
// disjoint. Leave a pixel for texture filtering on each side of each tile.
inline bool separated(const int32_t* panel, float unit) {
    struct Box { float left, top, right, bottom; };
    Box seen[7];
    int n = 0;
    for (int i = 0; i < 7; ++i) {
        const auto* cell = panel + 2 + 4 * i;
        if (cell[0] < 0) continue;
        if (cell[2] <= 0 || cell[3] <= 0) return false;
        float extra = i ? fminf(.16f, 5.f * unit / cell[2]) : 7.f * unit / cell[2];
        float x = extra * .5f * cell[2] + 1, y = extra * .5f * cell[3] + 1;
        Box b{cell[0] - x, cell[1] - y, cell[0] + cell[2] + x, cell[1] + cell[3] + y};
        for (int j = 0; j < n; ++j) {
            const Box& a = seen[j];
            if (a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom) return false;
        }
        seen[n++] = b;
    }
    return n != 0;
}

// Header in screen pixels followed by the optional two-column profile list.
// Adjacent positions are rounded from design units independently.
constexpr int Header = 11, MaxProfiles = 128;

inline float ease(float x) {
    float i = 1.f - x;
    return 1.f - i * i * i;
}

// Three sets of (left, top, right, bottom, white): start, target, current.
// The coverage outputs reuse the already consumed pairs of button edges.
inline void profileFrame(float* data, int count, float p) {
    float* dest = data + 5;
    float* box = data + 10;
    if (p < 0) {
        memcpy(box, dest, 5 * sizeof(float));
    } else {
        bool forward = dest[0] > data[0];
        float lead = ease(fminf(1.f, p / .75f));
        float trail = ease(fmaxf(0.f, (p - .2f) / .8f));
        box[0] = data[0] + (dest[0] - data[0]) * (forward ? trail : lead);
        box[1] = data[1] + (dest[1] - data[1]) * p;
        box[2] = data[2] + (dest[2] - data[2]) * (forward ? lead : trail);
        box[3] = data[3] + (dest[3] - data[3]) * p;
        box[4] = data[4] + (dest[4] - data[4]) * ease(p);
    }
    for (int i = 0; i < count; ++i) {
        float l = data[15 + 2 * i], r = data[16 + 2 * i];
        float overlap = fmaxf(0.f, fminf(box[2], r) - fmaxf(box[0], l));
        data[15 + i] = (r > l ? fminf(1.f, overlap / (r - l)) : 0.f) * box[4];
    }
}
inline void tabs(int32_t* out, float unit, bool memory, bool bluetooth, int profiles, bool monitor = true) {
    int steps = 2 + int(memory) + int(bluetooth);
    int diameter = rounded(26 * unit);
    int right = rounded(223 * unit) - diameter;
    out[0] = diameter;
    out[10] = right - rounded((steps + int(monitor)) * 30 * unit);
    out[1] = out[10] - rounded(5 * unit);
    out[2] = right - rounded(steps * 30 * unit);
    out[3] = right - rounded(90 * unit);
    out[4] = right;
    out[5] = right - rounded(60 * unit);
    out[6] = right - rounded(30 * unit);
    int w = rounded(216 * unit), col = rounded(102 * unit), top = rounded(46 * unit);
    out[7] = w;
    out[8] = col;
    out[9] = top + rounded(((profiles + 1) / 2) * 114 * unit);
    for (int i = 0; i < profiles; ++i) {
        out[Header + 2 * i] = w - (2 - i % 2) * col;
        out[Header + 2 * i + 1] = top + rounded((i / 2) * 114 * unit);
    }
}

// Shared by the row, cards and Close All. Keep the two signed margins
// independent: Math.round(-x) need not equal -Math.round(x).
constexpr int DeckSize = 19;
inline void deck(int32_t* out, int screen, int height, float unit) {
    int w = display::preview(screen, height, false), h = rounded(w * 9.f / 16.f);
    int side = (screen - w) / 2, vertical = (height - h) / 2;
    int bias = rounded(45 * unit);
    if (bias > side) bias = side;
    int badge = rounded(48 * unit), badgeH = rounded(29 * unit), gap = rounded(8 * unit);
    int title = w - rounded(64 * unit) - badge - rounded(10 * unit);
    int minimum = rounded(80 * unit);
    int top = vertical - badgeH - gap;
    out[0] = w; out[1] = h;
    out[2] = side + bias; out[3] = side - bias;
    out[4] = top < 0 ? 0 : top; out[5] = vertical;
    out[6] = badge; out[7] = badgeH; out[8] = gap;
    out[9] = rounded(6 * unit); out[10] = title < minimum ? minimum : title;
    out[11] = rounded(11.5f * unit);
    out[12] = rounded(w * -.06f); out[13] = rounded(w * .06f) + rounded(40 * unit);
    out[14] = rounded(84 * unit); out[15] = rounded(32 * unit);
    out[16] = rounded(12 * unit); out[17] = rounded(38 * unit);
    out[18] = layout::lastWarm(screen, w, w + out[12]);
}

// A negative result requests Android's fallback. Zero selects type instead
// of enlarging a tiny raster. Otherwise return the four rounded edges.
inline int64_t logo(int w, int h, int iw, int ih, bool symbol) {
    if (w <= 0 || h <= 0 || w > 32767 || h > 32767 || iw <= 0 || ih <= 0) return -1;
    float cx = w * .5f, cy = h * .5f, dx, dy;
    if (symbol) {
        dy = h * .05f;
        dx = dy * (iw / float(ih));
        if (dx > cx || cx + dx > 32767.f) return -1;
    } else {
        float scale = fminf(1.f, fminf(.24f * w / iw, .148f * h / ih));
        float dw = iw * scale, dh = ih * scale;
        if (dw < w * .065f || dh < h * .04f) return 0;
        dx = dw / 2; dy = dh / 2;
    }
    return int64_t(rounded(cx - dx)) << 48 | int64_t(rounded(cy - dy)) << 32 |
           int64_t(rounded(cx + dx)) << 16 | rounded(cy + dy);
}

// Number of pixels already played as raw float bits. Bit 32 requests a tick.
// Invalid positions and durations are filtered by the caller. Limit the fast
// path to deltas that can safely be converted back to a signed long.
inline int64_t progress(int64_t pos, int64_t duration, int64_t delta, float speed, int width) {
    if (pos < 0 || duration <= 0 || width < 1 || width > 65536 || !isfinite(speed)) return -1;
    bool tick = false;
    if (speed != 0) {
        float advance = float(delta) * speed;
        if (!(advance >= -0x1p62f && advance <= 0x1p62f)) return -1;
        int64_t change = static_cast<int64_t>(advance);
        if (change > 0 && pos > INT64_MAX - change) return -1;
        pos += change;
        tick = pos < duration;
    }
    float fraction = fmaxf(0.f, fminf(1.f, float(pos) / float(duration)));
    float end = width * .055f + (width * .745f) * fraction;
    uint32_t bits;
    memcpy(&bits, &end, sizeof(bits));
    return (int64_t(tick) << 32) | bits;
}
} // namespace overlay
