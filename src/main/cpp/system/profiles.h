#pragma once
#include "common/text.h"

namespace profiles {
using text::View;

inline View trim(View line, int begin, int end) {
    while (begin < end && line.data[begin] <= 32) ++begin;
    while (begin < end && line.data[end - 1] <= 32) --end;
    return {line.data + begin, end - begin};
}

// All ranges borrow one UTF-16 row. A larger row uses the ordinary stream reader.
constexpr int MaxPackages = 256, Pool = 4096;
struct Row {
    View fields[3 + MaxPackages];
    int count = 0;
    bool parse(View line) {
        int start = 0;
        for (int i = 0; i < 3; ++i) {
            int end = line.until(start, 9);
            if (end == line.size) return false;
            fields[count++] = trim(line, start, end);
            start = end + 1;
        }
        int limit = line.until(start, 9);
        while (start < limit) {
            int end = start;
            while (end < limit && line.data[end] != ',') ++end;
            View part = trim(line, start, end);
            if (part.size) {
                if (count == 3 + MaxPackages || part.size > 256) return false;
                fields[count++] = part;
            }
            start = end + 1;
        }
        return true;
    }
};

inline unsigned slot(View part) {
    unsigned hash = 0;
    for (int i = 0; i < part.size; ++i) hash = hash * 31 + part.data[i];
    return (hash ^ (hash >> 16)) % Pool;
}

inline bool same(View a, View b) { return a.size == b.size && a.at(0, b); }

// Filter one field, never a concatenation of title, model and description.
// The query has already passed through Android's Locale.US lowercasing.
// Return -1 where the platform's full Unicode mapping is needed.
inline int filter(uint16_t* field, int n, View query) {
    for (int i = 0; i < n; ++i) {
        uint16_t c = field[i];
        if ((c >= 'A' && c <= 'Z') || (c >= 0x410 && c <= 0x42f)) field[i] = c + 32;
        else if (c == 0x401) field[i] = 0x451;
        else if (c > 127 && !(c >= 0x430 && c <= 0x44f) && c != 0x451
                 && c != 0xb7 && !(c >= 0x2000 && c <= 0x206f)) return -1;
    }
    return View{field, n}.contains(query);
}

inline bool ignored(View word) {
    constexpr const char* terms[] = {"tv", "smart", "android", "google", "4k", "uhd", "fhd",
        "hd", "led", "qled", "oled", "pro", "max", "plus", "stick", "box", "edition", "series"};
    if (word.size < 2) return true;
    for (auto term : terms) {
        if (word.data[0] != term[0] || size_t(word.size) != strlen(term)) continue;
        int i = 1;
        while (i < word.size && word.data[i] == term[i]) ++i;
        if (i == word.size) return true;
    }
    return false;
}

// Android has already lowercased the query with Locale.US. Only brand words
// are deduplicated. Repeated model words each contribute to the original score.
inline int prepare(View input, bool slug, bool unique, uint16_t* output) {
    auto valid = [](uint16_t c) { return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'); };
    int n = 0, i = 0;
    while (i < input.size) {
        while (i < input.size && !valid(input.data[i])) ++i;
        int start = i;
        while (i < input.size && valid(input.data[i])) ++i;
        View word{input.data + start, i - start};
        if (!word.size || (!slug && ignored(word))) continue;
        if (unique) {
            View saved{output, n};
            bool seen = false;
            for (int pos = 0; pos < n;) {
                int end = saved.until(pos, ' ');
                if (end - pos == word.size && saved.at(pos, word)) { seen = true; break; }
                pos = end + 1;
            }
            if (seen) continue;
        }
        if (n) output[n++] = slug ? '-' : ' ';
        memcpy(output+n, word.data, size_t(word.size) * sizeof(uint16_t));
        n += word.size;
    }
    return n;
}

// Arguments and metadata have already been lowercased with the platform locale.
inline int hardware(View slug, View title, View meta, View fullSlug, View modelSlug,
                    View quoted, View parenthesized, View product, View board,
                    View brands, View models) {
    int points = 0, reasons = 0;
    if (fullSlug.size && same(slug, fullSlug)) { points += 120; reasons |= 1; }
    else if (modelSlug.size >= 4) {
        int at = slug.size - modelSlug.size;
        if (at >= 0 && (!at || slug.data[at - 1] == '-') && slug.at(at, modelSlug)) {
            points += 105; reasons |= 2;
        }
    }
    if (quoted.size && (meta.contains(quoted) || title.contains(parenthesized))) {
        points += 90; reasons |= 4;
    }
    if (product.size >= 3 && meta.contains(product)) { points += 80; reasons |= 8; }
    if (board.size >= 3) {
        bool found = false;
        for (int i = 0; i < slug.size && !found; ++i)
            found = slug.data[i] == '-' && slug.at(i + 1, board);
        for (int i = 0; i < meta.size && !found; ++i)
            found = (meta.at(i, "device ") && meta.at(i + 7, board)) ||
                    (meta.at(i, "device: ") && meta.at(i + 8, board));
        if (found) { points += 65; reasons |= 16; }
    }
    for (int i = 0; i < brands.size;) {
        int end = brands.until(i, ' ');
        View token{brands.data+i, end-i};
        i = end + 1;
        if (token.size < 3) continue;
        if ((slug.at(0, token) && slug.at(token.size, "-")) ||
            (title.at(0, token) && title.at(token.size, " ")) || meta.contains(token)) {
            points += 35; reasons |= 32;
            break;
        }
    }
    for (int i = 0; i < models.size;) {
        int end = models.until(i, ' ');
        View token{models.data+i, end-i};
        i = end + 1;
        if (token.size >= 3 && (slug.contains(token) || title.contains(token) || meta.contains(token)))
            points += 25;
    }
    return (points << 6) | reasons;
}

inline int similarity(int matched, int total, int oem, int model, bool family, int hits) {
    int coverage = model ? oem * 100 / model : 0;
    return oem * 85 + coverage * 2 + (family ? 140 : 0) + (matched * 100 / total) / 2
        + (matched < 12 ? matched : 12) * 2 - (model - oem) * 12
        + ((hits & 1) ? 180 : 0) + ((hits & 2) ? 110 : 0) + ((hits & 4) ? 90 : 0);
}
} // namespace profiles
