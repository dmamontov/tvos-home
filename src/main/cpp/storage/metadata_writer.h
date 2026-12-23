#pragma once
#include "catalog/cloud.h"
#include "storage/card_writer.h"
#include <string.h>

namespace cloud {
// Input edits are distinct triples of id, title and poster, in update order.
// Encode only the changes. Keep existing members in their original positions
// and append new keys before the closing brace, just like Android JSONObject.
template<class Getter, class Publish>
bool merge(View raw, const View* keys, int n, Getter get, Publish publish) {
    if (!raw.data || raw.size < 2 || raw.size > MaxChars || !keys || n < 1 || n > Limit) return false;
    for (int i = 0; i < n; ++i) {
        if (!keys[i].data || keys[i].size > KeyChars) return false;
        for (int j = 0; j < i; ++j) if (same(keys[i], keys[j])) return false;
    }

    struct Patch { int start, end, written; };
    Patch patches[Limit + 1];
    int total = 0, removed = 0, count, close;
    bool found[Limit]{};
    cache::Writer edits;
    auto encode = [&](int i) {
        edits.put('{');
        cards::Object row{edits};
        for (int field = 1; field <= 2; ++field) {
            if (!get(3*i + field, [&](View value) {
                row.string(field == 1 ? "t" : "p", value);
                return edits.ok();
            })) return false;
        }
        edits.put('}');
        return edits.ok();
    };
    if (!Reader(raw).metadataRows(count, close, [&](View id, int start, int end) {
        for (int i = 0; i < n; ++i) {
            if (!same(id, keys[i])) continue;
            if (found[i] || !encode(i)) return false;
            found[i] = true;
            patches[total++] = {start, end, edits.size};
            removed += end - start;
            break;
        }
        return true;
    })) return false;
    for (int i = 0; i < n; ++i) {
        if (found[i]) continue;
        if (count++) edits.put(',');
        edits.quote(keys[i]);
        edits.put(':');
        if (!encode(i)) return false;
    }
    patches[total++] = {close, close, edits.size};
    const int length = raw.size - removed + edits.size;
    if (length > MaxChars || count > 4096) return false;
    auto* output = static_cast<uint16_t*>(malloc(size_t(length) * sizeof(uint16_t)));
    if (!output) return false;
    int pos = 0, original = 0, encoded = 0;
    auto copy = [&](const uint16_t* data, int size) {
        memcpy(output + pos, data, size_t(size) * sizeof(uint16_t));
        pos += size;
    };
    for (int i = 0; i < total; ++i) {
        const Patch& p = patches[i];
        copy(raw.data + original, p.start - original);
        copy(edits.data + encoded, p.written - encoded);
        original = p.end;
        encoded = p.written;
    }
    copy(raw.data + original, raw.size - original);
    bool ok = publish(View{output, length});
    free(output);
    return ok;
}
} // namespace cloud
