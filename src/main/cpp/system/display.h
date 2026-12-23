#pragma once
#include "optimizer/policy.h"
#include <string.h>

namespace display {
using layout::rounded;

constexpr int AudioRows = 128;

// EXIF orientation 1..8. The source drawable starts at (0,0), with its
// local width and height exchanged for the four transposed orientations.
inline void photo(float* m, int tag, int left, int top, int right, int bottom) {
    const bool swap = tag >= 5 && tag <= 8;
    const bool reverseX = tag == 2 || tag == 3 || tag == 6 || tag == 7;
    const bool reverseY = tag == 3 || tag == 4 || tag == 7 || tag == 8;
    const float x = reverseX ? -1.f : 1.f, y = reverseY ? -1.f : 1.f;
    m[0] = swap ? 0 : x;
    m[1] = swap ? x : 0;
    m[2] = float(reverseX ? right : left);
    m[3] = swap ? y : 0;
    m[4] = swap ? 0 : y;
    m[5] = float(reverseY ? bottom : top);
    m[6] = m[7] = 0;
    m[8] = 1;
}

// Keep one discovery tile below the visible devices. Round each candidate
// from the grid origin instead of accumulating a rounded row pitch.
inline int audioCapacity(int span, int gaps, int tile, int space) {
    if (span <= 0 || gaps <= 0) return 1;
    if (span > 1000000 || gaps > 10000 || tile < 0 || tile > 1000000) return -1;
    for (int count = 1; count <= AudioRows; ++count)
        if (rounded((count + 1) * span / float(gaps)) + tile > space) return count;
    return -1;
}

// Input row flags are overwritten in order by their y positions. The first
// four slots give the two headings, discovery and the long-press hint.
inline void audioRows(int32_t* rows, int count, int section, int step) {
    rows[0] = rows[1] = -1;
    int y = 0;
    for (int i = 0; i < count; ++i) {
        int heading = rows[4 + i] ? 0 : 1;
        if (rows[heading] < 0) {
            rows[heading] = y;
            y += section;
        }
        rows[4 + i] = y;
        y += step;
    }
    if (rows[1] < 0) {
        rows[1] = y;
        y += section;
    }
    rows[2] = y;
    rows[3] = y + step;
}

// Java trim() removes code units <= U+0020. Mode 1 keeps internal CRs
// in app labels. Mode 2 shortens a Yandex Station name only in compact UI.
inline int line(uint16_t* s, int size, int mode, bool& changed) {
    int start = 0, end = size;
    while (start < end && s[start] <= 32) ++start;
    while (end > start && s[end - 1] <= 32) --end;
    changed = start != 0 || end != size;
    int n = 0;
    for (int i = start; i < end; ++i) {
        uint16_t c = s[i];
        if (c == '\n' || (mode != 1 && c == '\r')) {
            c = ' ';
            changed = true;
        }
        s[n++] = c;
    }
    constexpr char16_t station[] = u"Яндекс Станция ";
    constexpr int prefix = sizeof(station) / sizeof(*station) - 1;
    if (mode != 2 || n < prefix) return n;
    for (int i = 0; i < prefix; ++i) if (s[i] != station[i]) return n;
    // Delegate unusual regex end-of-line semantics to the platform.
    if (s[n - 1] == 0x85 || s[n - 1] == 0x2028 || s[n - 1] == 0x2029) return -1;
    if (s[n - 5] == ' ') {
        int i = n - 4;
        while (i < n && ((s[i] >= '0' && s[i] <= '9') || (s[i] >= 'a' && s[i] <= 'f') ||
                         (s[i] >= 'A' && s[i] <= 'F'))) ++i;
        if (i == n) n -= 5;
    }
    constexpr int skip = sizeof(u"Яндекс ") / sizeof(char16_t) - 1;
    changed = true;
    for (int i = skip; i < n; ++i) s[i - skip] = s[i];
    return n - skip;
}

// Symbol travel and the specular highlight share the same tilt. A settled
// tile needs neither a highlight nor a second animation.
inline int glint(float* out, int w, int h, float rx, float ry, float fromX, float fromY) {
    float dx = ry / 7.f, dy = -rx / 6.f;
    out[0] = dx * w * .032f;
    out[1] = dy * h * .040f;
    if (dx * fromX + dy * fromY >= 0) return -1;
    float fade = float(sqrt(double(fmaxf(fabsf(dy),fabsf(dx)))));
    float sweep = 2.f * fade - 1.f;
    float x = fromX * w * .16f * sweep, y = fromY * h * .17f * sweep;
    out[2] = w * .17f + x; out[3] = h * .18f + y;
    out[4] = w * .83f + x; out[5] = h * .72f + y;
    return rounded(255 * fade);
}

inline int weatherShape(int code) {
    if (code == 0) return 1;
    if (code == 1 || code == 2) return 2;
    if (code == 45 || code == 48) return 3;
    if (code >= 51 && code <= 57) return 4;
    if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return 5;
    if ((code >= 71 && code <= 77) || code == 85 || code == 86) return 6;
    return code >= 95 ? 7 : 0;
}

inline int firstVisible(int first, int focus, int count, int capacity) {
    int end = count > capacity ? count - capacity : 0;
    if (focus >= count) return end;
    int top = first < focus ? first : focus;
    if (top < focus - capacity + 1) top = focus - capacity + 1;
    return top < 0 ? 0 : top > end ? end : top;
}

inline int sample(int width, int height, int targetWidth, int targetHeight) {
    int ratio = width / (targetWidth > 0 ? targetWidth : 1);
    if (targetHeight > 0 && height / targetHeight < ratio) ratio = height / targetHeight;
    return ratio <= 1 ? 1 : 1 << (31 - __builtin_clz(unsigned(ratio)));
}

// TextureView initially stretches a frame in both directions. Return the
// two exact float scale factors for the center-pivot correction in Android.
inline int64_t videoFit(int w, int h, int frameW, int frameH, bool cover) {
    if (w <= 0 || h <= 0 || frameW <= 0 || frameH <= 0) return 0;
    float sx = w / float(frameW), sy = h / float(frameH);
    float scale = cover ? fmaxf(sx, sy) : fminf(sx, sy);
    float x = frameW * scale / w, y = frameH * scale / h;
    uint32_t a, b;
    memcpy(&a, &x, sizeof(a));
    memcpy(&b, &y, sizeof(b));
    return (int64_t(a) << 32) | b;
}

inline int preview(int screenW, int screenH, bool capture) {
    int w = rounded(screenW * .75f), h = rounded(screenH * 4.f / 3.f);
    int card = w < h ? w : h;
    if (!capture) return card;
    return card < 16 ? 16 : card >= 1440 ? 1440 : ((card + 15) & ~15);
}

inline bool stack(int space, float label, float value, int gap, int compact, int maximum) {
    float available = space - value - gap;
    return value > 0 && (value > maximum || label > 1.8f * available || (value > compact && label > available));
}

// Width left after a 16:9 crop. A zero size represents missing artwork.
inline int coverWidth(int w, int h) {
    if (w < 64 || h < 48) return 0;
    const int64_t crop = int64_t(h) * 16 / 9;
    return crop < w ? int(crop) : w;
}

// Keep the first equal-quality candidate in MediaMetadata priority order.
// Return both its 1-based slot and the threshold for a provider upgrade.
inline int64_t coverChoice(int64_t art, int64_t album, int64_t icon) {
    int best = 0, selected = 0;
    auto consider = [&](int64_t size, int slot) {
        int quality = coverWidth(int32_t(uint64_t(size) >> 32), int32_t(size));
        if (quality > best) {
            best = quality;
            selected = slot;
        }
    };
    consider(art, 1);
    consider(album, 2);
    consider(icon, 3);
    return (int64_t(selected) << 32) | best;
}

// Player rect: inset from x, inset from y and thumbnail height, in 16-bit fields.
// A separate flag distinguishes a thumbnail rounded to zero height from a crop.
inline int64_t player(int w, int h, int bw, int bh) {
    if (w < 1 || h < 1 || bw < 1 || bh < 1 ||
        w > 32767 || h > 32767 || bw > 32767 || bh > 32767) return -1;
    int quality = bw < bh * 16 / 9 ? bw : bh * 16 / 9;
    if (bw * 3 < bh * 4 || quality < (w < 1440 ? w : 1440) / 2) {
        float scale = fminf(1.25f, fminf(h * .54f / bh, w * .74f / bw));
        int height = rounded(bh * scale), top = rounded(h * .35f - height * .5f);
        int half = rounded(bw * scale * .5f);
        return (1LL << 48) | (int64_t(height) << 32) | (int64_t(uint16_t(top)) << 16) | half;
    }
    float scale = fmaxf(float(w) / bw, float(h) / bh);
    int dx = rounded((bw - w / scale) / 2), dy = rounded((bh - h / scale) / 2);
    return (int64_t(uint16_t(dy)) << 16) | uint16_t(dx);
}

inline uint32_t blend(uint32_t a, uint32_t b, float fraction) {
    uint32_t out = 0;
    for (int shift = 0; shift <= 24; shift += 8) {
        int x = (a >> shift) & 255, y = (b >> shift) & 255;
        out |= uint32_t(x + (y - x) * fraction) << shift;
    }
    return out;
}

// Both outputs use the same 4x4 sRGB samples. Avoid locking the composited
// wallpaper, which may invalidate the bitmap generation Android uses for caching.
inline int64_t glass(const int32_t* samples, bool panel, bool menu, int minBlack) {
    int r = 0, g = 0, b = 0;
    float sum = 0, peak = 0;
    for (int i = 0; i < 16; ++i) {
        uint32_t pixel = samples[i];
        int cr = (pixel >> 16) & 255, cg = (pixel >> 8) & 255, cb = pixel & 255;
        r += cr; g += cg; b += cb;
        float l = (.2126f * cr + .7152f * cg + .0722f * cb) / 255.f;
        sum += l;
        peak = fmaxf(peak, l);
    }
    float lum = panel ? (sum / 16.f + peak) * .5f : sum / 16.f;
    uint32_t tint, rim = 0;
    if (panel) {
        int high = r > g ? r : g;
        if (b > high) high = b;
        auto channel = [high](int v) { int c = 255 - (high-v)/11; return c < 96 ? 96 : c; };
        rim = (channel(r) << 16) | (channel(g) << 8) | channel(b);
        float shade = fmaxf(menu ? .48f : .12f, (lum - (menu ? .29f : .35f)) / fmaxf(.01f, lum - .07f));
        float lift = fmaxf(0, 1.f - lum / .16f);
        tint = blend((uint32_t(rounded(255 * shade)) << 24) | 0x111215u, 0x1fb9c5cfu, lift);
    } else if (lum >= .45f) {
        int a = rounded(31 + (fminf(lum,.85f) - .45f) / .4f * 61);
        tint = uint32_t(a > minBlack ? a : minBlack) << 24;
    } else if (minBlack > 0) {
        tint = uint32_t(minBlack) << 24;
    } else {
        tint = (uint32_t(rounded((.45f - fmaxf(lum,.05f)) / .4f * 36)) << 24) | 0xffffffu;
    }
    return (int64_t(rim) << 32) | tint;
}

inline int weather(int code, bool day) {
    switch (code) {
        case 0: return day ? 1 : 2;
        case 1: return day ? 3 : 4;
        case 2: return 5;
        case 3: return 6;
        case 45: case 48: return 7;
        case 51: case 53: case 55: case 56: case 57: return 8;
        case 61: case 63: case 80: case 81: return 9;
        case 65: case 82: return 10;
        case 66: case 67: return 11;
        case 71: case 73: case 75: case 77: case 85: case 86: return 12;
        case 95: case 96: case 99: return 13;
        default: return 0;
    }
}

inline int32_t bits(float x) {
    int32_t value;
    memcpy(&value,&x,sizeof(value));
    return value;
}

// Return the optical size in design units and Android letter spacing.
// Variant 1 is Regular, 2 is Semibold, 3 is Display, bit 2 selects status digits.
inline int64_t typography(float units, int variant) {
    const int face = variant & 3;
    const float small = fmaxf(0, fminf(1, (14.5f - units) / 3.5f));
    const float large = fmaxf(0, fminf(1, (units - 15.5f) / 13.f));
    const float strength = fminf(1, (units - 9.f) / 2.f);
    float spacing = (face == 1 ? -.011f : face == 2 ? -.003f : -.006f)
                    - small * .004f - large * .008f;
    if (face == 3) spacing = .014f - large * .014f;
    if (variant & 4) spacing = -.004f;
    const float scale = face == 3 ? .992f :
            (face == 1 ? .949f : face == 2 ? .958f : .955f) + small * .007f;
    const float adjusted = units * (1.f + strength * (scale - 1.f));
    return int64_t(uint64_t(uint32_t(bits(adjusted))) << 32 | uint32_t(bits(spacing * strength)));
}

// Overwrite the input in place only after taking the extrema of the original
// daily values. Today's displayed range also includes the current temperature.
inline void forecast(int32_t* data, int hours, int days, bool fahrenheit) {
    int current = data[0], low = current, high = current;
    for (int d = 0; d < days; ++d) {
        int i = 4 + d * 4;
        if (low > data[i]) low = data[i];
        if (high < data[i+1]) high = data[i+1];
    }
    if (days) { data[4] = data[1]; data[5] = data[2]; }
    auto position = [low,high](int temp) {
        if (low == high) return 263.5f;
        float fraction = int32_t(uint32_t(temp)-uint32_t(low)) / float(int32_t(uint32_t(high)-uint32_t(low)));
        return 198.5f + fraction * 130.f;
    };
    data[0] = low; data[1] = high; data[2] = bits(position(current));
    for (int d = 0; d < days; ++d) {
        int i = 4 + d * 4;
        int a = data[i], b = data[i+1];
        data[i] = bits(position(a));
        data[i+1] = bits(position(b));
        data[i+2] = int32_t(policy::temperature(a, fahrenheit));
        data[i+3] = int32_t(policy::temperature(b, fahrenheit));
    }
    for (int h = 0; h < hours; ++h) data[24+h] = bits(20.f + 360.f * (h+.5f) / hours);
}
} // namespace display
