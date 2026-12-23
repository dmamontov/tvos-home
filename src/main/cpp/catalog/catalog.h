#pragma once
#include "common/text.h"

namespace catalog {
constexpr int Max = 512;
enum Flags { Inputs = 1, InputTile = 2, SkipSlot = 4, GridTile = 128 };
// Bits 3..6 encode the default group. The caller already applied the
// platform's case-insensitive collation within each group.
inline unsigned group(int flags) { return (unsigned(flags) >> 3) & 15; }

// Membership for a single catalog load. Store length-prefixed UTF-16 names
// in one bounded buffer. Only the auxiliary row suppresses repeated packages.
class Packages {
    static constexpr int Capacity = 8192;
    uint16_t slots[2 * Max]{};
    uint16_t names[Capacity];
    int used = 0, count = 0;
public:
    // 1 = new name, 0 = duplicate, -1 = use the full Java collection.
    int add(text::View name) {
        if (name.size < 0 || name.size >= Capacity) return -1;
        uint32_t hash = 0;
        for (int i = 0; i < name.size; ++i) hash = hash * 31 + name.data[i];
        int at = int(hash % (2 * Max));
        while (slots[at]) {
            const uint16_t* entry = names + slots[at] - 1;
            if (*entry == name.size && (!name.size ||
                    !memcmp(entry + 1, name.data, name.size * sizeof(uint16_t)))) return 0;
            at = (at + 1) % (2 * Max);
        }
        if (count == Max || name.size >= Capacity - used) return -1;
        slots[at] = uint16_t(used + 1);
        names[used++] = uint16_t(name.size);
        if (name.size) memcpy(names + used, name.data, name.size * sizeof(uint16_t));
        used += name.size;
        ++count;
        return 1;
    }
};

// A compact table of saved order positions. No per-token strings, global
// references, or retained copies of the preference. Indices are one-based.
template<int Capacity>
class Positions {
    struct Slot {
        int start, size, position;
    };
    Slot slots[Capacity * 2]{};
    int ids[Capacity]{};
    bool used[Capacity]{};
    text::View saved;
    int positions = 0;
    int find(text::View key) const {
        uint32_t hash = 0;
        for (int i = 0; i < key.size; ++i) hash = hash * 31 + key.data[i];
        int at = int(hash % (2 * Capacity));
        while (slots[at].position) {
            if (slots[at].size == key.size && saved.at(slots[at].start, key)) break;
            at = (at + 1) % (2 * Capacity);
        }
        return at;
    }
public:
    explicit Positions(text::View raw) : saved(raw) {}

    bool parse(bool trim) {
        for (int i = 0; i < saved.size;) {
            int left = i, end = saved.until(i, ',');
            i = end + 1;
            if (trim) {
                while (left < end && saved.data[left] <= 32) ++left;
                while (left < end && saved.data[end - 1] <= 32) --end;
            }
            if (left == end) continue;
            auto& entry = slots[find({saved.data + left, end - left})];
            if (entry.position) continue;
            if (positions == Capacity) return false;
            entry = {left, end - left, ++positions};
        }
        return true;
    }

    void bind(int id, text::View key) {
        int pos = slots[find(key)].position;
        if (pos && !ids[pos - 1]) { ids[pos - 1] = id + 1; used[id] = true; }
    }

    // Intersect the two preferences without allocating strings or two result lists.
    int scenes(int* out, int defaults, const Positions& enabled) const {
        int n = finish(out, defaults, nullptr, 0), kept = 0;
        for (int i = 0; i < n; ++i) {
            if (enabled.used[out[i]]) out[kept++] = out[i];
        }
        return kept;
    }

    int finish(int* out, int defaults, const int* flags, int slotsLeft) const {
        int n = 0;
        for (int i = 0; i < positions; ++i) {
            if (ids[i]) out[n++] = ids[i] - 1;
            else if (defaults < 0) return -1;
        }
        if (!flags) {
            for (int i = 0; i < defaults; ++i) if (!used[i]) out[n++] = i;
            return n;
        }
        int shortcuts = 0, gridTiles = 0, inputs = -1, offset[16]{};
        for (int i = 0; i < defaults; ++i) {
            if (used[i]) continue;
            if (flags[i] & GridTile) ++gridTiles;
            else if (flags[i] & InputTile) ++shortcuts;
            else {
                if (flags[i] & Inputs) inputs = i;
                ++offset[group(flags[i])];
            }
        }
        // Saved entries occupy the first n slots. Count only new apps when
        // determining group boundaries and never reorder that saved prefix.
        for (int& slot : offset) {
            int size = slot;
            slot = n;
            n += size;
        }
        for (int i = 0; i < defaults; ++i) {
            if (!used[i] && !(flags[i] & (InputTile | GridTile))) out[offset[group(flags[i])]++] = i;
        }
        // Keep the legacy console's initial placement at the end of the dock.
        if (shortcuts > 0) {
            // Don't displace a manually placed console off the visible row.
            const int before = slotsLeft > shortcuts ? slotsLeft - shortcuts : 0;
            int at = n, visible = 0;
            for (int i = 0; i < n && visible < slotsLeft; ++i) {
                const int flagsHere = flags[out[i]];
                if (flagsHere & SkipSlot) continue;
                if (visible == before) at = i;
                if (visible >= before && (flagsHere & InputTile)) at = i + 1;
                ++visible;
            }
            memmove(out + at + shortcuts, out + at, (n - at) * sizeof(int));
            for (int i = 0; i < defaults; ++i) {
                if (!used[i] && (flags[i] & (GridTile | InputTile)) == InputTile) out[at++] = i;
            }
            n += shortcuts;
        }
        // An explicit move always wins. Keep the existing first row and
        // insert new sources together at the front of the second row.
        if (gridTiles > 0) {
            int at = 0, visible = 0;
            while (at < n) {
                const int kind = flags[out[at]];
                if (!(kind & SkipSlot)) {
                    if (visible >= slotsLeft && !(kind & (GridTile | InputTile))) break;
                    ++visible;
                }
                ++at;
            }
            memmove(out + at + gridTiles, out + at, (n - at) * sizeof(int));
            for (int i = 0; i < defaults; ++i) {
                if (!used[i] && (flags[i] & GridTile)) out[at++] = i;
            }
            n += gridTiles;
        }
        if (inputs >= 0) {
            for (int i = 0; i < n; ++i) if (out[i] == inputs) {
                memmove(out + 1, out, i * sizeof(int));
                out[0] = inputs;
                break;
            }
        }
        return n;
    }
};
using Order = Positions<Max>;

// One packed table for the fixed wallpaper identifiers. With 23 built-in
// keys the scene reader needs much less scratch than the full app catalog.
struct SceneTable {
    static constexpr int Limit = 64;
    text::View ids[Limit];
    int count = 0;

    int resolve(text::View keys, text::View saved, text::View active, int defaults, int* indices) {
        if (defaults < -1 || defaults > Limit || (active.data && defaults < 0)) return -1;
        Positions<Limit> order(saved), enabled(active);
        if (!order.parse(true) || (active.data && !enabled.parse(true))) return -1;
        for (int i=0; i<keys.size;) {
            int end = keys.until(i,0);
            if (count == Limit || end == keys.size) return -1;
            ids[count] = {keys.data+i,end-i};
            order.bind(count,ids[count]);
            if (active.data) enabled.bind(count,ids[count]);
            ++count;
            i = end+1;
        }
        if (defaults > count) return -1;
        return active.data ? order.scenes(indices,defaults,enabled)
                           : order.finish(indices,defaults,nullptr,0);
    }
};
} // namespace catalog
