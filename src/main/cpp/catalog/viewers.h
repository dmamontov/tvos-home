#pragma once
#include "common/json_fields.h"

namespace viewers {
using text::View;
constexpr int Limit = 3;
struct Person {
    View id{}, name{}, emoji{};
    int32_t color = 0;
};

// The profile editor writes compact, flat objects. A future field, a
// non-integer color or an oversized backup goes to the platform parser.
class Directory : private fields::Cursor<512> {
    bool item(Person& p) {
        if (!take('{')) return false;
        unsigned seen = 0;
        do {
            space();
            View key{};
            if (!string(key)) return false;
            space();
            if (!take(':')) return false;
            space();
            unsigned flag;
            if (key.size == 2 && key.at(0, "id")) {
                flag = 1;
                if (!string(p.id)) return false;
            } else if (key.size == 4 && key.at(0, "name")) {
                flag = 2;
                if (!string(p.name)) return false;
            } else if (key.size == 5 && key.at(0, "color")) {
                flag = 4;
                int64_t value;
                if (!integer(value) || value < INT32_MIN || value > INT32_MAX) return false;
                p.color = int32_t(value);
            } else if (key.size == 5 && key.at(0, "emoji")) {
                flag = 8;
                if (!string(p.emoji)) return false;
            } else return false;
            if (seen & flag) return false;
            seen |= flag;
            space();
        } while (take(','));
        return take('}') && (seen & 3) == 3;
    }

    // A missing or duplicate avatar must not take an emoji assigned to
    // a later viewer. Earlier repairs also participate in the next scan.
    bool taken(View symbol) const {
        for (int i = 0; i < count; ++i)
            if (people[i].emoji.size == symbol.size && symbol.at(0, people[i].emoji)) return true;
        return false;
    }

public:
    Person people[Limit];
    int count = 0, selected = 0;
    bool fixed = false;
    explicit Directory(View data) : Cursor(data) {}

    bool read(View current, View palette) {
        if (!palette.size || palette.size % 2 || palette.size > 128) return false;
        space();
        if (!take('[')) return false;
        do {
            space();
            if (count == Limit || !item(people[count])) return false;
            ++count;
            space();
        } while (take(','));
        if (!take(']')) return false;
        space();
        if (at != input.size) return false;
        bool found = false;
        for (int i = 0; i < count; ++i) {
            Person& p = people[i];
            if (!found && p.id.size == current.size && p.id.at(0, current)) {
                selected = i;
                found = true;
            }
            bool replace = !p.emoji.size;
            for (int j = 0; !replace && j < i; ++j) {
                View prev = people[j].emoji;
                replace = prev.size == p.emoji.size && p.emoji.at(0, prev);
            }
            if (!replace) continue;
            int k = 0;
            while (k < palette.size && taken({palette.data+k, 2})) k += 2;
            if (k == palette.size) return false;
            p.emoji = {palette.data+k, 2};
            fixed = true;
        }
        return true;
    }
};

// String.trim followed by the default Java ASCII whitespace split.
// Stop after at least two UTF-16 units, always finishing a surrogate pair.
inline int initials(View name, uint16_t* out) {
    for (int pos = 0; pos < name.size; ++pos)
        if (text::platformSpace(name.data[pos])) return -1;
    int i = 0, end = name.size, n = 0;
    while (i < end && name.data[i] <= 32) ++i;
    while (i < end && name.data[end-1] <= 32) --end;
    auto space = [](uint16_t c) { return c == 32 || (c >= 9 && c <= 13); };
    while (i < end && n < 2) {
        uint16_t c = name.data[i++];
        out[n++] = c;
        if (c >= 0xd800 && c <= 0xdbff && i < end && (name.data[i] & 0xfc00) == 0xdc00)
            out[n++] = name.data[i++];
        if (n >= 2) break;
        while (i < end && !space(name.data[i])) ++i;
        while (i < end && space(name.data[i])) ++i;
    }
    if (!n) out[n++] = '?';
    return n;
}
} // namespace viewers
