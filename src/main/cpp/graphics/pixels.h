#pragma once

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

namespace pixels {

// Draw an integer grid into a fresh RGBA bitmap. Exact module edges and the
// original asymmetric one-pixel remainder are important to the QR reader.
inline bool qr(uint8_t* dst, uint32_t stride, int side, const uint8_t* modules, int count, int border) {
    if (!dst || !modules || side < 1 || side > 8192 || count < 1 || count > 177 ||
            border < 0 || border > 8192 || stride < uint32_t(side) * 4) return false;
    int cell = side / (count + 2 * border);
    if (cell < 1) return false;
    int margin = (side - count * cell) / 2;
    for (int y = 0; y < side; ++y) {
        uint8_t* line = dst + size_t(y) * stride;
        int row = y - margin;
        if (row >= 0 && row < count * cell && row % cell != 0) {
            memcpy(line, line - stride, size_t(side) * 4);
            continue;
        }
        memset(line, 255, size_t(side) * 4);
        if (row < 0 || row >= count * cell) continue;
        const uint8_t* mask = modules + row / cell * count;
        for (int x = 0; x < count; ++x) {
            if (!mask[x]) continue;
            uint8_t* p = line + (margin + x * cell) * 4;
            for (int i = 0; i < cell; ++i, p += 4) p[0] = p[1] = p[2] = 0;
        }
    }
    return true;
}

// Strides and offsets are byte counts. The last row of a projection plane
// can end at its last pixel, with no trailing alignment bytes.
inline bool fits(uint32_t w, uint32_t h, uint32_t stride, unsigned bytes, uint64_t size) {
    uint64_t row = uint64_t(w) * bytes;
    return w && h && stride >= row && uint64_t(h - 1) * stride + row <= size;
}

inline void copyRows(const uint8_t* src, uint32_t pitch, uint8_t* dst, uint32_t stride,
                     uint32_t w, uint32_t h) {
    // Both spans have been checked with fits(). Copy a tight plane in one
    // operation. A padded plane can end at the final visible pixel.
    if (pitch == stride && pitch == size_t(w) * 4) {
        memcpy(dst, src, size_t(pitch) * h);
        return;
    }
    for (uint32_t y = 0; y < h; ++y)
        memcpy(dst + size_t(y) * stride, src + size_t(y) * pitch, size_t(w) * 4);
}

// Match the Java silhouette threshold exactly, including partially transparent edges.
inline void mask(const uint8_t* src, uint32_t pitch, uint8_t* dst, uint32_t stride,
                 uint32_t w, uint32_t h, bool alphaOnly) {
    for (uint32_t y = 0; y < h; ++y) {
        const uint8_t* row = src + size_t(y) * pitch;
        uint8_t* out = dst + size_t(y) * stride;
        if (alphaOnly) {
            for (uint32_t x = 0; x < w; ++x) out[x] = row[4*x + 3] >= 8 ? 255 : 0;
        } else {
            for (uint32_t x = 0; x < w; ++x) {
                out[4*x] = out[4*x + 1] = out[4*x + 2] = 0;
                out[4*x + 3] = row[4*x + 3] >= 8 ? 255 : 0;
            }
        }
    }
}

// A constant divisor lets the 32-bit ARM compiler avoid per-channel software
// division. Keep the same edge clamping and integer rounding on each axis.
template<int R>
inline void blurLine(const uint8_t* line, int n, uint8_t* dst, size_t step) {
    unsigned sums[3] = {};
    for (int i = -R; i <= R; ++i) {
        int j = i < 0 ? 0 : i >= n ? n - 1 : i;
        for (int k = 0; k < 3; ++k) sums[k] += line[j*4 + k];
    }
    for (int i = 0; i < n; ++i) {
        uint8_t* pixel = dst + i * step;
        const uint8_t* old = line + (i > R ? i - R : 0) * 4;
        const uint8_t* next = line + (i + R + 1 < n ? i + R + 1 : n - 1) * 4;
        for (int k = 0; k < 3; ++k) {
            pixel[k] = sums[k] / (2 * R + 1);
            sums[k] = sums[k] - old[k] + next[k];
        }
        pixel[3] = 255;
    }
}

template<int R>
inline void filter(uint8_t* data, int w, int h, size_t pitch, int passes, uint8_t* line) {
    for (int p = 0; p < passes; ++p) {
        for (int y = 0; y < h; ++y) {
            uint8_t* row = data + y * pitch;
            memcpy(line, row, w * 4);
            blurLine<R>(line, w, row, 4);
        }
        for (int x = 0; x < w; ++x) {
            uint8_t* col = data + x * 4;
            for (int y = 0; y < h; ++y) memcpy(line + y * 4, col + y * pitch, 4);
            blurLine<R>(line, h, col, pitch);
        }
    }
}

inline bool blur(uint8_t* data, int w, int h, uint32_t pitch, int radius, int passes,
                 bool requireOpaque = true) {
    if (w < 1 || h < 1 || w > 16384 || h > 16384 || radius < 2 || radius > 5
            || passes < 1 || passes > 8 || !data || !fits(w, h, pitch, 4, SIZE_MAX)) return false;
    // getPixels unpremultiplies transparent pixels. Leave those bitmaps
    // entirely untouched for Android's original colour conversion.
    // An IntArray returned by getPixels already contains straight RGB values.
    for (int y = 0; requireOpaque && y < h; ++y) {
        const uint8_t* row = data + size_t(y) * pitch;
        for (int x = 0; x < w; ++x) if (row[x * 4 + 3] != 255) return false;
    }
    auto* line = static_cast<uint8_t*>(malloc(4 * (w > h ? w : h)));
    if (!line) return false;
    switch (radius) {
        case 2: filter<2>(data, w, h, pitch, passes, line); break;
        case 3: filter<3>(data, w, h, pitch, passes, line); break;
        case 4: filter<4>(data, w, h, pitch, passes, line); break;
        case 5: filter<5>(data, w, h, pitch, passes, line); break;
    }
    free(line);
    return true;
}

} // namespace pixels
