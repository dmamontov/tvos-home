#pragma once
#include "common/json_stream.h"

// Search responses request eight places. Read only the displayed text and
// exact coordinates. Unexpected types, extra places and unusual numeric
// formats use the Android JSON implementation for the entire response.
namespace places {
using text::View;
constexpr int Limit = 8, MaxChars = 65536, Detail = 512;

class Reader : private fields::Stream<2048> {
    bool coordinate(double& out) {
        if (!decimal(out, true)) return false;
        // JSON implementations may treat the integer token -0 as +0.
        return out != 0 || !__builtin_signbit(out);
    }

    bool place(int index) {
        if (index >= Limit) return false;
        constexpr const char* keys[] = {"name", "admin1", "country", "latitude", "longitude"};
        View* row = labels[index];
        unsigned present = 0;
        if (!object(keys, [&](int field) {
            if (field < 3) return string(row[field]);
            present |= 1u << (field - 3);
            return coordinate(values[index * 2 + field - 3]);
        })) return false;
        if (present != 3 || row[1].size + row[2].size + 2 > Detail) return false;
        ++count;
        return true;
    }

public:
    View labels[Limit][3]{};
    double values[Limit * 2]{};
    int count = 0;

    explicit Reader(View data) : Stream(data) {}
    bool read() {
        if (!input.data || input.size < 2 || input.size > MaxChars) return false;
        space();
        if (!member("results", [&] { return array([&](int i) { return place(i); }); })) return false;
        space();
        return at == input.size;
    }

    // Region and country share one string in the Java result.
    View detail(int index, uint16_t (&tmp)[Detail]) const {
        View a = labels[index][1], b = labels[index][2];
        if (!a.size) return b;
        if (!b.size) return a;
        memcpy(tmp, a.data, a.size * sizeof(uint16_t));
        tmp[a.size] = ',';
        tmp[a.size + 1] = ' ';
        memcpy(tmp + a.size + 2, b.data, b.size * sizeof(uint16_t));
        return {tmp, a.size + b.size + 2};
    }
};
} // namespace places
