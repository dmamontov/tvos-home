#pragma once
#include <stdint.h>
#include <string.h>

namespace media {
// Search Annex B access units. Each 00 00 01 must have a following header.
inline bool startsVideo(const uint8_t* data, size_t size, bool hevc) {
    if (!data || size < 4) return false;
    const auto* end = data + size - 1;
    const auto* p = data + 2;
    while (p < end) {
        p = static_cast<const uint8_t*>(memchr(p, 1, end - p));
        if (!p) break;
        if (p[-2] == 0 && p[-1] == 0) {
            unsigned type = hevc ? (p[1] >> 1) & 63 : p[1] & 31;
            if (hevc ? (type >= 16 && type <= 21) || type == 32 || type == 33
                     : type == 5 || type == 7) return true;
        }
        ++p;
    }
    return false;
}

// The caller validates the entire plane including its possibly short last row.
inline bool visible(const uint8_t* data, int w, int h, size_t pitch) {
    int lit = 0, low = 255, high = 0;
    const int step = h < 24 ? 1 : h / 24;
    for (int y = h / 8; y < h * 7 / 8; y += step) {
        const auto* row = data + y * pitch;
        for (int x = w / 8; x < w * 7 / 8; x += step) {
            const auto* p = row + x * 4;
            int v = p[0] > p[1] ? p[0] : p[1];
            if (p[2] > v) v = p[2];
            if (v > 22) ++lit;
            if (v < low) low = v;
            if (v > high) high = v;
            if (lit >= 30 && high - low >= 12) return true;
        }
    }
    return false;
}
} // namespace media
