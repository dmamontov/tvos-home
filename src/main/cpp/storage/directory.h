#pragma once
#include <algorithm>
#include <stdlib.h>
#include "storage/filenames.h"
#include "storage/storage.h"

namespace directory {
constexpr int History = 16;

// Keep the newest contiguous suffix that fits beside the new parent.
// The parent itself remains available even when it exceeds the row limit.
inline int evict(const int32_t* sizes, int count, int incoming) {
    if (count < 0 || count > History || incoming < 0) return -1;
    int left = 3000 - incoming;
    int start = count;
    while (start > 0 && count - start < History - 1) {
        int size = sizes[start - 1];
        if (size < 0 || size > left) break;
        left -= size;
        --start;
    }
    return start;
}

// A screenful on either side covers restoration from the bottom or the
// top of the viewport. Keep the same interval while scrolling within a group.
inline int64_t window(int total, int position, int span) {
    if (total <= 0 || position < 0 || position >= total || span < 1) return 0;
    int anchor = position - position%span;
    int lo = anchor > span ? anchor-span : 0;
    int64_t hi = anchor+2LL*span;
    return (int64_t(lo)<<32) | (hi > total ? total : hi);
}

// String.CASE_INSENSITIVE_ORDER compares lower(upper(c)), not locale
// collation. Only order ranges whose mapping is identical across runtimes.
inline int fold(uint16_t c) {
    if ((c >= 'A' && c <= 'Z') || (c >= 0x410 && c <= 0x42f)) return c+32;
    if (c == 0x401) return 0x451;
    if (c <= 127 || (c >= 0x430 && c <= 0x44f) || c == 0x451) return c;
    return -1;
}

struct Row {
    int64_t bytes;
    int offset;
    uint16_t length;
    int8_t kind;
    bool folder;
};

// One bounded scratch block per scan. Very large directories are emitted
// in enumeration order in batches, then sorted once by the Android caller.
class Batch {
    int slots = 0, capacity = 0;
    template<class T>
    static bool grow(T*& array, int& allocated, int needed, int initial) {
        if (allocated >= needed) return true;
        int limit = allocated ? allocated : initial;
        while (limit < needed) limit *= 2;
        void* p = realloc(array,sizeof(T)*limit);
        if (!p) return false;
        array = static_cast<T*>(p);
        allocated = limit;
        return true;
    }

    bool before(const Row& a, const Row& b, bool picker) const {
        if (a.folder != b.folder) return a.folder;
        int n = a.length < b.length ? a.length : b.length;
        const auto *left = names+a.offset, *right = names+b.offset;
        int tie = 0;
        for (int i=0; i<n; ++i) {
            if (left[i] == right[i]) continue;
            int d = fold(left[i])-fold(right[i]);
            if (d) return d < 0;
            if (!tie) tie = int(left[i])-right[i];
        }
        if (a.length != b.length) return a.length < b.length;
        // The media picker keeps the filesystem's order for equal names.
        // The file manager uses a second, case-sensitive comparison.
        return !picker && tie ? tie < 0 : a.offset < b.offset;
    }
public:
    static constexpr int MaxRows = 4096, MaxUnits = 131072;
    Row* rows = nullptr;
    uint16_t* names = nullptr;
    int count = 0, units = 0;
    bool ordered = true;

    Batch() = default;
    Batch(const Batch&) = delete;
    Batch& operator=(const Batch&) = delete;
    ~Batch() { free(rows); free(names); }

    bool fits(int n) const { return count < MaxRows && n <= MaxUnits-units; }
    void next() {
        count = units = 0;
        ordered = false;
    }

    bool add(const char* name, int n, bool folder, int64_t bytes) {
        if (!name || n < 1 || n > 1024 || !fits(n)) return false;
        if (!grow(rows,slots,count+1,32) || !grow(names,capacity,units+n,1024)) return false;
        uint16_t* text = names+units;
        int length = filenames::decode(name,n,text);
        if (length < 1) return false;
        if (ordered) {
            for (int i=0; i<length; ++i) if (fold(text[i]) < 0) {
                ordered = false;
                break;
            }
        }
        int tail = length > 5 ? 5 : length;
        int kind = folder ? 0 : storage::kind(text+length-tail,tail,length == tail);
        rows[count++] = {bytes,units,uint16_t(length),int8_t(kind),folder};
        units += length;
        return true;
    }

    void sort(bool picker) {
        if (ordered && count>1)
            std::sort(rows,rows+count,[&](const Row& a, const Row& b) { return before(a,b,picker); });
    }
};

// A scan owns the names. Store only indices into that batch and the previous
// snapshot. Name equality is exact even when the platform must sort Unicode.
class Matches {
    const Batch& batch;
    uint16_t* slots;
    int capacity;

    int slot(const uint16_t* name, int length) const {
        uint32_t hash = 0;
        for (int i = 0; i < length; ++i) hash = hash * 31 + name[i];
        int at = int(hash % capacity);
        while (slots[at]) {
            const Row& r = batch.rows[slots[at] - 1];
            if (length == r.length && !memcmp(name, batch.names + r.offset, length * sizeof(uint16_t)))
                break;
            if (++at == capacity) at = 0;
        }
        return at;
    }

public:
    explicit Matches(const Batch& source, bool refresh)
        : batch(source), slots(nullptr), capacity(source.count * 2) {
        if (!refresh || !capacity) return;
        // Two slots for each current name, one for its old one-based index.
        slots = static_cast<uint16_t*>(calloc(3 * batch.count, sizeof(uint16_t)));
        if (!slots) return;
        for (int i = 0; i < batch.count; ++i) {
            const Row& r = batch.rows[i];
            slots[slot(batch.names + r.offset, r.length)] = uint16_t(i + 1);
        }
    }
    ~Matches() { free(slots); }
    Matches(const Matches&) = delete;
    Matches& operator=(const Matches&) = delete;
    explicit operator bool() const { return slots != nullptr; }

    void bind(const uint16_t* name, int length, int previous) {
        if (!slots || !name || length < 1 || length > 1024 ||
                previous < 0 || previous >= Batch::MaxRows) return;
        int found = slots[slot(name, length)];
        if (found) slots[capacity + found - 1] = uint16_t(previous + 1);
    }
    int previous(int index) const {
        if (!slots || index < 0 || index >= batch.count) return -1;
        return int(slots[capacity + index]) - 1;
    }
};
} // namespace directory
