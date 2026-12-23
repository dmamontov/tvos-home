#pragma once
#include "weather/forecast.h"
#include "common/json_stream.h"

// Compact Android JSON. A buffer belongs to one call and overflow discards
// the complete result. The existing org.json writer covers larger records.
namespace cache {
using text::View;
constexpr int Capacity = 8192, MaxHours = 48, MaxDays = forecast::MaxGroups;
constexpr int MaxValues = forecast::HeaderSize + 4*(MaxHours+MaxDays);

using text::utf8;

struct Writer {
    uint16_t data[Capacity];
    int size = 0;

    void put(uint16_t c) {
        if (size < Capacity) data[size++] = c;
        else size = Capacity+1;
    }
    bool ok() const { return size <= Capacity; }

    void raw(const char* s) {
        while (*s) put(uint16_t(*s++));
    }

    void number(int64_t n) {
        uint64_t value = uint64_t(n);
        if (n < 0) {
            put('-');
            value = 0-value;
        }
        uint16_t digits[20];
        int len = 0;
        do {
            digits[len++] = '0' + value%10;
            value /= 10;
        } while (value);
        while (len) put(digits[--len]);
    }

    void quote(View s) {
        constexpr const char* hex = "0123456789abcdef";
        put('"');
        for (int i=0; i<s.size && ok(); ++i) {
            uint16_t c = s.data[i];
            switch (c) {
                case '"': case '/': case '\\': put('\\'); put(c); break;
                case '\b': raw("\\b"); break;
                case '\f': raw("\\f"); break;
                case '\n': raw("\\n"); break;
                case '\r': raw("\\r"); break;
                case '\t': raw("\\t"); break;
                default:
                    if (c < 32) {
                        raw("\\u00");
                        put(hex[c >> 4]);
                        put(hex[c & 15]);
                    } else put(c);
            }
        }
        put('"');
    }
};

// Same header indices and row width as forecast::Reader. The writer takes
// every hour and day before the cache reader selects its display window.
template<class Long, class Label>
bool forecastJson(Writer& w, const Long* v, int count, int labels, Label label) {
    using namespace forecast;
    if (!v || count < HeaderSize || v[HourCount] < 0 || v[HourCount] > MaxHours ||
            v[DayCount] < 0 || v[DayCount] > MaxDays) return false;
    int hours = int(v[HourCount]), days = int(v[DayCount]);
    if (count != HeaderSize+4*(hours+days) || labels != days+3) return false;
    w.raw("{\"place\":");
    if (!label(w,0)) return false;
    w.raw(",\"source\":");
    if (!label(w,1)) return false;
    w.raw(",\"windUnit\":");
    if (!label(w,2)) return false;
    w.raw(",\"fetchedAt\":"); w.number(v[Fetched]);
    w.raw(",\"temp\":"); w.number(v[Temp]);
    w.raw(",\"feels\":"); w.number(v[Feels]);
    w.raw(",\"code\":"); w.number(v[Code]);
    w.raw(",\"humidity\":"); w.number(v[Humidity]);
    w.raw(",\"wind\":"); w.number(v[Wind]);
    w.raw(",\"day\":"); w.raw(v[Daylight] ? "true" : "false");
    w.raw(",\"hours\":[");
    int p = HeaderSize;
    for (int i=0; i<hours; ++i,p+=4) {
        if (i) w.put(',');
        w.raw("{\"t\":"); w.number(v[p]);
        w.raw(",\"temp\":"); w.number(v[p+1]);
        w.raw(",\"code\":"); w.number(v[p+2]);
        w.raw(",\"day\":"); w.raw(v[p+3] ? "true}" : "false}");
    }
    w.raw("],\"days\":[");
    for (int i=0; i<days; ++i,p+=4) {
        if (i) w.put(',');
        w.raw("{\"date\":");
        if (!label(w,3+i)) return false;
        w.raw(",\"code\":"); w.number(v[p]);
        w.raw(",\"max\":"); w.number(v[p+1]);
        w.raw(",\"min\":"); w.number(v[p+2]);
        w.raw(",\"rain\":"); w.number(v[p+3]);
        w.put('}');
    }
    w.raw("]}");
    return w.ok();
}

class Queries : private fields::Stream<1024> {
    // Uncommon Unicode case pairs are resolved by Android. Equal UTF-16
    // sequences, even supplementary characters, need no case conversion.
    static int fold(uint16_t c) {
        if (c >= 'A' && c <= 'Z') return c+32;
        if (c < 128) return c;
        if (c >= 0x410 && c <= 0x42f) return c+32;
        if (c >= 0x430 && c <= 0x44f) return c;
        if (c == 0x401 || c == 0x451) return 0x451;
        return -1;
    }
    static int same(View a, View b) {
        if (a.size != b.size) return 0;
        for (int i=0; i<a.size; ++i) {
            if (a.data[i] == b.data[i]) continue;
            int left = fold(a.data[i]), right = fold(b.data[i]);
            if (left < 0 || right < 0) return -1;
            if (left != right) return 0;
        }
        return 1;
    }
public:
    static constexpr int Limit = 8;
    View items[Limit]{};
    int count = 0;
    explicit Queries(View raw) : Stream(raw) {}

    // The compact unescaped form has fixed delimiters. Pass eight lengths
    // in one register. Zero ends the list, 255 is reserved for fallback.
    static uint64_t lengths(View raw) {
        if (!raw.data || raw.size < 2 || raw.size > Capacity || raw.data[0] != '[') return UINT64_MAX;
        if (raw.size == 2 && raw.data[1] == ']') return 0;
        uint64_t packed = 0;
        int p = 1;
        for (int i = 0; i < Limit; ++i) {
            if (p >= raw.size || raw.data[p++] != '"') return UINT64_MAX;
            int start = p;
            while (p < raw.size && raw.data[p] != '"') {
                if (raw.data[p] < 32 || raw.data[p] == '\\') return UINT64_MAX;
                ++p;
            }
            if (p-start > 253 || p+1 >= raw.size) return UINT64_MAX;
            packed |= uint64_t(p-start+1) << (8*i);
            ++p;
            if (p == raw.size-1 && raw.data[p] == ']') return packed;
            if (raw.data[p++] != ',') return UINT64_MAX;
        }
        return UINT64_MAX;
    }

    bool read() {
        if (!input.data || input.size < 2 || input.size > Capacity) return false;
        space();
        if (!array([&](int i) {
            if (i >= Limit || !string(items[i])) return false;
            ++count;
            return true;
        })) return false;
        space();
        return at == input.size;
    }

    bool prepend(View q, Writer& w) const {
        if (!q.data || q.size < 2 || q.size > Capacity) return false;
        w.put('[');
        w.quote(q);
        int n = 1;
        for (int i=0; i<count && n<Limit; ++i) {
            int match = same(items[i],q);
            if (match < 0) return false;
            if (match) continue;
            w.put(',');
            w.quote(items[i]);
            ++n;
        }
        w.put(']');
        return w.ok();
    }
};
} // namespace cache
