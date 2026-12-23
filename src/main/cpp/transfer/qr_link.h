/*
 * Adapted from the bundled QR Code generator library (Java).
 *
 * Copyright (c) Project Nayuki. (MIT License)
 * https://www.nayuki.io/page/qr-code-generator-library
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of
 * this software and associated documentation files (the "Software"), to deal in
 * the Software without restriction, including without limitation the rights to
 * use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
 * the Software, and to permit persons to whom the Software is furnished to do so,
 * subject to the following conditions:
 * - The above copyright notice and this permission notice shall be included in
 *   all copies or substantial portions of the Software.
 * - The Software is provided "as is", without warranty of any kind, express or
 *   implied, including but not limited to the warranties of merchantability,
 *   fitness for a particular purpose and noninfringement. In no event shall the
 *   authors or copyright holders be liable for any claim, damages or other
 *   liability, whether in an action of contract, tort or otherwise, arising from,
 *   out of or in connection with the Software or the use or other dealings in the
 *   Software.
 */
#pragma once
#include <stdint.h>
#include <string.h>
#include <stdlib.h>
#include "common/text.h"

namespace qr_link {
// Single byte-mode segment, medium ECC, boosted within the chosen version.
// Only profiles reachable from MEDIUM after ECC boosting. Each capacity
// excludes the mode, byte count and terminator. The first fit always wins.
struct Profile {
    int capacity, side, level, blocks, parity;
};
constexpr Profile Profiles[] = {
    {7,21,2,1,17}, {11,21,3,1,13}, {14,21,0,1,10}, {20,25,3,1,22},
    {26,25,0,1,16}, {32,29,3,2,18}, {42,29,0,1,26}, {46,33,3,2,26},
    {62,33,0,2,18}, {84,37,0,2,24}, {106,41,0,4,16}, {122,45,0,4,18},
    {152,49,0,4,22}, {180,53,0,5,22}, {213,57,0,5,26}, {251,61,0,5,30},
    {287,65,0,8,22}, {331,69,0,9,22}, {362,73,0,9,24}, {412,77,0,10,24},
    {450,81,0,10,28}, {504,85,0,11,28}, {560,89,0,13,26}, {624,93,0,14,26},
    {666,97,0,16,26}, {711,101,0,17,26}, {779,105,0,17,28}, {857,109,0,18,28},
    {911,113,0,20,28}, {997,117,0,21,28}, {1059,121,0,23,28}, {1125,125,0,25,28},
    {1190,129,0,26,28}, {1264,133,0,28,28}, {1370,137,0,29,28}, {1452,141,0,31,28},
    {1538,145,0,33,28}, {1628,149,0,35,28}, {1722,153,0,37,28}, {1809,157,0,38,28},
    {1911,161,0,40,28}, {1989,165,0,43,28}, {2099,169,0,45,28}, {2213,173,0,47,28},
    {2331,177,0,49,28}
};
constexpr int MaxLength = 2331, Side = 177, MaxWords = 3706;

inline uint8_t multiply(int a, int b) {
    int v = 0;
    for (int i = 7; i >= 0; --i) {
        v = (v << 1) ^ ((v >> 7) * 0x11d);
        if ((b >> i) & 1) v ^= a;
    }
    return uint8_t(v);
}

class Matrix {
    int side = 0;
    // Bit 1 marks a function module, bit 0 stores its colour or the unmasked data.
    // Keep the usual short links on the stack. Allocate both grids together
    // only for larger versions and release them before returning from JNI.
    uint8_t small[2*41*41];
    uint8_t* base = small;

    static int codewords(const Profile& p, const uint8_t* text, int n, uint8_t* out) {
        uint8_t data[MaxLength+3];
        // At version 10 the byte count expands from 8 to 16 bits.
        int header = p.side < 57 ? 1 : 2;
        data[0] = uint8_t(0x40 | (n >> (8*header-4)));
        if (header == 2) data[1] = uint8_t(n >> 4);
        int high = n << 4;
        for (int i = 0; i < n; ++i) {
            data[i+header] = uint8_t(high | (text[i] >> 4));
            high = text[i] << 4;
        }
        data[n+header] = uint8_t(high);
        const int count = p.capacity + header + 1, width = count / p.blocks;
        const int firstLong = p.blocks - count % p.blocks;
        const int start = n + header + 1;
        for (int i = start; i < count; ++i) data[i] = (i-start)%2 ? 0x11 : 0xec;

        uint8_t divisor[30]{};
        divisor[p.parity-1] = 1;
        int root = 1;
        for (int i = 0; i < p.parity; ++i) {
            for (int j = 0; j < p.parity; ++j) {
                divisor[j] = multiply(divisor[j], root);
                if (j+1 < p.parity) divisor[j] ^= divisor[j+1];
            }
            root = multiply(root, 2);
        }
        int cursor = 0;
        for (int block = 0; block < p.blocks; ++block) {
            uint8_t remainder[31]{};
            // Longer blocks come last. Their extra byte forms a partial row.
            const int size = width + (block >= firstLong);
            for (int i = 0; i < size; ++i) {
                uint8_t value = data[cursor++];
                out[i*p.blocks+block-(i == width ? firstLong : 0)] = value;
                int factor = value ^ remainder[0];
                for (int j = 0; j < p.parity; ++j)
                    remainder[j] = remainder[j+1] ^ multiply(divisor[j], factor);
            }
            for (int j = 0; j < p.parity; ++j) out[count+j*p.blocks+block] = remainder[j];
        }
        return count + p.blocks*p.parity;
    }

    void fixed(int x, int y, int color) {
        base[y*side+x] = uint8_t(2 | (color & 1));
    }

    void pattern(int cx, int cy, int radius) {
        for (int dy = -radius; dy <= radius; ++dy) {
            for (int dx = -radius; dx <= radius; ++dx) {
                int x = cx+dx, y = cy+dy;
                if (x < 0 || x >= side || y < 0 || y >= side) continue;
                int a = dx < 0 ? -dx : dx, b = dy < 0 ? -dy : dy;
                int d = a > b ? a : b;
                fixed(x, y, radius == 2 ? d != 1 : d != 2 && d != 4);
            }
        }
    }

    void format(int level, int mask) {
        int value = level*8 + mask, rem = value;
        for (int i = 0; i < 10; ++i) rem = (rem << 1) ^ ((rem >> 9)*0x537);
        int bits = ((value << 10) | rem) ^ 0x5412;
        for (int i = 0; i < 15; ++i) {
            int color = bits >> i;
            if (i < 8) fixed(8, i < 6 ? i : i+1, color);
            else fixed(i == 8 ? 7 : 14-i, 8, color);
            if (i < 8) fixed(side-1-i, 8, color);
            else fixed(8, side-15+i, color);
        }
        fixed(8, side-8, 1);
    }

    bool place(const uint8_t* words, int count) {
        memset(base, 0, size_t(side*side));
        for (int i = 0; i < side; ++i) {
            fixed(6, i, !(i%2));
            fixed(i, 6, !(i%2));
        }
        pattern(3, 3, 4);
        pattern(side-4, 3, 4);
        pattern(3, side-4, 4);
        const int version = (side-17)/4;
        if (version >= 2) {
            const int n = version/7 + 2;
            const int step = version == 32 ? 26 : (4*version + 2*n + 1)/(2*n - 2)*2;
            int positions[7] = {6};
            for (int i = 1; i < n; ++i) positions[i] = side-7-(n-1-i)*step;
            for (int i = 0; i < n; ++i) {
                for (int j = 0; j < n; ++j) {
                    if ((!i && (!j || j == n-1)) || (!j && i == n-1)) continue;
                    pattern(positions[i], positions[j], 2);
                }
            }
        }
        if (version >= 7) {
            int rem = version;
            for (int i = 0; i < 12; ++i) rem = (rem << 1) ^ ((rem >> 11)*0x1f25);
            const int bits = (version << 12) | rem;
            for (int i = 0; i < 18; ++i) {
                const int a = side-11+i%3, b = i/3;
                fixed(a, b, bits >> i);
                fixed(b, a, bits >> i);
            }
        }
        format(0, 0);
        int bit = 0;
        for (int right = side-1; right > 0; right -= 2) {
            if (right == 6) --right;
            for (int row = 0; row < side; ++row) {
                int y = ((right+1)&2) ? row : side-1-row;
                for (int x = right; x >= right-1; --x) {
                    uint8_t& cell = base[y*side+x];
                    if (cell & 2) continue;
                    if (bit < count*8) cell = (words[bit/8] >> (7-bit%8)) & 1;
                    ++bit;
                }
            }
        }
        return bit/8 == count;
    }

    static bool invert(int index, int x, int y) {
        switch (index) {
            case 0: return (x+y)%2 == 0;
            case 1: return y%2 == 0;
            case 2: return x%3 == 0;
            case 3: return (x+y)%3 == 0;
            case 4: return (x/3+y/2)%2 == 0;
            case 5: return x*y%6 == 0;
            case 6: return (x*y%2+x*y%3)%2 == 0;
            default: return ((x+y)%2+x*y%3)%2 == 0;
        }
    }

    void render(int level, int mask) {
        format(level, mask);
        for (int y = 0, i = 0; y < side; ++y)
            for (int x = 0; x < side; ++x, ++i)
                cells[i] = (base[i]&1) ^ (base[i] < 2 && invert(mask,x,y));
    }

    int line(int index, int step) const {
        // Runs start and end on white. Count the quiet zone only for the
        // finder-like patterns, never for the adjacent-module penalty.
        int runs[Side+2]{}, last = 0, score = 0;
        for (int i = 0; i < side; ++i, index += step) {
            if (cells[index] != (last&1)) ++last;
            int length = ++runs[last];
            if (length >= 5) score += length == 5 ? 3 : 1;
        }
        if (last & 1) ++last;
        runs[0] += side;
        runs[last] += side;
        for (int i = 0; i+6 <= last; i += 2) {
            int n = runs[i+1];
            if (runs[i+2] == n && runs[i+3] == 3*n && runs[i+4] == n && runs[i+5] == n) {
                if (runs[i] >= 4*n && runs[i+6] >= n) score += 40;
                if (runs[i+6] >= 4*n && runs[i] >= n) score += 40;
            }
        }
        return score;
    }

    int penalty() const {
        int score = 0, dark = 0, total = side*side;
        for (int y = 0; y < side; ++y) {
            score += line(y*side, 1) + line(y, side);
            for (int x = 0; x < side; ++x) {
                const uint8_t* p = cells + y*side+x;
                dark += *p;
                if (x+1 < side && y+1 < side && *p == p[1] && *p == p[side] && *p == p[side+1])
                    score += 3;
            }
        }
        int delta = dark*20-total*10;
        if (delta < 0) delta = -delta;
        return score + 10*((delta-1)/total);
    }

public:
    uint8_t* cells = nullptr;
    Matrix() = default;
    Matrix(const Matrix&) = delete;
    Matrix& operator=(const Matrix&) = delete;
    ~Matrix() { if (base != small) free(base); }

    // Lowercase http(s) guarantees the same single byte segment as encodeText.
    // The general encoder handles other segment modes and invalid UTF-16.
    int encode(const uint16_t* text, int length) {
        if (!text || length < 7 || length > MaxLength) return 0;
        constexpr char prefix[] = "http";
        for (int i = 0; i < 4; ++i) if (text[i] != prefix[i]) return 0;
        int colon = text[4] == 's' ? 5 : 4;
        if (length < colon+3 || text[colon] != ':' || text[colon+1] != '/' || text[colon+2] != '/') return 0;
        uint8_t payload[MaxLength];
        int n = 0;
        if (!text::utf8({text, length}, [&](uint8_t c) {
            if (c < 32 || c == 127 || n == MaxLength) return false;
            payload[n++] = c;
            return true;
        })) return 0;
        for (const Profile& p : Profiles) {
            if (n > p.capacity) continue;
            side = p.side;
            if (base != small) free(base);
            base = side <= 41 ? small : static_cast<uint8_t*>(malloc(size_t(2*side*side)));
            if (!base) return 0;
            cells = base + side*side;
            uint8_t words[MaxWords];
            if (!place(words, codewords(p, payload, n, words))) return 0;
            int best = 0, minimum = 0;
            for (int i = 0; i < 8; ++i) {
                render(p.level, i);
                int score = penalty();
                if (!i || score < minimum) {
                    minimum = score;
                    best = i;
                }
            }
            if (best != 7) render(p.level, best);
            return side;
        }
        return 0;
    }
};
} // namespace qr_link
