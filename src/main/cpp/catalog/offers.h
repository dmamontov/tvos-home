#pragma once
#include "common/text.h"

namespace offers {
constexpr int kMax = 128, kUnits = 8192, kRanks = 6;
constexpr int kTitles = 20, kIdUnits = 1024;

// Normalised labels cannot contain NUL. The old LinkedHashMap kept the
// first position of each label, but the last package stored at that position.
inline int service(text::View labels, int count, text::View name) {
    if (count < 0 || labels.size < count || labels.size > kUnits || name.size < 3) return -2;
    int at = 0, selected = -1;
    text::View prefix{nullptr, 0};
    bool exact = false;
    for (int i = 0; i < count; ++i) {
        int end = labels.until(at, 0);
        if (end == labels.size) return -2;
        text::View label{labels.data + at, end - at};
        at = end + 1;
        if (label.size < 3) continue;
        if (label.size == name.size && label.at(0, name)) {
            selected = i;
            exact = true;
        } else if (!exact && (selected < 0 ? label.at(0, name) || name.at(0, label)
                                         : label.size == prefix.size && label.at(0, prefix))) {
            prefix = label;
            selected = i;
        }
    }
    return at == labels.size ? selected : -2;
}

// Both catalogues arrive in one length-prefixed UTF-16 table. A matching
// primary index also gives Android a focus destination for a removed card.
inline bool matches(text::View ids, int primary, int extra, int32_t* positions) {
    if (primary < 0 || primary > kTitles || extra < 0 || extra > kTitles ||
        ids.size < primary + extra || ids.size > kIdUnits) return false;
    text::View keys[kTitles];
    int at = 0;
    for (int i = 0; i < primary + extra; ++i) {
        if (at >= ids.size) return false;
        int length = ids.data[at++];
        if (length > ids.size - at) return false;
        text::View id{ids.data + at, length};
        at += length;
        if (i < primary) {
            keys[i] = id;
            continue;
        }
        int found = -1;
        if (length) {
            for (int j = 0; j < primary; ++j) {
                if (keys[j].size == length && id.at(0, keys[j])) {
                    found = j;
                    break;
                }
            }
        }
        positions[i - primary] = found;
    }
    return at == ids.size;
}

// A record is [key length, rank + (installed ? 0 : 6), exact UTF-16 key].
// Keep the original group slot on replacement, as LinkedHashMap does.
// A lower price rank wins within a group, regardless of installed state.
inline int order(text::View rows, int count, int32_t* out) {
    if (count < 0 || count > kMax || rows.size < count * 2 || rows.size > kUnits) return -1;
    struct Group { text::View key; int index, bucket; };
    Group groups[kMax];
    int used = 0, p = 0;
    for (int i = 0; i < count; ++i) {
        if (p > rows.size - 2) return -1;
        int length = rows.data[p++], bucket = rows.data[p++];
        if (bucket >= 2 * kRanks || length > rows.size - p) return -1;
        text::View key{rows.data + p, length};
        p += length;
        int j = 0;
        while (j < used && (groups[j].key.size != length || !groups[j].key.at(0, key))) ++j;
        if (j == used) groups[used++] = {key, i, bucket};
        else if (bucket % kRanks < groups[j].bucket % kRanks) {
            groups[j].index = i;
            groups[j].bucket = bucket;
        }
    }
    if (p != rows.size) return -1;
    int offsets[2 * kRanks + 1]{};
    for (int i = 0; i < used; ++i) ++offsets[groups[i].bucket + 1];
    for (int b = 1; b < 2 * kRanks; ++b) offsets[b] += offsets[b - 1];
    for (int i = 0; i < used; ++i) out[offsets[groups[i].bucket]++] = groups[i].index;
    return used;
}
} // namespace offers
