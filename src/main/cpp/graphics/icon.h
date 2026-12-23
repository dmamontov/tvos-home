#pragma once
#include <stdint.h>
#include <string.h>

namespace icon {
inline uint32_t le16(const uint8_t* p) {
    return uint32_t(p[0]) | uint32_t(p[1]) << 8;
}
inline uint32_t le32(const uint8_t* p) {
    return le16(p) | (le16(p + 2) << 16);
}

// Only the first 4102 bytes are needed to select one of up to 256 ICO/CUR entries.
inline int64_t entry(const uint8_t* data, int length, int available = 6 + 16 * 256) {
    if (available < 22 || length < 22 || le16(data) || (le16(data + 2) != 1 && le16(data + 2) != 2)) return 0;
    const int count = le16(data + 4);
    if (count < 1 || count > 256) return 0;
    int best = -1;
    int64_t result = 0;
    for (int i = 0; i < count && i * 16 + 22 <= length && i * 16 + 22 <= available; ++i) {
        const auto* record = data + i * 16 + 6;
        const unsigned w = record[0] ? record[0] : 256, h = record[1] ? record[1] : 256;
        const unsigned bits = le16(record + 6);
        const uint32_t size = le32(record + 8), offset = le32(record + 12);
        if (!size || uint64_t(offset) + size > uint32_t(length)) continue;
        const int32_t score = int32_t(w * h * (bits ? bits : 1));
        if (score > best) {
            best = score;
            result = (int64_t(offset) << 32) | size;
        }
    }
    return result;
}

struct Dib {
    int width, height, depth, palette, colors, pixels, pitch, mask, maskPitch;
    bool bottomUp;

    bool init(const uint8_t* header, int start, int size) {
        if (start < 0 || size < 40 || size > INT32_MAX - start || le32(header + 16)) return false;
        const uint32_t info = le32(header);
        if (info < 40 || info > uint32_t(size)) return false;
        width = int32_t(le32(header + 4));
        int64_t total = int32_t(le32(header + 8));
        bottomUp = total > 0;
        height = int((bottomUp ? total : -total) / 2);
        if (width < 1 || height < 1 || width > 2048 || height > 2048) return false;
        depth = le16(header + 14);
        if (depth != 1 && depth != 4 && depth != 8 && depth != 24 && depth != 32) return false;
        colors = depth <= 8 ? int32_t(le32(header + 32)) : 0;
        if (depth <= 8 && colors <= 0) colors = 1 << depth;
        if (colors > 256) return false;
        palette = start + int(info);
        pitch = (width * depth + 31) / 32 * 4;
        maskPitch = (width + 31) / 32 * 4;
        if (int64_t(info) + colors * 4 + pitch * height > size) return false;
        pixels = palette + colors * 4;
        mask = pixels + pitch * height;
        return true;
    }

    void render(uint8_t* dest, const uint8_t* row, const uint8_t* table,
                const uint8_t* bits, bool alpha) const {
        for (int x = 0; x < width; ++x, dest += 4) {
            const uint8_t* color;
            if (depth >= 24) {
                color = row + x * (depth / 8);
            } else {
                int shift = 8 - depth - ((x * depth) & 7);
                int index = (row[(x * depth) / 8] >> shift) & ((1 << depth) - 1);
                color = index < colors ? table + index * 4 : nullptr;
            }
            uint32_t a = depth == 32 ? (alpha ? color[3] : 255)
                                     : (bits[x / 8] & (128 >> (x & 7))) ? 0 : 255;
            for (int c = 0; c < 3; ++c)
                dest[c] = color ? (color[2 - c] * a + 127) / 255 : 0;
            dest[3] = a;
        }
    }
};
} // namespace icon
