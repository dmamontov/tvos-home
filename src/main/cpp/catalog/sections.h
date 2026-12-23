#pragma once
#include "common/text.h"

namespace sections {
using text::View;

inline int lower(int c) {
    if ((c >= 'A' && c <= 'Z') || (c >= 0x410 && c <= 0x42f)) return c + 32;
    return c == 0x401 ? 0x451 : c;
}
inline bool simple(View s) {
    for (int i = 0; i < s.size; ++i) {
        int c = s.data[i];
        if (c > 127 && !(c >= 0x400 && c <= 0x45f) && c != 0xb7) return false;
    }
    return true;
}
inline bool has(View s, const char16_t* term, bool prefix = false) {
    for (int i = 0; i < s.size; ++i) {
        int j = 0;
        while (term[j] && i+j < s.size && lower(s.data[i+j]) == term[j]) ++j;
        if (!term[j]) return true;
        if (prefix) return false;
    }
    return false;
}

// Android TvInputInfo values. The framework remains responsible for the actual switch.
inline int input(int type, bool usb, View id, View label) {
    if (!simple(label) || !simple(id)) return -1;
    int rank = type == 1007 ? 0 : type == 1008 ? 1 : type == 1004 ? 2 :
               type == 1001 ? 3 : type == 0 ? 9 : 5;
    bool tuner = type == 0;
    if (!usb && !tuner && !has(label, u"hdmi") && !has(id, u"hdmi")) {
        constexpr const char16_t* terms[] = {u"tuner", u"antenna", u"aerial", u"cable", u"satellite",
            u"dvb",u"atsc",u"isdb",u"analog",u"atv",u"dtv",u"broadcast",u"эфир",u"антен",u"кабель",u"спутник"};
        for (auto term : terms) if (has(label, term) || has(id, term)) { tuner = true; break; }
    }
    int glyph = 0;
    if (usb) glyph = 1;
    else switch (type) {
        case 0: glyph = 2; break;
        case 1007: glyph = 3; break;
        case 1001: glyph = 4; break;
        case 1004: glyph = 5; break;
        case 1002: glyph = 6; break;
        case 1003: glyph = 7; break;
        case 1005: case 1006: glyph = 8; break;
        case 1008: glyph = 9; break;
        default:
            if (has(label,u"usb") || has(label,u"media")) glyph = 1;
            else if (has(label,u"hdmi")) glyph = 3;
            else if (has(label,u"av",true) || has(label,u"composite")) glyph = 4;
            else if (has(label,u"ypbpr") || has(label,u"component")) glyph = 5;
            else if (has(label,u"vga") || has(label,u"pc")) glyph = 8;
            else if (has(label,u"scart")) glyph = 7;
            else if (has(label,u"tv")) glyph = 2;
    }
    return (rank << 8) | (tuner && !usb ? 16 : 0) | glyph;
}

struct Saved {
    static constexpr int Max = 64;
    View items[Max];
    int count = 0;
    bool append(View list, View own) {
        for (int start = 0; start < list.size;) {
            int end = list.until(start, ',');
            View pkg{list.data+start, end-start};
            start = end + 1;
            if (!pkg.size || (pkg.size == own.size && own.at(0, pkg))) continue;
            int i = 0;
            while (i < count && !(items[i].size == pkg.size && items[i].at(0, pkg))) ++i;
            if (i != count) continue;
            if (count == Max) return false;
            items[count++] = pkg;
        }
        return true;
    }
};

// Package names for the memory menu, the disabled-app backup or the two
// sections of a package list. The backup alone trims and removes duplicates.
struct PackageList {
    enum { Recent, Disabled, Report, Limit = 1024 };
    struct Range { uint16_t start, length; };
    Range spans[Limit];
    int count = 0;

    bool parse(View raw, int mode) {
        if (raw.size < 0 || raw.size > 65535 || mode < Recent || mode > Report) return false;
        bool disabled = false;
        for (int pos = 0; pos < raw.size;) {
            int a = pos, b = raw.until(a, mode == Report ? '\n' : ',');
            pos = b + 1;
            if (mode != Recent) {
                while (a < b && raw.data[a] <= 32) ++a;
                while (b > a && raw.data[b-1] <= 32) --b;
            }
            if (a == b) continue;
            if (mode == Report) {
                if (b - a == 16 && raw.at(a, "__CYT_DISABLED__")) {
                    if (!disabled) {
                        if (count >= Limit) return false;
                        spans[count++] = {0, 0}; // null separates the two sections
                        disabled = true;
                    }
                    continue;
                }
                if (b - a <= 8 || !raw.at(a, "package:")) continue;
                a += 8;
                while (a < b && raw.data[a] <= 32) ++a;
                if (a == b) continue;
            }
            if (mode == Disabled) {
                int i = 0;
                while (i < count && !(spans[i].length == b-a &&
                        raw.at(spans[i].start, {raw.data + a, b - a}))) ++i;
                if (i < count) continue;
            }
            if (count == Limit) return false;
            spans[count++] = {uint16_t(a), uint16_t(b-a)};
        }
        return true;
    }
};

// Sort only eligible records, stable for equal millisecond timestamps.
// The original Java list of Android UsageStats stays untouched.
template<class Time>
inline int usage(const Time* times, int size, int32_t* order, int32_t* scratch) {
    int n = 0;
    bool sorted = true;
    for (int i = 0; i < size; ++i) {
        if (times[i] <= 0) continue;
        if (n && times[order[n - 1]] < times[i]) sorted = false;
        order[n++] = i;
    }
    if (sorted) return n;
    int32_t* from = order;
    int32_t* to = scratch;
    for (int width = 1; width < n; width *= 2) {
        for (int a = 0; a < n; a += 2 * width) {
            int mid = a + width < n ? a + width : n;
            int end = mid + width < n ? mid + width : n;
            int i = a, j = mid;
            for (int pos = a; pos < end; ++pos)
                to[pos] = j >= end || (i < mid && times[from[i]] >= times[from[j]])
                        ? from[i++] : from[j++];
        }
        int32_t* previous = from;
        from = to;
        to = previous;
    }
    if (from != order) memcpy(order, from, size_t(n)*sizeof(int32_t));
    return n;
}

// Preserve the exact order of the feed's entity substitutions. &amp;lt;
// becomes '<' but &amp;nbsp; is left as '&nbsp;' by the existing formatter.
inline int paragraph(View s, uint16_t* out) {
    int count = 0, last = 0;
    bool space = false, noMoreTags = false;
    for (int i = 0; i < s.size;) {
        int ch = s.data[i++];
        if (ch == '<' && !noMoreTags) {
            int end = s.until(i, '>');
            if (end < s.size) { ch = ' '; i = end + 1; }
            else noMoreTags = true;
        } else if (ch == '&') {
            if (s.at(i,"nbsp;")) { ch = ' '; i += 5; }
            else {
                if (s.at(i,"amp;")) i += 4;
                if (s.at(i,"quot;")) { ch = '"'; i += 5; }
                else if (s.at(i,"#39;")) { ch = '\''; i += 4; }
                else if (s.at(i,"lt;")) { ch = '<'; i += 3; }
                else if (s.at(i,"gt;")) { ch = '>'; i += 3; }
            }
        }
        if (text::platformSpace(ch)) return -1;
        if (ch == 32 || (ch >= 9 && ch <= 13)) {
            if (space) continue;
            ch = 32;
            space = true;
        } else space = false;
        if (!count && ch <= 32) continue;
        if (count < 260) out[count] = uint16_t(ch);
        ++count;
        if (ch > 32) last = count;
        if (last > 260) {
            last = 257;
            while (last > 0 && out[last-1] <= 32) --last;
            out[last++] = 0x2026;
            break;
        }
    }
    return last;
}

// Find the last src attribute of the first matching img tag, as in the greedy RSS pattern.
inline int64_t image(View s) {
    for (int i = 0; i < s.size; ++i) {
        if (!s.at(i, "<img")) continue;
        int end = s.until(i + 4, '>');
        for (int j = end - 1; j > i + 4; --j) {
            if (!s.at(j, "src=\"")) continue;
            int first = j + 5, last = s.until(first, '"');
            if (last > first && last < s.size) return (int64_t(first) << 32) | last;
        }
        i = end;
    }
    return 0;
}
} // namespace sections
