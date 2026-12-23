#pragma once
#include "common/text.h"

// Model assets use a looser syntax than the background-policy dialog.
// Parsing an asset never authorizes a package operation.
namespace checklist {
using text::View;
inline bool packageName(View value, bool strict) {
    if (value.size < (strict ? 3 : 5)) return false;
    bool first = true, dotted = false;
    for (int i = 0; i < value.size; ++i) {
        int c = value.data[i];
        if (c == '.') {
            if (first) return false;
            first = dotted = true;
            continue;
        }
        bool letter = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
        if (!letter && ((first && (strict || !dotted)) || (c != '_' && (c < '0' || c > '9'))))
            return false;
        first = false;
    }
    return dotted && !first;
}

enum Kind { Skip, Heading, Active, Optional };
constexpr int Block = 2048, Rows = 64, Stride = 5, Slots = 1 + Rows * Stride;
inline bool heading(View v) {
    if (v.at(0,"Disabled ") || v.at(0,"Already ") || v.at(0,"System ") ||
        v.at(0,"Android ") || v.at(0,"Restore:") || v.at(0,"while ")) return false;
    for (int i = 0; i < v.size; ++i)
        if (v.data[i] == 'p' && v.at(i, "pm enable")) return false;
    return true;
}

// Emit indices only for the strings the checklist retains. A heading keeps
// the entire text after the first hash, even when it contains more hashes.
template<class Int>
inline bool line(View v, int begin, int end, Int* out) {
    while (begin < end && v.data[begin] <= 32) ++begin;
    while (end > begin && v.data[end-1] <= 32) --end;
    if (begin == end) return false;
    bool optional = v.data[begin] == '#';
    if (optional) {
        ++begin;
        while (begin < end && v.data[begin] <= 32) ++begin;
    }
    int hash = begin;
    while (hash < end && v.data[hash] != '#') ++hash;
    int stop = hash;
    while (stop > begin && v.data[stop-1] <= 32) --stop;
    int desc = hash < end ? hash + 1 : end;
    while (desc < end && v.data[desc] <= 32) ++desc;
    if (packageName({v.data + begin, stop - begin}, false)) {
        out[0] = optional ? Optional : Active;
    } else {
        if (!optional || !heading({v.data + begin, end - begin})) return false;
        out[0] = Heading;
        stop = desc = end;
    }
    out[1] = begin;
    out[2] = stop - begin;
    out[3] = desc;
    out[4] = end - desc;
    return true;
}

// Stop before an incomplete line. CRLF split across blocks produces an empty
// line in the next block, which has no effect on the current heading.
template<class Int>
inline int read(View v, bool eof, Int* out) {
    int consumed = 0, rows = 0;
    while (consumed < v.size && rows < Rows) {
        int end = consumed;
        while (end < v.size && v.data[end] != '\r' && v.data[end] != '\n') ++end;
        if (end == v.size && !eof) break;
        if (line(v,consumed,end,out + 1 + rows * Stride)) ++rows;
        consumed = end < v.size ? end+1 : end;
    }
    out[0] = rows;
    return consumed;
}
} // namespace checklist
