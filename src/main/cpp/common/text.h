#pragma once
#include <stdint.h>
#include <string.h>

namespace text {
// The platform regex engines differ for non-ASCII whitespace.
inline bool platformSpace(int c) {
    return c == 0x85 || c == 0xa0 || c == 0x1680 || (c >= 0x2000 && c <= 0x200a)
        || c == 0x2028 || c == 0x2029 || c == 0x202f || c == 0x205f || c == 0x3000;
}

struct View {
    const uint16_t* data;
    int size;

    bool at(int pos, View part) const {
        return pos >= 0 && pos <= size - part.size &&
            !memcmp(data + pos, part.data, size_t(part.size) * sizeof(uint16_t));
    }
    template<size_t N>
    bool at(int pos, const char (&s)[N]) const {
        if (pos < 0 || pos > size - int(N - 1)) return false;
        for (size_t i = 0; i < N - 1; ++i) if (data[pos + i] != s[i]) return false;
        return true;
    }
    int until(int start, int ch) const {
        while (start < size && data[start] != ch) ++start;
        return start;
    }
    bool contains(View part) const {
        for (int i = 0; i <= size - part.size; ++i) if (at(i, part)) return true;
        return false;
    }
};

// Emit standard UTF-8, including pairs above the BMP. Invalid UTF-16
// falls back to the platform's replacement policy for the complete file.
template<class Sink>
inline bool utf8(View v, Sink put) {
    for (int i = 0; i < v.size; ++i) {
        unsigned c = v.data[i];
        if (c < 128) {
            if (!put(c)) return false;
            continue;
        }
        if (c >= 0xd800 && c <= 0xdfff) {
            if (c > 0xdbff || ++i == v.size) return false;
            unsigned lo = v.data[i];
            if (lo < 0xdc00 || lo > 0xdfff) return false;
            c = 0x10000 + ((c-0xd800)<<10) + lo-0xdc00;
        }
        if (c >= 0x10000 && !put(0xf0 | (c>>18))) return false;
        if (c >= 0x800 && !put((c < 0x10000 ? 0xe0 : 0x80) | ((c>>12)&63))) return false;
        if (!put((c < 0x800 ? 0xc0 : 0x80) | ((c>>6)&63)) || !put(0x80 | (c&63))) return false;
    }
    return true;
}


// The caller consumed the backslash. Keep a surrogate pair as two Java
// code units in both the history index and the recommendations cache.
inline int jsonEscape(View src, int& pos) {
    if (pos >= src.size) return -1;
    int ch = src.data[pos++];
    switch (ch) {
        case '"': case '/': case '\\': return ch;
        case 'b': return '\b';
        case 'f': return '\f';
        case 'n': return '\n';
        case 'r': return '\r';
        case 't': return '\t';
        case 'u': {
            if (src.size - pos < 4) return -1;
            int value = 0;
            for (int i = 0; i < 4; ++i) {
                int d = src.data[pos++];
                if (d >= '0' && d <= '9') d -= '0';
                else if (d >= 'a' && d <= 'f') d -= 'a' - 10;
                else if (d >= 'A' && d <= 'F') d -= 'A' - 10;
                else return -1;
                value = value * 16 + d;
            }
            return value;
        }
        default: return -1;
    }
}

inline bool letter(unsigned ch) {
    return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
        || (ch >= 0x410 && ch <= 0x44f) || ch == 0x401 || ch == 0x451;
}

// Two bits per UTF-16 unit when Android supplies Unicode categories.
// Filtering keeps letters and decimal digits, whereas words also include
// other numbers and supplementary letters. These are different tests.
inline bool category(const uint16_t* kinds, int i, unsigned mask) {
    return kinds[i / 8] & (mask << (2 * (i % 8)));
}

inline int normalize(View s, uint16_t* dst, const uint16_t* kinds = nullptr) {
    int n = 0;
    if (kinds) {
        for (int i = 0; i < s.size; ++i)
            if (category(kinds, i, 1)) dst[n++] = s.data[i];
        return n;
    }
    for (int i = 0; i < s.size; ++i) {
        if (letter(s.data[i])) dst[n++] = s.data[i];
        else if (s.data[i] > 127) return -1;
    }
    return n;
}

constexpr int kName = 512, kQuery = 256;
inline int matchPrepared(View name, View keywords, View query, View b, const uint16_t* kinds = nullptr) {
    if (!query.size) return -1;
    if (name.at(0, query)) return 0;
    if (name.size > kName || b.size < 0) return -2;
    uint16_t n[kName];
    View a{n, normalize(name, n, kinds)};
    if (a.size < 0) return -2;
    if (a.at(0, b)) return 0;
    if (kinds) {
        for (int i = 1; i <= name.size - query.size; ++i) {
            if (category(kinds, i - 1, 2) || !category(kinds, i, 2) || !name.at(i, query)) continue;
            int end = i + 1;
            while (end < i + query.size && category(kinds, end, 2)) ++end;
            if (end == i + query.size) return 1;
        }
    } else if (b.size == query.size) {
        for (int i = 1; i < name.size; ++i)
            if (!letter(name.data[i-1]) && name.at(i, query)) return 1;
    }
    if (b.size >= 2 && a.contains(b)) return 2;
    for (int i = 0; i < keywords.size; i = keywords.until(i, ' ') + 1) {
        if (keywords.at(i, query) && query.until(0, ' ') == query.size) return 3;
    }
    return -1;
}

inline int match(View name, View keywords, View query) {
    uint16_t q[kQuery];
    return matchPrepared(name, keywords, query, {q, query.size > kQuery ? -1 : normalize(query, q)});
}

// Read a new window at the start of the next row when a record crosses
// a boundary. No query needs a pin or a full copy of the Java catalogue.
constexpr int kSearchWindow = 2048;
static_assert(2 + 2 * kName + (kName + 7) / 8 <= kSearchWindow);
template<class Read>
inline int scoreBlocks(int length, View q, int count, int actions, int8_t* out,
                       const uint16_t* queryKinds, Read read) {
    if (q.size > kQuery || count < 0 || actions < 0 || actions > count || length < 0) return -1;
    uint16_t normalized[kQuery];
    View prepared{normalized, normalize(q, normalized, queryKinds)};
    View catalog{nullptr, 0};
    int base = 0, pos = 0;
    bool fallback = false;
    for (int i = 0; i < count; ++i) {
        int n, k, extra;
        for (;;) {
            if (catalog.size - pos >= 2) {
                int header = catalog.data[pos];
                k = catalog.data[pos + 1];
                n = header & 0x7fff;
                extra = header & 0x8000 ? (n + 7) / 8 : 0;
                if (n > kName || k > kName) return -1;
                if (2 + n + k + extra <= catalog.size - pos) break;
            }
            if (base + catalog.size >= length) return -1;
            base += pos;
            pos = 0;
            int take = length - base < kSearchWindow ? length - base : kSearchWindow;
            catalog = {read(base, take), take};
            if (!catalog.data) return -1;
        }
        pos += 2;
        View label{catalog.data + pos, n}, terms{catalog.data + pos + n, k};
        pos += n + k;
        int score = matchPrepared(label, terms, q, prepared, extra ? catalog.data + pos : nullptr);
        pos += extra;
        if (score == -2) fallback = true;
        out[i] = int8_t(score >= 0 && i >= actions ? score + 1 : score);
    }
    return base + pos == length ? int(fallback) : -1;
}

inline int scores(View catalog, View q, int count, int actions, int8_t* out,
                  const uint16_t* queryKinds = nullptr) {
    return scoreBlocks(catalog.size, q, count, actions, out, queryKinds,
                       [catalog](int start, int) { return catalog.data + start; });
}

inline bool validId(unsigned c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
           (c >= '0' && c <= '9') || c == '_' || c == '-';
}

inline int link(View text) {
    if (text.size == 11) {
        for (int i = 0; i < 11; ++i) if (!validId(text.data[i])) return -1;
        return 0;
    }
    for (int i = 0; i <= text.size - 13; ++i) {
        int n;
        if (text.at(i, "v=")) n = 2;
        else if (text.at(i, "/vi/")) n = 4;
        else if (text.at(i, "/vi_webp/")) n = 9;
        else if (text.at(i, "/shorts/")) n = 8;
        else if (text.at(i, "/embed/")) n = 7;
        else if (text.at(i, "youtu.be/")) n = 9;
        else continue;
        if (i + n + 11 > text.size) continue;
        int j = 0;
        while (j < 11 && validId(text.data[i + n + j])) ++j;
        if (j == 11) return i + n;
    }
    return -1;
}

// A single read holds at most 8192 bytes plus the suffix of the preceding read.
inline int video(const uint8_t* data, int end) {
    constexpr char prefix[] = "\"videoId\":\"";
    constexpr int length = sizeof(prefix) - 1;
    for (int i = 0; i < end - length - 11; ++i) {
        if (data[i] != '"' || data[i + length + 11] != '"' || memcmp(data + i, prefix, length)) continue;
        int j = 0;
        while (j < 11 && validId(data[i + length + j])) ++j;
        if (j == 11) return i + length;
    }
    return -1;
}

// Return -1 when the identical Java String should be reused. The output
// buffer can never exceed saved.size + pkg.size + 1 UTF-16 code units.
inline int recent(View saved, View pkg, bool add, int limit, uint16_t* out) {
    int n = 0, count = 0;
    if (add) {
        memcpy(out, pkg.data, pkg.size * sizeof(uint16_t));
        n = pkg.size;
        ++count;
    }
    for (int i = 0; i < saved.size && (!add || count < limit); ) {
        int end = saved.until(i, ',');
        if (end > i && (end - i != pkg.size || !saved.at(i, pkg))) {
            if (count++) out[n++] = ',';
            memcpy(out + n, saved.data + i, (end - i) * sizeof(uint16_t));
            n += end - i;
        }
        i = end + 1;
    }
    return n == saved.size && saved.at(0, {out, n}) ? -1 : n;
}

inline int filename(View name) {
    if (name.size < 1 || name.size > 238 || name.data[0] <= 32 || name.data[name.size-1] <= 32 ||
        name.data[0] == '.' || name.data[name.size-1] == '.') return 0;
    int bytes = 0;
    for (int i = 0; i < name.size; ++i) {
        unsigned ch = name.data[i];
        if (ch < 32 || ch == 127 || (ch < 128 && strchr("/\\:*?\"<>|", ch))) return 0;
        if (ch > 127 && !letter(ch)) return -1;
        bytes += ch > 127 ? 2 : 1;
    }
    return bytes <= 238;
}

inline int mode(View raw) {
    uint16_t buf[512];
    if (raw.size > 512) return -1;
    int n = 0;
    for (int i = 0; i < raw.size; ++i) {
        if (raw.data[i] > 127) return -1;
        if (raw.data[i] != '\r' && (n || raw.data[i] > 32)) buf[n++] = raw.data[i];
    }
    while (n && buf[n-1] <= 32) --n;
    View s{buf, n};
    constexpr char empty[] = "No operations.\nDefault mode: allow";
    if (n == int(sizeof(empty)) - 1 && s.at(0, empty)) return 0;
    constexpr char key[] = "RUN_ANY_IN_BACKGROUND:";
    if (!s.at(0, key)) return 2;
    int pos = sizeof(key) - 1;
    while (pos < n && (buf[pos] == ' ' || (buf[pos] >= 9 && buf[pos] <= 13))) ++pos;
    int value = s.at(pos, "allow") ? 0 : s.at(pos, "ignore") ? 1 : 2;
    if (value == 2) return 2;
    int tail = pos + 5 + value;
    return tail == n || (buf[tail] == ';' && s.until(tail, '\n') == n) ? value : 2;
}
} // namespace text
