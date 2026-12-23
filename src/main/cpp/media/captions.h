#pragma once
#include <stdint.h>
#include <math.h>
#include <stddef.h>

namespace captions {
// The Android resource strings are copied directly into their final
// positions. A long translated label spills to the normal Java join.
struct Line {
    static constexpr int Capacity = 1024;
    uint16_t data[Capacity];
    int size = 0;

    void put(uint16_t c) {
        if (size < Capacity) data[size++] = c;
        else size = Capacity + 1;
    }
    bool ok() const { return size <= Capacity; }
    template<size_t N>
    void add(const char16_t (&s)[N]) {
        for (size_t i = 0; i + 1 < N; ++i) put(s[i]);
    }
    void number(uint64_t value) {
        uint16_t digits[20];
        int n = 0;
        do {
            digits[n++] = '0' + value % 10;
            value /= 10;
        } while (value);
        while (n) put(digits[--n]);
    }
    void gap() { add(u"  \u00b7  "); }

    // Android Formatter rounds the decimal representation. Hand borderline
    // values back to it rather than guessing from a rounded binary product.
    bool decimal(double value, bool comma = false) {
        if (!(value >= 0 && value <= 1000000)) return false;
        double tenths = value * 10;
        if (fabs(tenths - floor(tenths) - .5) < 1e-7) return false;
        unsigned n = unsigned(tenths + .5);
        number(n / 10);
        put(comma ? ',' : '.');
        put('0' + n % 10);
        return ok();
    }

    bool rating(double value, bool imdb) {
        if (value > 0) {
            gap();
            if (imdb) add(u"IMDb ");
            else add(u"\u2605 ");
            return decimal(value);
        }
        return ok();
    }

    bool remaining(int minutes) {
        if (minutes > 0) {
            gap();
            if (minutes >= 60) {
                number(minutes / 60);
                add(u" h ");
            }
            number(minutes % 60);
            add(u" min left");
        }
        return ok();
    }

    bool news(int64_t now, int64_t published) {
        if (published <= 0) return ok();
        gap();
        int64_t minutes = now > published ? (now - published) / 60000 : 0;
        if (minutes < 1) add(u"Just now");
        else if (minutes < 60) { number(minutes); add(u" min ago"); }
        else if (minutes < 1440) { number(minutes / 60); add(u" h ago"); }
        else if (minutes < 2880) add(u"Yesterday");
        else { number(minutes / 1440); add(u" days ago"); }
        return ok();
    }

    bool ram(int mode, int64_t used, int64_t total) {
        constexpr double gb = 1073741824.;
        if (mode == 1) {
            add(u"Память  ");
            if (!decimal(used / gb, true)) return false;
            add(u" из ");
            if (!decimal(total / gb, true)) return false;
            add(u" ГБ");
        } else if (mode == 0 || mode == 2) {
            add(u"RAM ");
            if (!decimal((mode == 2 ? total : used) / gb)) return false;
            if (mode == 2) add(u" GB içinde ");
            else add(u" GB used of ");
            if (!decimal((mode == 2 ? used : total) / gb)) return false;
            if (mode == 2) add(u" GB kullanımda");
            else add(u" GB");
        } else return false;
        return ok();
    }
};
} // namespace captions
