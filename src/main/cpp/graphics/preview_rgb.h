#pragma once

#include <algorithm>
#include <cstdint>

namespace preview_rgb {
// Only tight, opaque RGBA_8888 captures qualify. The fourth byte must be
// recoverable exactly, even when the Bitmap metadata says it is opaque.
inline bool opaque(const uint8_t* pixels, int count) {
    for (int i = 0; i < count; ++i) {
        if (pixels[4 * i + 3] != 255) return false;
    }
    return count > 0;
}

// Use short JNI array regions. Pinning a full preview while restoring it
// can stall GC, and GetByteArrayElements may allocate a second full copy.
template<bool Encode, typename Transfer>
bool transfer(uint8_t* pixels, int count, Transfer region) {
    constexpr int block = 2048;
    uint8_t rgb[3 * block];
    for (int base = 0; base < count; base += block) {
        const int n = std::min(block, count - base);
        auto* rgba = pixels + base * 4;
        if constexpr (!Encode) {
            if (!region(3 * base, n * 3, rgb)) return false;
        }
        for (int i = 0; i < n; ++i) {
            if constexpr (Encode) {
                rgb[3*i] = rgba[4*i];
                rgb[3*i+1] = rgba[4*i+1];
                rgb[3*i+2] = rgba[4*i+2];
            } else {
                rgba[4*i] = rgb[3*i];
                rgba[4*i+1] = rgb[3*i+1];
                rgba[4*i+2] = rgb[3*i+2];
                rgba[4*i+3] = 255;
            }
        }
        if constexpr (Encode) {
            if (!region(3 * base, n * 3, rgb)) return false;
        }
    }
    return count > 0;
}
}  // namespace preview_rgb
