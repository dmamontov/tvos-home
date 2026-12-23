#pragma once
#include "common/json_fields.h"

// One pass over Weather.Data.toJson. Only selected rows cross the JNI boundary.
// All rows, even those beyond the display window, must have the expected shape.
namespace forecast {
using text::View;
constexpr int MaxChars = 65536, Hours = 6, Days = 5;
enum Header { Fetched, Temp, Feels, Code, Humidity, Wind, Daylight, High, Low, HourCount, DayCount, HeaderSize };
constexpr int Values = HeaderSize + 4 * (Hours + Days), Labels = 3 + Days;

constexpr int MaxSamples = 256, MaxGroups = 32;
// Each sample contains UTC milliseconds, offset at that instant and a pair
// of signed 32-bit readings (temperature and condition, -1 means unknown).
// Preserve the first occurrence for the day and for equal distances to noon.
template<class Long>
inline int group(const Long* rows, int count, int32_t* out) {
    if (count < 0 || count > MaxSamples) return -1;
    int dates[MaxGroups], gaps[MaxGroups], groups = 0;
    for (int i = 0; i < count; ++i) {
        int64_t utc = rows[3*i], offset = rows[3*i + 1];
        if (utc < 86400000 || utc > 253402214399999LL ||
                offset < -86400000 || offset > 86400000) return -1;
        int64_t local = utc + offset;
        int date = int(local / 86400000), hour = int(local / 3600000 % 24);
        uint64_t pair = uint64_t(rows[3*i + 2]);
        int32_t temp = int32_t(pair >> 32), code = int32_t(pair);
        int index = 0;
        while (index < groups && dates[index] != date) ++index;
        if (index == MaxGroups) return -1;
        int32_t* row = out + 4 * index;
        if (index == groups) {
            dates[index] = date;
            gaps[index] = 13;
            ++groups;
            row[0] = i;
            row[1] = row[2] = temp;
            row[3] = 3;
        }
        if (temp < row[1]) row[1] = temp;
        if (temp > row[2]) row[2] = temp;
        int gap = hour > 12 ? hour - 12 : 12 - hour;
        if (code >= 0 && gap < gaps[index]) {
            gaps[index] = gap;
            row[3] = code;
        }
    }
    return groups;
}

class Reader : private fields::Cursor<1024> {
    template<size_t N>
    int key(const char* const (&names)[N], unsigned& seen) {
        if (!take('"')) return -1;
        int start = at;
        at = input.until(at, '"');
        int n = at - start;
        if (!take('"') || !take(':')) return -1;
        for (int i = 0; i < int(N); ++i) {
            if (seen & (1u << i) || strlen(names[i]) != size_t(n)) continue;
            int j = 0;
            while (j < n && input.data[start + j] == names[i][j]) ++j;
            if (j == n) {
                seen |= 1u << i;
                return i;
            }
        }
        return -1;
    }

    bool flag(int64_t& value) {
        if (input.at(at, "true")) { at += 4; value = 1; return true; }
        if (input.at(at, "false")) { at += 5; value = 0; return true; }
        return false;
    }

    bool number(int64_t& value) {
        return integer(value) && value >= INT32_MIN && value <= INT32_MAX;
    }

    // Same UTF-16 lexical comparison as String.compareTo on the stored dates.
    static bool before(View a, View b) {
        for (int i = 0; i < a.size && i < b.size; ++i)
            if (a.data[i] != b.data[i]) return a.data[i] < b.data[i];
        return a.size < b.size;
    }

    bool hours(int64_t since) {
        constexpr const char* names[] = {"t","temp","code","day"};
        if (!take('[')) return false;
        if (take(']')) return true;
        do {
            if (!take('{')) return false;
            unsigned seen = 0;
            int64_t row[4]{};
            do {
                int k = key(names, seen);
                if (k < 0) return false;
                if (k == 0) { if (!integer(row[0])) return false; }
                else if (k == 3) { if (!flag(row[3])) return false; }
                else if (!number(row[k])) return false;
            } while (take(','));
            if (!take('}') || seen != 15) return false;
            if (row[0] >= since && data[HourCount] < Hours) {
                memcpy(data + HeaderSize + 4 * data[HourCount]++, row, sizeof(row));
            }
        } while (take(','));
        return take(']');
    }

    bool days(View today) {
        constexpr const char* names[] = {"code","max","min","rain","date"};
        if (!take('[')) return false;
        if (take(']')) return true;
        do {
            if (!take('{')) return false;
            unsigned seen = 0;
            int64_t row[4]{};
            View date{};
            do {
                int k = key(names, seen);
                if (k < 0) return false;
                if (k == 4) { if (!string(date)) return false; }
                else if (!number(row[k])) return false;
            } while (take(','));
            if (!take('}') || seen != 31) return false;
            if (data[DayCount] < Days && !before(date, today)) {
                int i = int(data[DayCount]++);
                labels[3 + i] = date;
                memcpy(data + HeaderSize + 4 * (Hours + i), row, sizeof(row));
            }
        } while (take(','));
        return take(']');
    }

public:
    int64_t data[Values]{};
    // Views point into either input or scratch and expire with this reader.
    View labels[Labels]{};
    explicit Reader(View raw) : Cursor(raw) {}

    bool read(int64_t since, View today) {
        constexpr const char* names[] = {"fetchedAt","temp","feels","code","humidity","wind","day",
                                         "place","source","windUnit","hours","days"};
        if (!input.data || input.size < 2 || input.size > MaxChars || !today.data || !take('{')) return false;
        unsigned seen = 0;
        do {
            int k = key(names, seen);
            if (k < 0) return false;
            if (k == Fetched) { if (!integer(data[k])) return false; }
            else if (k < Daylight) { if (!number(data[k])) return false; }
            else if (k == Daylight) { if (!flag(data[k])) return false; }
            else if (k < 10) { if (!string(labels[k - 7])) return false; }
            else if (k == 10) { if (!hours(since)) return false; }
            else if (!days(today)) return false;
        } while (take(','));
        if (seen != 4095 || !take('}') || at != input.size) return false;

        // The arrays may appear before the current reading in the JSON.
        if (data[HourCount]) {
            data[HeaderSize + 1] = data[Temp];
            data[HeaderSize + 2] = data[Code];
            data[HeaderSize + 3] = data[Daylight];
        }
        const int64_t* first = data + HeaderSize + Hours * 4;
        data[High] = data[DayCount] && first[1] > data[Temp] ? first[1] : data[Temp];
        data[Low] = data[DayCount] && first[2] < data[Temp] ? first[2] : data[Temp];
        return true;
    }
};
} // namespace forecast
