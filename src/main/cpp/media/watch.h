#pragma once
#include "common/text.h"

namespace watch {
using text::View;
constexpr int MaxRows = 20;
constexpr int Match = 1, Expired = 2, OtherPackage = 4;

// A directory is private to one preload of the dock. Six integers per
// entry hold the row and package spans and the timestamp, split into halves.
constexpr int DirectorySize = 1 + MaxRows * 6;
constexpr int RowLimit = 4096;

// Only the numeric part is formatted here. A local title (if any) already
// occupies the start of out. JNI copies the translated suffix directly after
// the numbers. Two 10-digit indices, a 19-digit positive long and two gaps.
constexpr int CaptionExtra = 47;
inline int caption(uint16_t* out, int n, int season, int episode, int64_t minutes, bool detail) {
    auto number = [&](uint64_t value) {
        int start = n;
        do {
            out[n++] = '0' + value % 10;
            value /= 10;
        } while (value);
        for (int i = start, j = n - 1; i < j; ++i, --j) {
            uint16_t tmp = out[i];
            out[i] = out[j];
            out[j] = tmp;
        }
    };
    auto gap = [&] { out[n++] = ' '; out[n++] = 0xb7; out[n++] = ' '; };
    if (episode >= 0) {
        if (season >= 0) {
            out[n++] = 'S';
            number(season);
            gap();
        }
        out[n++] = 'E';
        number(episode);
    }
    if (n && (minutes > 0 || detail)) gap();
    if (minutes > 0) number(minutes);
    return n;
}

struct Row {
    View strings[6]{};
    int64_t position = 0, duration = 0;
};

// Only the app's flat history format is indexed. Reject the entire index on
// ambiguous keys, unsupported types, unknown fields or incomplete input. Android
// handles legacy files. Offsets refer to the original UTF-16 string.
struct Reader {
    View src;
    int pos = 0;

    bool eat(int c) {
        if (pos >= src.size || src.data[pos] != c) return false;
        ++pos;
        return true;
    }
    int field() {
        if (!eat('"')) return -1;
        int start = pos;
        pos = src.until(pos, '"');
        int n = pos - start;
        if (!eat('"') || !eat(':')) return -1;
        constexpr const char* names[] = {"key","pkg","title","sub","art","link","pos","dur","ts"};
        for (int i = 0; i < 9; ++i) {
            const char* name = names[i];
            if (size_t(n) != strlen(name)) continue;
            int j = 0;
            while (j < n && src.data[start + j] == name[j]) ++j;
            if (j == n) return i;
        }
        return -1;
    }
    // Decode escapes while comparing, without allocating an unescaped copy.
    int string(View a, View b, uint16_t* buffer = nullptr, View* value = nullptr) {
        if (!eat('"')) return -1;
        int i = 0, start = pos;
        while (pos < src.size) {
            int ch = src.data[pos++];
            if (ch == '"') {
                if (value) *value = {buffer + start, i};
                return (a.data && i == a.size) || (b.data && i == b.size);
            }
            if (ch < 32) return -1;
            if (ch == '\\' && (ch = text::jsonEscape(src, pos)) < 0) return -1;
            // Only the private JNI copy of a single row is writable.
            // Decoding one character never overwrites unread input.
            if (buffer) buffer[start + i] = uint16_t(ch);
            if (a.data && (i >= a.size || ch != a.data[i])) a.data = nullptr;
            if (b.data && (i >= b.size || ch != b.data[i])) b.data = nullptr;
            ++i;
        }
        return -1;
    }
    bool number(int64_t& result) {
        bool negative = eat('-');
        int start = pos;
        int64_t value = 0;
        while (pos < src.size && src.data[pos] >= '0' && src.data[pos] <= '9') {
            int digit = src.data[pos++] - '0';
            if (value > (INT64_MAX - digit) / 10) return false;
            value = value * 10 + digit;
        }
        result = negative ? -value : value;
        return pos > start && (pos == start + 1 || src.data[start] != '0');
    }

    int row(View key, View pkg, View alias, int64_t cutoff, int32_t* spans,
            uint16_t* buffer = nullptr, Row* out = nullptr, View* linkToken = nullptr) {
        if (out && (!buffer || buffer != src.data)) return -1;
        int flags = 0, seen = 0;
        if (!eat('{')) return -1;
        do {
            int id = field();
            if (id < 0 || (seen & (1 << id))) return -1;
            seen |= 1 << id;
            if (id < 6) {
                int start = pos;
                int same = string(id == 0 ? key : id == 1 ? pkg : View{},
                                  id == 1 ? alias : View{}, buffer, out ? &out->strings[id] : nullptr);
                if (same < 0) return -1;
                if (id == 5 && linkToken) *linkToken = {src.data + start, pos - start};
                if (id == 0 && same) flags |= Match;
                if (id == 1) {
                    if (pkg.data && !same) flags |= OtherPackage;
                    if (spans) {
                        spans[2] = start;
                        spans[3] = pos;
                    }
                }
            } else {
                int64_t value;
                if (!number(value)) return -1;
                if (id == 8) {
                    if (value < 0) return -1;
                    if (value < cutoff) flags |= Expired;
                    if (spans) {
                        spans[4] = int32_t(value >> 32);
                        spans[5] = int32_t(value);
                    }
                } else if (out) {
                    if (id == 6) out->position = value;
                    else out->duration = value;
                }
            }
        } while (eat(','));
        return eat('}') && seen == 511 ? flags : -1;
    }

    int scan(View key, View pkg, View alias, int64_t cutoff, int32_t* rows,
             int32_t* directory = nullptr) {
        if (!eat('[')) return -1;
        int count = 0;
        if (!eat(']')) {
            do {
                if (count == MaxRows) return -1;
                int start = pos;
                auto spans = directory ? directory + 1 + count * 6 : nullptr;
                int flags = row(key, pkg, alias, cutoff, spans);
                if (flags < 0) return -1;
                if (spans) {
                    spans[0] = start;
                    spans[1] = pos;
                }
                rows[count * 3] = start;
                rows[count * 3 + 1] = pos;
                rows[count * 3 + 2] = flags;
                ++count;
            } while (eat(','));
            if (!eat(']')) return -1;
        }
        if (pos != src.size) return -1;
        if (directory) directory[0] = count;
        return 3 * count;
    }

    // A package comparison needs just the quoted token. The JNI reader can
    // borrow this span without getting the whole history string for each app.
    template<class Compare>
    static int selectSpans(int length, int64_t cutoff, int32_t* rows,
                           const int32_t* directory, Compare compare) {
        int count = directory[0];
        if (count < 0 || count > MaxRows) return -1;
        int previous = 0;
        for (int i = 0; i < count; ++i) {
            const int32_t* span = directory + 1 + i * 6;
            if (span[0] <= previous || span[1] > length || span[2] <= span[0] ||
                span[2] >= span[3] || span[3] >= span[1] || span[4] < 0) return -1;
            int same = compare(span[2], span[3] - span[2]);
            if (same < 0) return -1;
            int64_t timestamp = (int64_t(span[4]) << 32) | uint32_t(span[5]);
            rows[i * 3] = span[0];
            rows[i * 3 + 1] = previous = span[1];
            rows[i * 3 + 2] = (timestamp < cutoff ? Expired : 0) |
                              (same ? 0 : OtherPackage);
        }
        return 3 * count;
    }

    static int packageMatch(View token, View pkg, View alias) {
        Reader reader{token};
        int same = reader.string(pkg, alias);
        if (same < 0 || reader.pos != token.size) return -1;
        return !pkg.data || same;
    }

    int select(View pkg, View alias, int64_t cutoff, int32_t* rows, const int32_t* directory) {
        return selectSpans(src.size, cutoff, rows, directory, [&](int offset, int length) {
            return packageMatch({src.data + offset, length}, pkg, alias);
        });
    }
};

// Store the three flags of each row in their existing order. The sign bit
// stays clear, so an invalid table can still request the legacy reader.
inline int64_t selection(const int32_t* rows, int length) {
    static_assert(3 * MaxRows < 64);
    if (length < 0 || length > 3 * MaxRows || length % 3) return -1;
    int64_t result = 0;
    for (int i = 0; i < length; i += 3) {
        int flags = rows[i + 2];
        if (flags < 0 || flags > (Match | Expired | OtherPackage)) return -1;
        result |= int64_t(flags) << i;
    }
    return result;
}

inline int64_t resume(int64_t previous, int64_t reported, int state) {
    // PlaybackState.NONE, STOPPED and ERROR often report a reset on exit.
    return previous > 5000 && (reported <= 1000 || state == 0 || state == 1 || state == 7)
        ? previous : reported;
}

// Match Java's float arithmetic, including truncation towards zero. Let the
// platform handle non-finite values and signed overflow on corrupt metadata.
template<class T>
inline int session(T* out, int64_t previous, int64_t oldDuration, int64_t reported,
                   int64_t duration, int state, int64_t elapsed, float speed) {
    if (state == 3 && elapsed != 0) {
        float advance = float(elapsed) * speed;
        if (!(advance >= -0x1p63f && advance < 0x1p63f)) return -1;
        int64_t extra = static_cast<int64_t>(advance);
        if ((extra > 0 && reported > INT64_MAX - extra) ||
            (extra < 0 && reported < INT64_MIN - extra)) return -1;
        reported += extra;
    }
    if (duration <= 0 && oldDuration > 0) duration = oldDuration;
    out[0] = resume(previous, reported, state);
    out[1] = duration;
    return duration > 0 && out[0] > duration * .97 ? 1 : 0;
}

inline uint64_t progress(int64_t pos, int64_t duration, bool includeZero) {
    float ratio = -1.f;
    uint32_t minutes = UINT32_MAX;
    if (duration > 0 && pos >= (includeZero ? 0 : 1)) {
        ratio = float(pos) / float(duration);
        if (ratio > 1.f) ratio = 1.f;
        int64_t left = (duration - pos) / 60000;
        minutes = left < 1 ? 1 : uint32_t(left);
    }
    uint32_t bits;
    memcpy(&bits, &ratio, sizeof(bits));
    return (uint64_t(minutes) << 32) | bits;
}

inline bool priority(View name) {
    for (int i = 0; i < name.size; ++i) {
        switch (name.data[i]) {
            case 'c': if (name.at(i, "continue")) return true; break;
            case 'w': if (name.at(i, "watch next")) return true; break;
            case 'r': if (name.at(i, "resume") || name.at(i, "recent")) return true; break;
            case 'h': if (name.at(i, "history")) return true; break;
            case 'u': if (name.at(i, "up next")) return true; break;
            case 'f': if (name.at(i, "favori")) return true; break;
            case 'd': if (name.at(i, "devam")) return true; break;
            case 's': if (name.at(i, "son ")) return true; break;
            case 0xc2dc: if (i + 1 < name.size && name.data[i+1] == 0xccad) return true; break;
        }
    }
    return false;
}
} // namespace watch
