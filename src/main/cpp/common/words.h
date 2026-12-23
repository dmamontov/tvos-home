#pragma once
#include <stdint.h>
#include <string.h>

namespace words {
// Read-only, little-endian table. String lengths count UTF-16 code units.
// Use byte reads for 32-bit values because a string can end on a 2-byte boundary.
struct Table {
    const uint8_t* data = nullptr;
    uint32_t length = 0, count = 0;

    uint32_t number(uint32_t pos) const {
        return uint32_t(data[pos]) | uint32_t(data[pos+1]) << 8 |
               uint32_t(data[pos+2]) << 16 | uint32_t(data[pos+3]) << 24;
    }

    bool open(const uint8_t* bytes, int64_t size) {
        if (!bytes || size < 8 || size > 16 * 1024 * 1024) return false;
        data = bytes;
        length = uint32_t(size);
        if (number(0) != 0x31575654) return false;
        uint32_t entries = number(4);
        if (!entries || entries > (length - 8) / 8 || entries > 65536) return false;
        count = entries;
        return true;
    }

    // A table lookup never trusts offsets, even for application-owned resources.
    bool read(uint32_t& pos, const uint8_t*& chars, uint32_t& n) const {
        if (pos < 8 + count * 8 || pos > length - 4) return false;
        n = number(pos);
        pos += 4;
        if (n > 4096 || n > (length - pos) / 2) return false;
        chars = data + pos;
        pos += n * 2;
        return true;
    }

    bool valid() const {
        uint32_t expected = 8 + count * 8;
        for (uint32_t i = 0; i < count; ++i) {
            if (number(12 + i * 8) != expected) return false;
            if (i && int32_t(number(i * 8)) > int32_t(number(i * 8 + 8))) return false;
            const uint8_t* p;
            uint32_t n;
            if (!read(expected, p, n) || !read(expected, p, n)) return false;
        }
        return expected == length;
    }

    int find(int32_t hash, const uint16_t* key, uint32_t size) const {
        uint32_t lo = 0, hi = count;
        while (lo < hi) {
            uint32_t mid = lo + (hi - lo) / 2;
            if (int32_t(number(8 + 8 * mid)) < hash) lo = mid + 1;
            else hi = mid;
        }
        for (uint32_t i = lo; i < count && int32_t(number(8 + i * 8)) == hash; ++i) {
            uint32_t pos = number(12 + i * 8), n;
            const uint8_t* p;
            if (!read(pos, p, n)) return -1;
            if (n == size && memcmp(p, key, n * 2) == 0) return int(i);
        }
        return -1;
    }

    bool value(uint32_t index, const uint8_t*& chars, uint32_t& n) const {
        if (index >= count) return false;
        uint32_t pos = number(12 + index * 8);
        return read(pos, chars, n) && read(pos, chars, n);
    }
};
} // namespace words
