#pragma once
#include "common/text.h"

namespace content {
using text::View;
constexpr int64_t Fallback = INT64_MIN;
constexpr int Batch = 128;

// City is already lowercased by Locale.ROOT. Trim before discarding
// punctuation, preserving repeated spaces the same way as the feed URLs.
constexpr int CityLimit = 512;
inline int citySlug(View city, bool express, uint16_t (&out)[CityLimit]) {
    if (!city.data || city.size < 0 || city.size > CityLimit) return -1;
    int begin = 0, end = city.size, n = 0;
    while (begin < end && city.data[begin] <= 32) ++begin;
    while (end > begin && city.data[end - 1] <= 32) --end;
    for (int i = begin; i < end; ++i) {
        uint16_t c = city.data[i];
        if (c == ' ') out[n++] = '-';
        else if (c >= 'a' && c <= 'z') out[n++] = c;
    }
    auto replace = [&](const auto& from, const auto& to) {
        static_assert(sizeof(to) - 1 <= CityLimit);
        if (n != int(sizeof(from)) - 1 || !View{out, n}.at(0, from)) return false;
        n = int(sizeof(to)) - 1;
        for (int i = 0; i < n; ++i) out[i] = to[i];
        return true;
    };
    if (replace("new-delhi", "delhi")) return n;
    if (express) {
        if (!replace("bengaluru", "bangalore") && !replace("gurugram", "gurgaon"))
            replace("mysuru", "mysore");
    } else {
        if (!replace("bangalore", "bengaluru") && !replace("gurgaon", "gurugram"))
            replace("bombay", "mumbai");
    }
    return n;
}

// Keep the first k in timestamp order, including ties across batches. A row
// stores the index in the original JSON array. No Java item or boxed time is
// needed until the final selection is known.
template<class Time, class Index>
inline void newest(Time* times, Index* rows, int count, int limit) {
    for (int i = 1; i < count; ++i) {
        Time time = times[i];
        Index row = rows[i];
        if (i >= limit && time <= times[limit - 1]) continue;
        int at = i < limit ? i : limit - 1;
        while (at && times[at - 1] < time) {
            times[at] = times[at - 1];
            rows[at] = rows[at - 1];
            --at;
        }
        times[at] = time;
        rows[at] = row;
    }
}

inline bool digit(int ch) { return ch >= '0' && ch <= '9'; }
inline int number(View s, int i, int size) {
    if (i < 0 || size < 1 || size > 9 || i > s.size - size) return -1;
    int value = 0;
    for (int end = i + size; i < end; ++i) {
        if (!digit(s.data[i])) return -1;
        value = value * 10 + (s.data[i] - '0');
    }
    return value;
}

// Only modern, unambiguous Gregorian dates enter the fast path. Preserve the
// Android parser for lenient dates, regional zone names and non-ASCII numbers.
inline int64_t stamp(int year, int month, int day, int hour, int minute, int second,
                     int millis, int offset) {
    constexpr int before[] = {0,31,59,90,120,151,181,212,243,273,304,334,365};
    if (year < 1970 || year > 9999 || month < 1 || month > 12 || day < 1 ||
        hour < 0 || hour > 23 || minute < 0 || minute > 59 || second < 0 ||
        second > 59 || millis < 0 || millis > 999) return Fallback;
    bool leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    if (day > before[month] - before[month - 1] + (month == 2 && leap)) return Fallback;
    int y = year - 1;
    int64_t days = (year - 1970) * 365 + y / 4 - y / 100 + y / 400 - 477
            + before[month - 1] + (leap && month > 2) + day - 1;
    return (((days * 24 + hour) * 60 + minute - offset) * 60 + second) * 1000 + millis;
}

inline int timezone(View s, int pos, bool colon) {
    if (s.size != pos + (colon ? 6 : 5) || (s.data[pos] != '+' && s.data[pos] != '-') ||
        (colon && s.data[pos + 3] != ':')) return 1440;
    int h = number(s, pos + 1, 2), m = number(s, pos + (colon ? 4 : 3), 2);
    if (h < 0 || h > 13 || m < 0 || m > 59) return 1440;
    return (s.data[pos] == '+' ? 1 : -1) * (h * 60 + m);
}

inline int64_t rss(View s) {
    if (s.size != 30 && s.size != 31) return Fallback;
    if (!(s.at(0, "Mon, ") || s.at(0, "Tue, ") || s.at(0, "Wed, ") || s.at(0, "Thu, ") ||
          s.at(0, "Fri, ") || s.at(0, "Sat, ") || s.at(0, "Sun, "))) return Fallback;
    int d = s.size - 29, p = 6 + d;
    if (s.data[p - 1] != ' ' || s.data[p + 3] != ' ' || s.data[p + 8] != ' ' ||
        s.data[p + 11] != ':' || s.data[p + 14] != ':' || s.data[p + 17] != ' ') return Fallback;
    constexpr char months[] = "JanFebMarAprMayJunJulAugSepOctNovDec";
    int month = 0;
    for (int i = 0; i < 36; i += 3) {
        if (s.data[p] == months[i] && s.data[p + 1] == months[i + 1] &&
            s.data[p + 2] == months[i + 2]) month = i / 3 + 1;
    }
    int offset = timezone(s, p + 18, false);
    if (offset == 1440) return Fallback;
    return stamp(number(s, p + 4, 4), month, number(s, 5, d), number(s, p + 9, 2),
                 number(s, p + 12, 2), number(s, p + 15, 2), 0, offset);
}

enum Source { Library, Weather, News };
inline int64_t timestamp(View s, int source) {
    if (s.size < 19) return Fallback;
    if (source == News && s.data[3] == ',') return rss(s);
    if (s.data[4] != '-' || s.data[7] != '-' || s.data[10] != 'T' ||
        s.data[13] != ':' || s.data[16] != ':') return Fallback;
    int end = 19, ms = 0, offset = 0;
    if (end < s.size && s.data[end] == '.') {
        if (source == Weather) return Fallback;
        int first = ++end;
        while (end < s.size && digit(s.data[end])) ++end;
        int digits = end - first;
        if (!digits || (source == News && digits != 3)) return Fallback;
        ms = number(s, first, digits > 3 ? 3 : digits);
        if (digits < 3) ms *= digits == 1 ? 100 : 10;
    }
    if (end + 1 != s.size || s.data[end] != 'Z') {
        if (source == News) {
            offset = timezone(s, end, true);
            if (offset == 1440) return Fallback;
        } else if (source != Library || end != s.size) return Fallback;
    }
    return stamp(number(s, 0, 4), number(s, 5, 2), number(s, 8, 2), number(s, 11, 2),
                 number(s, 14, 2), number(s, 17, 2), ms, offset);
}

// Common unsigned season and episode numbers. Signed or non-ASCII values
// and unconventional trailing separators use the original Java rules.
inline int64_t episode(View id, View video) {
    if (video.size <= id.size || video.data[id.size] != ':' || !video.at(0, id)) return -1;
    int start = id.size + 1, split = video.until(start, ':');
    int season = -1;
    if (split < video.size) {
        season = number(video, start, split - start);
        if (season < 0) return Fallback;
        start = split + 1;
    }
    int ep = number(video, start, video.size - start);
    if (ep < 0) return Fallback;
    return int64_t(season) * 4294967296LL + ep;
}

inline bool safe(int c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || digit(c) ||
            c == '.' || c == '_' || c == '-';
}
} // namespace content
