#pragma once
#include "catalog/catalog.h"

namespace catalog {
// Existing preference values are unescaped, comma separated UTF-16 strings.
// Move offsets count actual entries, not commas inside a legacy identifier.
enum Edit { Save, Apps, Enable, Disable, Toggle, Move };
struct Writer {
    static constexpr int Capacity = 8192;
    uint16_t data[Capacity];
    int size = 0;
private:
    uint16_t starts[Max + 2];
    int rows = 0, match = -1;
    int action;
    text::View target, fixed;

    bool append(text::View key) {
        bool comma = action == Apps ? size > 0 : rows > 0;
        if (rows >= Max + 2 || key.size < 0 || key.size > Capacity-size-int(comma)) return false;
        starts[rows++] = uint16_t(size);
        if (comma) data[size++] = ',';
        if (key.size) memcpy(data+size, key.data, key.size*sizeof(uint16_t));
        size += key.size;
        return true;
    }
    static bool equal(text::View a, text::View b) {
        return a.size == b.size && (!a.size || a.at(0,b));
    }
public:
    Writer(int action, text::View target, text::View fixed) :
        action(action), target(target), fixed(fixed) {}

    bool add(text::View key) {
        if (action == Move && equal(key,fixed)) return true;
        if (action >= Enable && match < 0 && equal(key,target)) {
            match = rows;
            if (action != Enable) return true;
        }
        return append(key);
    }

    // Move within a previously verified snapshot. Keep keys for other launch
    // targets in their original order. No Java array or per-app JNI calls.
    bool relocate(int count, int from, int to) {
        if (action != Apps || count < 1 || count > Max || from < 0 || from >= count ||
            to < 0 || to >= count || size < 1 || size > Capacity) return false;
        int start = 0;
        for (int i = 0; i < count; ++i) {
            if (start >= size) return false;
            starts[i] = uint16_t(start);
            while (start < size && data[start] != ',') ++start;
            if (start == starts[i]) return false;
            ++start;
        }
        if (start != size+1) return false;
        if (from == to) return true;
        starts[count] = uint16_t(start);
        const int pos = starts[from], length = starts[from+1]-pos-1;
        uint16_t key[512];
        if (length > 512) return false;
        memcpy(key,data+pos,length*sizeof(uint16_t));
        // Shift only the run between the two positions, including exactly
        // one of the delimiters. No entry outside this range is touched.
        if (from < to) {
            int end = starts[to+1]-1, delimiter = end-length-1;
            memmove(data+pos,data+starts[from+1],(delimiter-pos)*sizeof(uint16_t));
            data[delimiter] = ',';
            memcpy(data+delimiter+1,key,length*sizeof(uint16_t));
        } else {
            int dest = starts[to];
            memmove(data+dest+length+1,data+dest,(pos-dest-1)*sizeof(uint16_t));
            memcpy(data+dest,key,length*sizeof(uint16_t));
            data[dest+length] = ',';
        }
        return true;
    }

private:
    bool insert(int at) {
        if (at == rows) return append(target);
        if (target.size > Capacity-size-1) return false;
        int offset = starts[at] + (at > 0 ? 1 : 0);
        memmove(data + offset + target.size + 1, data + offset, (size-offset)*sizeof(uint16_t));
        if (target.size) memcpy(data + offset,target.data,target.size*sizeof(uint16_t));
        data[offset+target.size] = ',';
        size += target.size+1;
        ++rows;
        return true;
    }

public:
    bool finish(int delta) {
        if (action == Move) {
            // The custom wallpaper remains last. Invalid moves leave the
            // preference unchanged, including an out-of-range remote repeat.
            int64_t to = int64_t(match) + delta;
            return match >= 0 && to >= 0 && to <= rows && insert(int(to)) && append(fixed);
        }
        if (match < 0 && (action == Enable || action == Toggle)) return append(target);
        // Disabling the last selected wallpaper is forbidden.
        return match < 0 || rows > 0;
    }
};
} // namespace catalog
