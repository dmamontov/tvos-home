#pragma once

#include <stdint.h>
#include <string.h>

namespace artwork {

// Inputs are software RGBA_8888 bitmaps with checked strides. Android reports
// opaque sources separately, so their unused alpha channel must be ignored.
struct Image {
    uint8_t* data;
    int width, height;
    size_t stride;
    bool opaque;

    uint8_t* pixel(int x, int y) const {
        return data + stride * y + size_t(x) * 4;
    }

    int alpha(const uint8_t* p) const { return opaque ? 255 : p[3]; }
};

inline bool roundedCorner(Image src) {
    if (src.opaque) return false;
    int x = src.width - 1, y = src.height - 1;
    bool cut = src.pixel(0,0)[3] < 180 || src.pixel(x,0)[3] < 180 ||
               src.pixel(0,y)[3] < 180 || src.pixel(x,y)[3] < 180;
    return cut && src.pixel(src.width/2,0)[3] >= 200 && src.pixel(src.width/2,y)[3] >= 200 &&
           src.pixel(0,src.height/2)[3] >= 200 && src.pixel(x,src.height/2)[3] >= 200;
}

inline uint32_t launchEdge(Image src) {
    if (src.width < 5 || src.height < 5) return 1;
    int w = src.width - 3, h = src.height - 3, r = 0, g = 0, b = 0;
    int xs[] = {2, w, w/2}, ys[] = {2, h};
    for (int x : xs) for (int y : ys) {
        auto p = src.pixel(x, y);
        if (src.alpha(p) != 255) return 1;
        r += p[0]; g += p[1]; b += p[2];
    }
    return 0xff000000u | (r/6 << 16) | (g/6 << 8) | (b/6);
}

inline bool blank(Image src) {
    if (src.opaque) return false;
    int dx = src.width < 24 ? 1 : src.width / 24;
    int dy = src.height < 14 ? 1 : src.height / 14;
    for (int y = 0; y < src.height; y += dy)
        for (int x = 0; x < src.width; x += dx)
            if (src.pixel(x, y)[3] > 8) return false;
    return true;
}

// 0 is an empty icon, 1 asks Android to convert premultiplied channels.
inline uint32_t accent(Image src, bool banner) {
    int r = 0, g = 0, b = 0, count = 0;
    if (!banner && (src.width != 16 || src.height != 16)) return 1;
    for (int j = 0; j < (banner ? 2 : 16); ++j) {
        int y = banner ? (1 + 8 * j) * src.height / 10 : j;
        for (int i = 0; i < (banner ? 5 : 16); ++i) {
            int x = banner ? (i + 1) * src.width / 6 : i;
            auto p = src.pixel(x, y);
            if (!banner && src.alpha(p) < 128) continue;
            if (src.alpha(p) != 255) return 1;
            r += p[0]; g += p[1]; b += p[2]; ++count;
        }
    }
    if (!count) return 0;
    if (banner) {
        int high = r > g ? r : g, low = r < g ? r : g;
        if ((b > high ? b : high) - (b < low ? b : low) < 320) return 0xff000000u;
    }
    return 0xff000000u | (r / count << 16) | (g / count << 8) | (b / count);
}

struct Bounds {
    int left, top, right = 0, bottom = 0;

    explicit Bounds(Image src) : left(src.width), top(src.height) {}
    bool empty() const { return right <= left; }
    void add(int x, int y) {
        if (x < left) left = x;
        if (y < top) top = y;
        if (x >= right) right = x + 1;
        if (y >= bottom) bottom = y + 1;
    }
};

// The two thresholds refer to different icons, not different parts of one
// icon. Only use the soft silhouette if the entire image lacks a solid core.
inline Bounds trim(Image src) {
    Bounds solid(src), soft(src);
    if (src.width <= 0 || src.height <= 0) return solid;
    // Edited icons fill the canvas but retain its alpha flag. Two
    // opposite solid corners already establish all four extrema.
    if (src.opaque || (src.pixel(0, 0)[3] >= 200 &&
                       src.pixel(src.width - 1, src.height - 1)[3] >= 200)) {
        solid.add(0, 0);
        solid.add(src.width - 1, src.height - 1);
        return solid;
    }
    for (int y = 0; y < src.height; ++y) {
        const uint8_t* row = src.pixel(0, y);
        // Once a row contains a solid pixel, only its last solid pixel
        // can still enlarge the rectangle. Ignore the intervening artwork.
        for (int x = 0; x < src.width; ++x) {
            uint8_t a = row[size_t(4) * x + 3];
            if (a < 200) {
                if (a >= 32 && solid.empty()) soft.add(x, y);
                continue;
            }
            solid.add(x, y);
            for (int r = src.width - 1; r >= solid.right; --r) {
                if (row[size_t(4) * r + 3] >= 200) {
                    solid.add(r, y);
                    break;
                }
            }
            break;
        }
    }
    return solid.empty() ? soft : solid;
}

// Partial alpha requires Android's colour conversion. One is neither an
// opaque colour nor the transparent result used when all samples are empty.
inline uint32_t edgeColor(Image src, int u, int v) {
    if (u < 0 || v < 0 || u >= src.width || v >= src.height) return 1;
    unsigned r = 0, g = 0, b = 0, n = 0;
    auto sample = [&](int x, int y) {
        const uint8_t* p = src.pixel(x, y);
        int a = src.alpha(p);
        if (a < 200) return true;
        if (a != 255) return false;
        r += p[0]; g += p[1]; b += p[2]; ++n;
        return true;
    };
    for (int x = u; x < src.width - u; x += src.width < 16 ? 1 : src.width / 16)
        if (!sample(x, v) || !sample(x, src.height - 1 - v)) return 1;
    for (int y = v; y < src.height - v; y += src.height < 16 ? 1 : src.height / 16)
        if (!sample(u, y) || !sample(src.width - 1 - u, y)) return 1;
    return n ? 0xff000000u | (r / n << 16) | (g / n << 8) | (b / n) : 0;
}

inline int distance(const uint8_t* p, const uint8_t* matte) {
    int largest = 0;
    for (int k = 0; k < 3; ++k) {
        int d = int(p[k]) - matte[k];
        if (d < 0) d = -d;
        if (d > largest) largest = d;
    }
    return largest;
}

inline int coverage(const uint8_t* p, const uint8_t* bg, int peak) {
    const int diff = distance(p, bg);
    return diff <= 4 ? 0 : diff >= peak ? 255 : (diff - 4) * 255 / (peak - 4);
}

// The Recents logo can be an already transparent image or an opaque
// single-colour mark. Reject photographic plates, including gradient edges.
inline int logoBounds(Image src, Bounds& box) {
    bool transparent = src.alpha(src.data) == 0;
    int peak = 0;
    if (!transparent) {
        for (int y = 0; y < src.height; ++y) {
            for (int x = 0; x < src.width; ++x) {
                const auto* p = src.pixel(x, y);
                if (src.alpha(p) != 255) return -1;
                int diff = distance(p, src.data);
                if (diff > 8 && (!x || !y || x == src.width - 1 || y == src.height - 1)) return 0;
                if (diff > peak) peak = diff;
            }
        }
        if (peak < 64) return 0;
    }
    for (int y = 0; y < src.height; ++y) {
        for (int x = 0; x < src.width; ++x) {
            const auto* p = src.pixel(x, y);
            if ((transparent ? p[3] : coverage(p, src.data, peak)) >= 12) box.add(x, y);
        }
    }
    // One is the transparent-source sentinel. A real peak is always >= 64.
    return box.empty() ? 0 : transparent ? 1 : peak;
}

inline bool logo(Image src, int left, int top, Image dst, int peak, uint32_t ink) {
    if (left < 0 || top < 0 || left > src.width - dst.width || top > src.height - dst.height
            || (peak != 1 && (peak < 64 || peak > 255))) return false;
    for (int y = 0; y < dst.height; ++y) {
        const auto* row = src.pixel(left, top + y);
        auto* out = dst.pixel(0, y);
        if (peak == 1) {
            memcpy(out, row, dst.width * 4);
            continue;
        }
        for (int x = 0; x < dst.width; ++x) {
            int a = coverage(row + x * 4, src.data, peak);
            for (int k = 0; k < 3; ++k)
                out[x * 4 + k] = (((ink >> (16 - k * 8)) & 255) * a + 127) / 255;
            out[x * 4 + 3] = a;
        }
    }
    return true;
}

inline bool background(const uint8_t* p, const uint8_t* matte) {
    return p[0] == matte[0] && p[1] == matte[1] && p[2] == matte[2];
}

inline bool flatBounds(Image src, Bounds& box) {
    for (int y = 0; y < src.height; ++y) {
        const uint8_t* row = src.pixel(0, y);
        for (int x = 0; x < src.width; ++x) {
            const uint8_t* p = row + 4 * x;
            if (src.alpha(p) != 255) return false;
            if (background(p, src.data)) continue;
            if (x < 2 || x >= src.width - 2 || y < 2 || y >= src.height - 2) return false;
            box.add(x, y);
        }
    }
    return !box.empty();
}

enum class Copy { FlatMark, WhiteGlyph };

inline bool extract(Image src, int left, int top, Image dst, Copy what) {
    if (left < 0 || top < 0 || left > src.width - dst.width || top > src.height - dst.height)
        return false;
    for (int y = 0; y < dst.height; ++y) {
        const uint8_t* row = src.pixel(left, top + y);
        uint8_t* out = dst.pixel(0, y);
        for (int x = 0; x < dst.width; ++x) {
            const uint8_t* p = row + x * 4;
            uint8_t* d = out + x * 4;
            if (what == Copy::WhiteGlyph) {
                // Premultiplied white has the same value in all four channels.
                memset(d, src.alpha(p), 4);
            } else if (background(p, src.data)) {
                memset(d, 0, 4);
            } else {
                memcpy(d, p, 3);
                d[3] = 255;
            }
        }
    }
    return true;
}

inline int solidCount(Image src, int inset, int size) {
    if (inset < 0 || size <= 0 || inset > src.width - size || inset > src.height - size) return -1;
    int solid = 0;
    for (int y = 0; y < size; ++y) {
        const uint8_t* row = src.pixel(inset, inset + y);
        for (int x = 0; x < size; ++x) solid += src.alpha(row + x * 4) > 128;
    }
    return solid;
}

// Only mutate the private working raster after checking the entire band.
// Return -1 to retain the existing unpremultiplication for soft edges.
inline int wordmark(Image src, int top, int end, bool youtube, Bounds& box) {
    if (top < 0 || top >= end || end > src.height) return -1;
    int ink = 0;
    for (int y = top; y < end; ++y) {
        for (int x = 0; x < src.width; ++x) {
            const uint8_t* p = src.pixel(x, y);
            if (src.alpha(p) != 255) return -1;
            bool mark = youtube ? p[0] < 158 || p[1] < 158 || p[2] < 158
                                : p[0] > 155 && p[1] > 155 && p[2] > 155;
            if (mark) { box.add(x, y); ++ink; }
        }
    }
    if (!ink) return 0;
    for (int y = top; y < end; ++y) {
        for (int x = 0; x < src.width; ++x) {
            uint8_t* p = src.pixel(x, y);
            if (youtube) {
                for (int k = 0; k < 3; ++k) p[k] = p[k] >= 232 ? 255 : p[k] * 255 / 232;
                p[3] = 255;
            } else {
                int v = p[0] < p[1] ? p[0] : p[1];
                if (p[2] < v) v = p[2];
                memset(p, v < 24 ? 0 : v >= 239 ? 255 : (v - 24) * 255 / 215, 4);
            }
        }
    }
    return ink;
}

} // namespace artwork
