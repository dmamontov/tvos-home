#pragma once
#include <stdint.h>
#include "common/permutation.h"
#include "storage/filenames.h"
#include <stdlib.h>
#include <string.h>

namespace walls {
inline bool valid(const char* s, int n) {
    return filenames::decode(s,n,nullptr) >= 0;
}

// One contiguous record per leaf: a three-byte album reference followed by
// byte length and name. Album references are one-based; zero means the root.
// Only the compact arrays survive the JNI call. The limits select a fallback.
struct Deck {
    static constexpr int MaxImages = 65536, MaxBytes = 4 * 1024 * 1024;
    int32_t* order = nullptr;
    uint8_t* data = nullptr;
    int count = 0, size = 0;
    Deck() = default;
    Deck(const Deck&) = delete;
    Deck& operator=(const Deck&) = delete;
    ~Deck() { free(data); free(order); }

    bool add(const char* album, const char* leaf) {
        size_t a = album ? strlen(album) : 0, n = strlen(leaf);
        if (count >= MaxImages || !n || n > 255 || a > 255 || !valid(leaf, int(n))) return false;
        bool fresh = a && (!last || data[last - 1] != a || memcmp(data + last, album, a));
        if (fresh && !valid(album, int(a))) return false;
        int needed = size + 4 + int(n) + (fresh ? 1 + int(a) : 0);
        if (needed > MaxBytes) return false;
        if (needed > capacity) {
            int limit = capacity ? capacity : 1024;
            while (limit < needed) limit *= 2;
            void* buffer = realloc(data, limit);
            if (!buffer) return false;
            data = static_cast<uint8_t*>(buffer);
            capacity = limit;
        }
        if (count == slots) {
            int limit = slots ? 2 * slots : 32;
            void* buffer = realloc(order, sizeof(int32_t) * limit);
            if (!buffer) return false;
            order = static_cast<int32_t*>(buffer);
            slots = limit;
        }
        if (fresh) {
            data[size++] = uint8_t(a);
            last = size;
            memcpy(data + size, album, a);
            size += int(a);
        }
        int parent = a ? last : 0;
        order[count++] = size;
        data[size++] = uint8_t(parent);
        data[size++] = uint8_t(parent >> 8);
        data[size++] = uint8_t(parent >> 16);
        data[size++] = uint8_t(n);
        memcpy(data + size, leaf, n);
        size += int(n);
        return true;
    }

private:
    int last = 0, slots = 0, capacity = 0;
};

inline void shuffle(int32_t* order, int n, uint64_t seed, int last) {
    Permutation(seed).shuffle(order, n);
    if (n > 1 && order[0] == last) {
        order[0] = order[n-1];
        order[n-1] = last;
    }
}
} // namespace walls
