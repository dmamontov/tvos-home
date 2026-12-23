#pragma once
#include "home/layout.h"
#include <string.h>

namespace scene {
// The lower byte drives the full-screen draw. The upper byte selects
// the matching glass sample and changes at the exact halfway point.
inline int fade(float progress, int before, bool covered) {
    const int done = (8 << 8) | 255;
    int state = !(progress > 0) ? 0 : progress >= 1 ? done :
            (int(progress * 8) << 8) | layout::rounded(255.f * progress);
    // Keep advancing the glass even while the opaque grid hides the photo.
    if (!covered && state != before) state |= 1 << 24;
    return state;
}

// Android supplies the UTC offset for this instant, including DST. Use
// floor division before the epoch and never add the offset to a full
// 64-bit timestamp. Low 11 bits are local minute, next two are greeting.
inline int64_t clockKey(int64_t millis, int32_t offset) {
    constexpr int day = 86400000;
    int64_t days = millis / day;
    int64_t time = millis % day + offset;
    days += time / day;
    time %= day;
    if (time < 0) { time += day; --days; }
    int minute = int(time / 60000);
    int greeting = minute < 300 || minute >= 1320 ? 0 : minute < 720 ? 1 : minute < 1080 ? 2 : 3;
    return days * 8192 + greeting * 2048 + minute;
}

// Photo level 0 draws the original, level 1 uses the full thumbnail.
// The last level on each side of the transition is a solid one-pixel texture.
constexpr int MaxLevels = 16;
inline void fadePlan(int32_t* out, int photos, int grids) {
    for (int i = 0; i < photos; ++i) {
        int scale = i ? photos + 1 - i : 0;
        bool solid = i == photos - 1;
        out[3*i] = solid ? 1 : 64 * scale;
        out[3*i + 1] = solid ? 1 : 36 * scale;
        out[3*i + 2] = layout::rounded(255.f * i / (photos - 1));
    }
    for (int i = 0; i < grids; ++i)
        out[3*photos + i] = layout::rounded(255.f * i / (grids - 1));
}

// A single JNI call selects both artwork frames and the dock shade.
// Low bytes: dock tint, fallback shade, photo index, grid index.
// High nibble: redraw, visible, covers wallpaper, fading photo.
inline int32_t transition(float mix, float before, bool single, bool art, bool ambient,
                          int photos, int grids) {
    int result = layout::rounded(228.f * mix);
    bool visible = mix > 0.f;
    if (visible) result |= 1 << 25;
    if (art && !ambient && (mix == 1.f || (single && visible))) result |= 1 << 26;
    if (!single) return result;
    if (mix < .76f) {
        result |= (1 << 27) | (1 << 24) | (layout::tint(mix, 256) << 8);
        result |= layout::tint(mix, photos) << 16;
    } else {
        int grid = layout::tint(mix, grids);
        result |= grid << 20;
        if (before < .76f || grid != layout::tint(before, grids)) result |= 1 << 24;
    }
    return result;
}

// Match Android's two-keyframe FloatEvaluator, including a reversal from
// the last displayed value. Return the float bits and the draw flags together.
inline int64_t slide(float start, float end, float fraction, float before,
                     bool single, bool art, bool ambient, int photos, int grids) {
    float mix = start + fraction * (end - start);
    if (!(mix >= 0 && mix <= 1 && before >= 0 && before <= 1)
            || photos < 2 || photos > MaxLevels || grids < 2 || grids > MaxLevels) return -1;
    uint32_t bits;
    memcpy(&bits, &mix, sizeof(bits));
    return int64_t((uint64_t(bits) << 32) |
            uint32_t(transition(mix, before, single, art, ambient, photos, grids)));
}

// Fractional destination for Canvas.drawBitmap. Keep the original multiply
// and add order, including the far edge of a scaled portrait image.
inline void wallpaper(float* out, int sw, int sh, int w, int h, bool cover) {
    float sx = w / float(sw), sy = h / float(sh);
    float scale = cover ? fmaxf(sx, sy) : fminf(1.f, fminf(sx, sy));
    float dw = sw * scale, dh = sh * scale;
    out[0] = cover ? (w - dw) * .5f : 0.f;
    out[1] = cover ? (h - dh) * .5f : 0.f;
    out[2] = out[0] + dw;
    out[3] = out[1] + dh;
}

// The editor keeps exact whole percentages between key presses. Rebuild
// the same fractional Canvas rectangle at either preview or export size.
enum IconAction { Draw, Previous, Next, ZoomOut, ZoomIn, Reset, Left, Right, Up, Down };
inline int editIcon(float* frame, int action, int colors, bool rounded,
                    int sw, int sh, int w, int h) {
    float zoom = frame[0], x = frame[1], y = frame[2], color = frame[3];
    if (sw <= 0 || sh <= 0 || w <= 0 || h <= 0 || colors < 1 || colors > 65536
            || !(zoom >= 25 && zoom <= 300 && x >= -80 && x <= 80
                 && y >= -80 && y <= 80 && color >= 0 && color < colors)) return -1;
    switch (action) {
        case Draw: break;
        case Previous: color = color == 0 ? float(colors - 1) : color - 1; break;
        case Next: color = color + 1 == colors ? 0 : color + 1; break;
        case ZoomOut: zoom = fmaxf(25, zoom - 8); break;
        case ZoomIn: zoom = fminf(300, zoom + 8); break;
        case Reset: zoom = 100; x = y = color = 0; break;
        case Left: x = fmaxf(-80, x - 4); break;
        case Right: x = fminf(80, x + 4); break;
        case Up: y = fmaxf(-80, y - 4); break;
        case Down: y = fminf(80, y + 4); break;
        default: return -1;
    }
    if (action != Draw && zoom == frame[0] && x == frame[1] && y == frame[2]
            && color == frame[3]) return 0;
    frame[0] = zoom;
    frame[1] = x;
    frame[2] = y;
    frame[3] = color;
    float base = fmaxf(w / float(sw), h / float(sh)) * (rounded ? 1.06f : 1.f);
    float scale = base * (zoom / 100.f);
    float dw = sw * scale, dh = sh * scale;
    frame[4] = (w - dw) * .5f + (x / 100.f) * w;
    frame[5] = (h - dh) * .5f + (y / 100.f) * h;
    frame[6] = frame[4] + dw;
    frame[7] = frame[5] + dh;
    return 1;
}

inline uint64_t crop(int bw, int bh, int w, int h) {
    float scale = fmaxf(float(w) / bw, float(h) / bh);
    float sw = w / scale, sh = h / scale;
    int x = layout::rounded((bw - sw) * .5f), y = layout::rounded((bh - sh) * .5f);
    if (x < 0) x = 0;
    if (y < 0) y = 0;
    int r = layout::rounded(x + sw), b = layout::rounded(y + sh);
    return (uint64_t(x) << 48) | (uint64_t(y) << 32)
        | (uint64_t(r > bw ? bw : r) << 16) | uint64_t(b > bh ? bh : b);
}

inline float align(int mode, float width, float measured, float margin, float preset, float unit) {
    if (mode == 1) return margin * unit;
    if (mode == 2) return width - measured - margin * unit;
    if (mode == 3) return preset * unit;
    return (width - measured) * .5f;
}

constexpr int ClockFields = 16;

// Paint supplies measured bounds and advances. Keep all arithmetic in the
// same order as the platform layout, including scaling after the colon gap.
inline void clock(float (&out)[ClockFields], int width, float u, int mode, bool customRight, float dateTop,
                  float clockTop, float dateLeft, float clockLeft, float pixels, int digitTop,
                  float advance, int digits, int style, float greeting, float date) {
    bool duo = style == 1;
    float top = customRight ? 62.f : 19.f;
    float dateY = fmaxf((46.f + top) * u, (dateTop + top) * u);
    float cap = fmaxf(pixels * .68f, -float(digitTop));
    float y = fmaxf((clockTop + top) * u, dateY + 14.f * u);
    float text = style == 0 ? advance * digits :
        (advance * (float(digits) - 1.f) + (duo ? 20.f : 24.f) * u) * (duo ? .86f : 1.f);
    out[0] = dateY;
    out[1] = dateY - 20.f * u;
    out[2] = cap;
    out[3] = y;
    out[4] = y + cap * (style == 0 ? 1.f : 1.24f);
    out[5] = text;
    out[6] = align(mode, width, text, 48.f, clockLeft, u);
    out[7] = align(mode, width, greeting, 52.f, dateLeft, u);
    out[8] = align(mode, width, date, 52.f, dateLeft, u);
    out[9] = fmaxf(1.4f, (duo ? 1.8f : 1.f) * u);
    out[10] = advance;
    if (style == 0) {
        for (int i = 11; i < ClockFields; ++i) out[i] = 0;
        return;
    }
    // Duo places the minutes in local coordinates before transforming the
    // path. Rounded draws both groups directly at their final positions.
    const float hours = advance * (float(digits) - 3.f);
    const float gap = (duo ? 20.f : 24.f) * u;
    const float dotHeight = duo ? cap * 1.24f : cap;
    out[11] = duo ? hours + gap : out[6] + hours + gap;
    out[12] = duo ? out[6] + .86f * (hours + gap * .5f) : out[6] + hours + gap * .5f;
    out[13] = (duo ? dotHeight : pixels) * .048f;
    out[14] = out[4] - dotHeight * (duo ? .65f : .68f);
    out[15] = out[4] - dotHeight * (duo ? .36f : .42f);
}
} // namespace scene
