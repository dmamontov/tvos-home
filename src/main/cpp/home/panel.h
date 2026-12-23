#pragma once
#include "graphics/artwork.h"
#include <stdlib.h>

namespace artwork {
// Match the four successive source-over operations on Android 9. Rounding
// between taps and skipping missing neighbours at the image boundary matter.
template<unsigned Weight>
inline void tap(uint8_t* __restrict dest, const uint8_t* __restrict src, int n) {
    for (int k = 0; k < n; ++k)
        dest[k] = (dest[k] * (256 - Weight) + src[k] * Weight) >> 8;
}

inline bool panel(Image src) {
    int w = src.width, h = src.height;
    if (w < 3 || h < 3 || w > 2048 || h > 2048 || src.stride < size_t(w) * 4) return false;
    for (int y = 0; y < h; ++y) {
        const auto* row = src.pixel(0, y);
        for (int x = 0; x < w; ++x) if (row[x * 4 + 3] != 255) return false;
    }
    const int n = w * 4;
    auto* rows = static_cast<uint8_t*>(malloc(size_t(n) * 5));
    if (!rows) return false;
    // Produce horizontal rows two ahead. Write the vertical result directly
    // into the original surface once the neighbours have been read.
    auto line = [&](int y) { return rows + (y % 5) * n; };
    for (int y = 0; y < h + 2; ++y) {
        if (y < h) {
            const auto* in = src.pixel(0, y);
            auto* out = line(y);
            memcpy(out, in, n);
            tap<103>(out + 4, in, n - 4);
            tap<74>(out, in + 4, n - 4);
            tap<18>(out + 8, in, n - 8);
            tap<17>(out, in + 8, n - 8);
        }
        if (y < 2) continue;
        const int i = y - 2;
        auto* out = src.pixel(0, i);
        memcpy(out, line(i), n);
        if (i > 0) tap<103>(out, line(i - 1), n);
        if (i + 1 < h) tap<74>(out, line(i + 1), n);
        if (i > 1) tap<18>(out, line(i - 2), n);
        if (i + 2 < h) tap<17>(out, line(i + 2), n);
    }
    free(rows);
    return true;
}
} // namespace artwork
