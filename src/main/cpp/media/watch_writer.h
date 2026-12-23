#pragma once
#include "storage/cache_writer.h"
#include "media/watch.h"

namespace watch {
// Format one new record, or just the replacement link, using Android's
// quoting rules. No decoded copies of the other records are required.
template<class Field>
bool record(cache::Writer& w, Field field, int64_t pos, int64_t dur, int64_t ts) {
    w.raw("{\"key\":");
    if (!field(w,0)) return false;
    w.raw(",\"pkg\":");
    if (!field(w,1)) return false;
    w.raw(",\"title\":");
    if (!field(w,2)) return false;
    w.raw(",\"sub\":");
    if (!field(w,3)) return false;
    w.raw(",\"art\":");
    if (!field(w,4)) return false;
    w.raw(",\"pos\":"); w.number(pos);
    w.raw(",\"dur\":"); w.number(dur);
    w.raw(",\"ts\":"); w.number(ts);
    w.raw(",\"link\":");
    if (!field(w,5)) return false;
    w.put('}');
    return w.ok();
}

// One bounded buffer per update, sized like the old stream encoder. On
// overflow or malformed UTF-16, Android writes the entire file as before.
struct Bytes {
    static constexpr int Limit = 8192;
    uint8_t data[Limit];
    int size = 0;
    bool put(uint8_t c) {
        if (size == Limit) return false;
        data[size++] = c;
        return true;
    }
    bool append(View v) {
        if (v.size > Limit-size) return false;
        return cache::utf8(v,[this](uint8_t c) { return put(c); });
    }

    // The index belongs to this exact, immutable source. Check row boundaries
    // before taking any slices, even when rows will be excluded or truncated.
    bool edit(View src, const int32_t* index, int length, int exclude, View head, View link) {
        if (!src.data || src.size < 2 || src.size > Limit || src.data[0] != '[' ||
            src.data[src.size-1] != ']' || length < 0 || length > MaxRows*3 || length%3 ||
            (length && !index) || (head.data && link.data)) return false;
        int count = 0, next = 1;
        if (!put('[')) return false;
        if (head.data) {
            if (!append(head)) return false;
            ++count;
        }
        for (int i=0; i<length; i+=3) {
            int a = index[i], b = index[i+1], flags = index[i+2];
            if (a != next || b <= a || b >= src.size || src.data[a] != '{' ||
                src.data[b-1] != '}' || (i && src.data[a-1] != ',')) return false;
            next = b+1;
            if ((flags & exclude) || count == MaxRows) continue;
            if (count++ && !put(',')) return false;
            if (link.data && (flags & Match)) {
                Reader parser{{src.data+a,b-a}};
                View token{};
                if (parser.row({},{},{},0,nullptr,nullptr,nullptr,&token) < 0 ||
                    !token.data || parser.pos != b-a) return false;
                int start = int(token.data-src.data), end = start+token.size;
                if (!append({src.data+a,start-a}) || !append(link) ||
                    !append({src.data+end,b-end})) return false;
            } else if (!append({src.data+a,b-a})) return false;
        }
        return (length ? next == src.size : src.size == 2) && put(']');
    }
};
} // namespace watch
