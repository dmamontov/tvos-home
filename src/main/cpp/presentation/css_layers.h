#pragma once
#include "storage/filenames.h"
#include <string.h>

// Match the original WebView compatibility transform. Search for the
// literal @layer token, ignoring strings and comments when finding a
// prelude terminator or its closing brace. All delimiters are ASCII.
namespace css {
constexpr int Limit = 2 * 1024 * 1024;
constexpr int MaxDepth = 64;

inline int boundary(const char* data, int pos, int end, bool prelude) {
    int depth = 0;
    while (pos < end) {
        char ch = data[pos++];
        if (ch == '\'' || ch == '"') {
            while (pos < end) {
                char c = data[pos++];
                if (c == '\\' && pos < end) ++pos;
                else if (c == ch) break;
            }
        } else if (ch == '/' && pos < end && data[pos] == '*') {
            ++pos;
            while (pos + 1 < end && (data[pos] != '*' || data[pos + 1] != '/')) ++pos;
            if (pos + 1 >= end) return -1;
            pos += 2;
        } else if (prelude) {
            if (ch == '{' || ch == ';') return pos - 1;
        } else if (ch == '{') {
            ++depth;
        } else if (ch == '}' && --depth == 0) {
            return pos - 1;
        }
    }
    return -1;
}

// Private copy only. A negative result discards all edits and the caller
// still owns the original byte stream for the platform decoder.
inline int unwrap(char* data, int size) {
    if (!data || size < 0 || size > Limit || filenames::decode(data, size, nullptr) < 0) return -1;
    int ends[MaxDepth];
    int depth = 0, end = size, pos = 0, written = 0;
    auto keep = [&](int until) {
        if (written != pos && pos < until) memmove(data + written, data + pos, size_t(until - pos));
        written += until - pos;
        pos = until;
    };
    for (;;) {
        if (pos >= end) {
            if (!depth) return written;
            pos = end + 1;
            end = ends[--depth];
            continue;
        }
        int at = pos;
        while (at + 6 <= end && (data[at] != '@' || memcmp(data + at, "@layer", 6))) ++at;
        if (at + 6 > end) {
            keep(end);
            continue;
        }
        keep(at);
        int tail = boundary(data, at + 6, end, true);
        if (tail < 0) {
            keep(end);
        } else if (data[tail] == ';') {
            pos = tail + 1;
        } else {
            int close = boundary(data, tail, end, false);
            if (close < 0) {
                keep(end);
                continue;
            }
            if (depth == MaxDepth) return -1;
            ends[depth++] = end;
            end = close;
            pos = tail + 1;
        }
    }
}
} // namespace css
