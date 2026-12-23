#pragma once
#include "common/text.h"

// Small primitives for the app's own compact JSON files. Each reader
// checks its schema, never recurses and declines unknown syntax as a unit.
namespace fields {
using text::View;

template<int Capacity>
class Cursor {
protected:
    explicit Cursor(View data) : input(data) {}
    View input;
    int at = 0, used = 0;
    // Unescaped fields refer to the input. Reuse this space only for escapes
    // within a record, e.g. URLs written with escaped slashes.
    uint16_t scratch[Capacity];

    bool take(int ch) {
        if (at == input.size || input.data[at] != ch) return false;
        ++at;
        return true;
    }

    void space() {
        while (at < input.size) {
            int c = input.data[at];
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') break;
            ++at;
        }
    }

    template<size_t N>
    bool literal(const char (&s)[N]) {
        if (!input.at(at, s)) return false;
        at += N - 1;
        return true;
    }

    // Extra service fields may contain scalars. Compound or non-integral
    // values require the platform parser unless the reader knows the schema.
    bool scalar() {
        if (literal("true") || literal("false") || literal("null")) return true;
        int64_t ignored;
        if (digit() || (at < input.size && input.data[at] == '-')) return integer(ignored);
        View unused;
        return string(unused);
    }

    bool string(View& value) {
        if (!take('"')) return false;
        int start = at, dest = used;
        constexpr int capacity = sizeof(scratch) / sizeof(scratch[0]);
        while (at < input.size) {
            int ch = input.data[at++];
            if (ch < 32) return false;
            if (ch == '"') {
                value = used == dest ? View{input.data + start, at - start - 1}
                                     : View{scratch + dest, used - dest};
                return true;
            }
            if (ch == '\\') {
                if (used == dest) {
                    int n = at - 1 - start;
                    if (n > capacity - used) return false;
                    memcpy(scratch + used, input.data + start, size_t(n) * sizeof(uint16_t));
                    used += n;
                }
                ch = text::jsonEscape(input, at);
                if (ch < 0) return false;
            } else if (used == dest) continue;
            if (used == capacity) return false;
            scratch[used++] = uint16_t(ch);
        }
        return false;
    }

    bool digit() const {
        return at < input.size && input.data[at] >= '0' && input.data[at] <= '9';
    }

    bool integer(int64_t& out) {
        bool negative = take('-');
        if (!digit()) return false;
        int start = at;
        int64_t value = 0;
        do {
            int n = input.data[at++] - '0';
            if (value > (INT64_MAX - n) / 10) return false;
            value = 10 * value + n;
        } while (digit());
        out = negative ? -value : value;
        return at == start + 1 || input.data[start] != '0';
    }
};
} // namespace fields
