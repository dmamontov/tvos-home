#pragma once
#include <stdint.h>
#include <string.h>

namespace cutout {
// Only used with private, unscaled sRGB layers. Each pair is a row-major
// offset and either a mask run length or a raw premultiplied pixel with
// its high bit set. A fringe alpha is always in 1..7, so that bit is free.
constexpr int Header = 4, Limit = 32768, MaxSide = 4096;

inline int encode(const uint8_t* rgba, int w, int h, uint32_t stride, int32_t* out, int capacity) {
    if (!rgba || !out || w <= 0 || w > MaxSide || h <= 0 || h > MaxSide
            || stride < uint32_t(w * 4) || capacity < Header || capacity > Limit) return 0;
    int n = Header, top = h, bottom = 0;
    for (int y = 0; y < h; ++y) {
        const uint8_t* row = rgba + size_t(y) * stride;
        for (int x = 0; x < w;) {
            int alpha = row[4*x + 3];
            if (!alpha) { ++x; continue; }
            if (n > capacity - 2) return 0;
            out[n++] = y*w + x;
            if (alpha >= 8) {
                int start = x++;
                while (x < w && row[4*x + 3] >= 8) ++x;
                out[n++] = x - start;
            } else {
                const uint8_t* p = row + 4*x++;
                out[n++] = int32_t(0x80000000u | (alpha << 24) | (p[2] << 16) | (p[1] << 8) | p[0]);
                if (y < top) top = y;
                bottom = y + 1;
            }
        }
    }
    out[0] = w;
    out[1] = h;
    out[2] = bottom ? top : 0;
    out[3] = bottom;
    return n;
}

// Called only with the successful output of encode, after the Java copy
// has succeeded. Failed compaction must leave the original source intact.
inline void detachFringe(uint8_t* rgba, uint32_t stride, const int32_t* data, int n) {
    const int w = data[0];
    for (int i = Header; i < n; i += 2) {
        if (data[i+1] >= 0) continue;
        int at = data[i];
        memset(rgba + size_t(at / w) * stride + (at % w) * 4, 0, 4);
    }
}

// Decode into a fresh zeroed bitmap. Rasterize only the visible mask or
// the rows containing faint pixels, never another full RGBA foreground.
inline bool render(const int32_t* data, int n, uint8_t* dst, uint32_t stride, int left, int top,
                   int width, int height, bool mask) {
    if (!data || !dst || n < Header || n > Limit || (n & 1)) return false;
    const int w = data[0], h = data[1];
    if (w < 1 || w > MaxSide || h < 1 || h > MaxSide ||
            width < 1 || height < 1 || left < 0 || top < 0 ||
            left > w - width || top > h - height || stride < uint32_t(width * (mask ? 1 : 4)))
        return false;
    for (int i = Header; i < n; i += 2) {
        const int at = data[i], value = data[i+1];
        if (at < 0 || at >= w*h || !value) return false;
        int x = at % w, y = at / w;
        if (value > w - x) return false;
        if (y < top || y >= top + height || (value > 0) != mask) continue;
        uint8_t* row = dst + size_t(y - top) * stride;
        if (mask) {
            const int begin = x > left ? x : left;
            const int end = x + value < left + width ? x + value : left + width;
            if (end > begin) memset(row + (begin - left), 255, end - begin);
        } else if (x >= left && x < left + width) {
            const uint32_t pixel = uint32_t(value) & 0x7fffffff;
            if ((pixel >> 24) < 1 || (pixel >> 24) > 7) return false;
            uint8_t* p = row + 4*(x-left);
            p[0] = uint8_t(pixel);
            p[1] = uint8_t(pixel >> 8);
            p[2] = uint8_t(pixel >> 16);
            p[3] = uint8_t(pixel >> 24);
        }
    }
    return true;
}
} // namespace cutout
